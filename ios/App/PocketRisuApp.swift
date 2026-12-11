import ActivityKit
import SwiftUI
import UIKit
import UserNotifications
import WebKit

extension Notification.Name {
    static let pocketRisuOpenSettings = Notification.Name("com.pocketrisu.app.openSettings")
}

@main
struct PocketRisuApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @State private var reloadTrigger = 0
    @State private var showSettings = false

    init() {
        AppSettings.registerDefaults()
    }

    var body: some Scene {
        WindowGroup {
            RootView(reloadTrigger: $reloadTrigger, showSettings: $showSettings)
        }
        .commands {
            CommandGroup(replacing: .appSettings) {
                Button("설정…") { showSettings = true }
                    .keyboardShortcut(",", modifiers: .command)
            }
            CommandGroup(after: .toolbar) {
                Button("페이지 새로고침") { reloadTrigger += 1 }
                    .keyboardShortcut("r", modifiers: .command)
            }
        }
    }
}

struct RootView: View {
    @Environment(\.scenePhase) private var scenePhase
    @Binding var reloadTrigger: Int
    @Binding var showSettings: Bool
    @State private var settings = AppSettings.load()
    @State private var loadError: String?
    @State private var isLoading = false
    @State private var availableUpdate: UpdateChecker.Release?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let url = settings.serverURL {
                WebView(url: url,
                        strongKeepAlive: settings.strongKeepAlive,
                        reloadToken: reloadTrigger,
                        loadError: $loadError,
                        isLoading: $isLoading)
                .id(settings)

                if isLoading && loadError == nil {
                    LoadingPill()
                        .transition(.opacity)
                }

                if let loadError {
                    ErrorGlassView(
                        message: loadError,
                        onRetry: {
                            self.loadError = nil
                            reloadTrigger += 1
                        },
                        onOpenSettings: {
                            showSettings = true
                        }
                    )
                }
            } else {
                LiquidGlassSetupView(
                    isInitialSetup: true,
                    onSaved: {
                        refreshSettingsIfChanged()
                    },
                    onReload: {
                        loadError = nil
                        reloadTrigger += 1
                    }
                )
            }
        }
        .preferredColorScheme(.dark)
        .sheet(isPresented: $showSettings) {
            LiquidGlassSetupView(
                isInitialSetup: false,
                onSaved: {
                    refreshSettingsIfChanged()
                    showSettings = false
                },
                onReload: {
                    showSettings = false
                    loadError = nil
                    reloadTrigger += 1
                },
                onClose: {
                    showSettings = false
                }
            )
            .preferredColorScheme(.dark)
        }
        .onOpenURL { url in
            handleDeepLink(url)
        }
        .onReceive(NotificationCenter.default.publisher(for: .pocketRisuOpenSettings)) { _ in
            if settings.serverURL != nil {
                showSettings = true
            }
        }
        .onChange(of: scenePhase) { _, newPhase in
            if newPhase == .active {
                refreshSettingsIfChanged()
                GenerationTracker.shared.ensureLiveActivitiesIfNeeded()
                if settings.serverURL != nil && availableUpdate == nil {
                    Task {
                        if let release = await UpdateChecker.checkAutomatically(force: false) {
                            availableUpdate = release
                        }
                    }
                }
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: UserDefaults.didChangeNotification)) { _ in
            refreshSettingsIfChanged()
        }
        .task(id: settings.serverURL != nil) {
            guard settings.serverURL != nil else { return }
            availableUpdate = await UpdateChecker.checkAutomatically(force: true)
        }
        .alert(
            "새 업데이트 있음 (\(availableUpdate?.tag ?? ""))",
            isPresented: Binding(
                get: { availableUpdate != nil },
                set: { if !$0 { availableUpdate = nil } }
            ),
            presenting: availableUpdate
        ) { release in
            if let ipaURL = release.ipaURL {
                Button("IPA 다운로드") { UpdateChecker.open(ipaURL) }
            }
            Button("릴리즈 페이지 보기") { UpdateChecker.open(release.htmlURL) }
            Button("이 버전 건너뛰기") { UpdateChecker.skip(tag: release.tag) }
            Button("나중에", role: .cancel) {}
        } message: { release in
            let header = "현재 버전: v\(UpdateChecker.currentVersion) → 최신 버전: \(release.tag)"
            let body = release.notes.isEmpty ? "" : "\n\n" + String(release.notes.prefix(320)) + (release.notes.count > 320 ? "…" : "")
            Text(header + body)
        }
    }

    private func handleDeepLink(_ url: URL) {
        guard url.scheme?.lowercased() == "pocketrisu" else { return }
        let host = url.host?.lowercased() ?? ""
        if host == "settings" {
            if settings.serverURL != nil { showSettings = true }
            return
        }
        let comps = URLComponents(url: url, resolvingAgainstBaseURL: false)
        let jobId = comps?.queryItems?.first(where: { $0.name == "jobId" })?.value ?? ""
        guard !jobId.isEmpty else { return }
        if host == "open" {
            GenerationTracker.shared.openChat(jobId: jobId)
        } else if host == "stop" {
            GenerationTracker.shared.onStopRequested?(jobId)
        }
    }

    private func refreshSettingsIfChanged() {
        let updated = AppSettings.load()
        guard updated != settings else { return }
        GenerationTracker.shared.pageWasLost(allowRecovery: false)
        loadError = nil
        settings = updated
    }
}

// MARK: - Liquid Glass Native Setup & Settings UI

private struct LoadingPill: View {
    var body: some View {
        HStack(spacing: 10) {
            ProgressView()
                .tint(.white)
            Text("연결 중…")
                .font(.subheadline.weight(.medium))
                .foregroundStyle(.white)
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
        .liquidGlassSurface(cornerRadius: 24)
    }
}

private struct ErrorGlassView: View {
    let message: String
    let onRetry: () -> Void
    let onOpenSettings: () -> Void

    var body: some View {
        ZStack {
            Color.black.opacity(0.7).ignoresSafeArea()
            VStack(spacing: 18) {
                Image(systemName: "wifi.exclamationmark")
                    .font(.system(size: 36, weight: .semibold))
                    .foregroundStyle(Color(red: 0.937, green: 0.267, blue: 0.267))
                Text("페이지를 불러오지 못했습니다")
                    .font(.title3.weight(.bold))
                    .foregroundStyle(.white)
                Text(message)
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                HStack(spacing: 12) {
                    Button("다시 시도", action: onRetry)
                        .liquidGlassProminentButton()
                    Button("설정", action: onOpenSettings)
                        .liquidGlassButton()
                }
                .padding(.top, 4)
            }
            .padding(28)
            .frame(maxWidth: 440)
            .liquidGlassSurface(cornerRadius: 28)
            .padding(24)
        }
    }
}

private struct LiquidGlassSetupView: View {
    let isInitialSetup: Bool
    let onSaved: () -> Void
    let onReload: () -> Void
    var onClose: (() -> Void)? = nil

    @State private var serverText: String = UserDefaults.standard.string(forKey: "server_url") ?? ""
    @State private var strongKeepAlive: Bool = UserDefaults.standard.object(forKey: "strong_keepalive") as? Bool ?? true
    @State private var notificationsAllowed: Bool?
    @State private var liveActivitiesEnabled: Bool = ActivityAuthorizationInfo().areActivitiesEnabled
    @State private var errorMessage: String?
    @State private var infoMessage: String?
    @State private var updateStatus: String?
    @State private var checkingUpdate = false
    @State private var foundUpdate: UpdateChecker.Release?

    var body: some View {
        ScrollView {
            VStack(spacing: 22) {
                headerView
                serverCard
                optionsCard
                if !isInitialSetup {
                    toolsCard
                }
                actionButtons
            }
            .frame(maxWidth: 520)
            .padding(.horizontal, 20)
            .padding(.vertical, isInitialSetup ? 44 : 24)
            .frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .task {
            let s = await UNUserNotificationCenter.current().notificationSettings()
            notificationsAllowed = s.authorizationStatus == .authorized || s.authorizationStatus == .provisional
            liveActivitiesEnabled = ActivityAuthorizationInfo().areActivitiesEnabled
        }
        .alert(
            "새 업데이트 있음 (\(foundUpdate?.tag ?? ""))",
            isPresented: Binding(
                get: { foundUpdate != nil },
                set: { if !$0 { foundUpdate = nil } }
            ),
            presenting: foundUpdate
        ) { release in
            if let ipaURL = release.ipaURL {
                Button("IPA 다운로드") { UpdateChecker.open(ipaURL) }
            }
            Button("릴리즈 페이지 보기") { UpdateChecker.open(release.htmlURL) }
            Button("이 버전 건너뛰기") { UpdateChecker.skip(tag: release.tag) }
            Button("나중에", role: .cancel) {}
        } message: { release in
            let header = "현재 버전: v\(UpdateChecker.currentVersion) → 최신 버전: \(release.tag)"
            let body = release.notes.isEmpty ? "" : "\n\n" + String(release.notes.prefix(320)) + (release.notes.count > 320 ? "…" : "")
            Text(header + body)
        }
    }

    private var headerView: some View {
        VStack(spacing: 10) {
            HStack(spacing: 6) {
                Circle().fill(Color(red: 0.376, green: 0.647, blue: 0.980)).frame(width: 8, height: 8)
                Circle().fill(Color(red: 0.859, green: 0.153, blue: 0.467)).frame(width: 8, height: 8)
                Circle().fill(Color(red: 0.204, green: 0.827, blue: 0.600)).frame(width: 8, height: 8)
                Circle().fill(Color(red: 0.545, green: 0.361, blue: 0.965)).frame(width: 8, height: 8)
            }
            Text(isInitialSetup ? "PocketRisu / RisuAI 시작하기" : "PocketRisu 설정")
                .font(.largeTitle.weight(.bold))
                .foregroundStyle(.white)
            Text(isInitialSetup
                 ? "PocketRisu 서버 주소 또는 원본 RisuAI(risuai.xyz)를 입력하면\n다음부터는 바로 채팅 화면으로 열립니다."
                 : "홈 화면 아이콘 길게 누르기 또는 Cmd+, 로 언제든 열 수 있습니다.")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
        }
        .padding(.bottom, 4)
    }

    private var serverCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Label("서버 주소", systemImage: "globe")
                .font(.headline)
                .foregroundStyle(.white)

            TextField("https://risu.example.com 또는 https://risuai.xyz", text: $serverText)
                .keyboardType(.URL)
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .submitLabel(.go)
                .onSubmit { save() }
                .padding(.horizontal, 14)
                .padding(.vertical, 13)
                .background(Color.white.opacity(0.10), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .stroke(Color.white.opacity(0.16), lineWidth: 1)
                )
                .foregroundStyle(.white)

            Button {
                serverText = "https://risuai.xyz"
                if isInitialSetup { save() }
            } label: {
                Label("risuai.xyz (원본 RisuAI) 바로 연결", systemImage: "sparkles")
                    .font(.subheadline.weight(.medium))
                    .frame(maxWidth: .infinity)
            }
            .liquidGlassButton()

            Text("예: https://risu.example.com, https://risuai.xyz 또는 http://192.168.0.10:6001")
                .font(.caption)
                .foregroundStyle(.secondary)

            if let errorMessage {
                Label(errorMessage, systemImage: "exclamationmark.triangle.fill")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(Color(red: 0.98, green: 0.45, blue: 0.45))
            }
        }
        .padding(20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .liquidGlassSurface(cornerRadius: 24)
    }

    private var optionsCard: some View {
        VStack(alignment: .leading, spacing: 14) {
            Label("백그라운드 및 알림", systemImage: "bell.badge")
                .font(.headline)
                .foregroundStyle(.white)

            Toggle(isOn: $strongKeepAlive) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("강력 유지 모드")
                        .font(.body.weight(.medium))
                        .foregroundStyle(.white)
                    Text("응답 생성 중 웹 화면이 백그라운드에서 멈추지 않도록 유지합니다.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .tint(Color(red: 0.204, green: 0.827, blue: 0.600))

            Divider().overlay(Color.white.opacity(0.12))

            HStack {
                Text("알림")
                    .foregroundStyle(.white)
                Spacer()
                Text(notificationsAllowed == true ? "허용됨" : (notificationsAllowed == false ? "꺼짐" : "확인 중"))
                    .font(.subheadline)
                    .foregroundStyle(notificationsAllowed == true ? Color(red: 0.204, green: 0.827, blue: 0.600) : .secondary)
            }
            HStack {
                Text("라이브 액티비티")
                    .foregroundStyle(.white)
                Spacer()
                Text(liveActivitiesEnabled ? "허용됨" : "꺼짐")
                    .font(.subheadline)
                    .foregroundStyle(liveActivitiesEnabled ? Color(red: 0.204, green: 0.827, blue: 0.600) : .secondary)
            }

            if let url = URL(string: UIApplication.openSettingsURLString) {
                Button {
                    UIApplication.shared.open(url)
                } label: {
                    Label("시스템 설정에서 권한 확인", systemImage: "gearshape")
                        .font(.subheadline.weight(.medium))
                        .frame(maxWidth: .infinity)
                }
                .liquidGlassButton()
            }
        }
        .padding(20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .liquidGlassSurface(cornerRadius: 24)
    }

    private var toolsCard: some View {
        VStack(alignment: .leading, spacing: 12) {
            Label("도구", systemImage: "wrench.and.screwdriver")
                .font(.headline)
                .foregroundStyle(.white)

            HStack(spacing: 12) {
                Button {
                    onReload()
                } label: {
                    Label("새로고침", systemImage: "arrow.clockwise")
                        .frame(maxWidth: .infinity)
                }
                .liquidGlassButton()

                Button {
                    let types: Set<String> = [WKWebsiteDataTypeDiskCache, WKWebsiteDataTypeMemoryCache]
                    WKWebsiteDataStore.default().removeData(ofTypes: types, modifiedSince: .distantPast) {
                        infoMessage = "웹 캐시를 비웠습니다. (로그인 유지)"
                    }
                } label: {
                    Label("캐시 비우기", systemImage: "trash")
                        .frame(maxWidth: .infinity)
                }
                .liquidGlassButton()
            }

            if let infoMessage {
                Text(infoMessage)
                    .font(.footnote)
                    .foregroundStyle(Color(red: 0.204, green: 0.827, blue: 0.600))
            }

            Divider().overlay(Color.white.opacity(0.12))

            HStack {
                Text("앱 버전")
                    .foregroundStyle(.white)
                Spacer()
                Text(updateStatus ?? "v\(UpdateChecker.currentVersion)")
                    .font(.subheadline)
                    .foregroundStyle(foundUpdate != nil ? Color(red: 0.204, green: 0.827, blue: 0.600) : .secondary)
            }

            Button {
                guard !checkingUpdate else { return }
                checkingUpdate = true
                updateStatus = "업데이트 확인 중…"
                Task {
                    let result = await UpdateChecker.checkManually()
                    checkingUpdate = false
                    switch result {
                    case .updateAvailable(let release):
                        updateStatus = "새 버전 \(release.tag) 있음"
                        foundUpdate = release
                    case .upToDate(let ver):
                        updateStatus = "최신 버전입니다 (v\(ver))"
                    case .failed:
                        updateStatus = "업데이트 확인 실패"
                    }
                }
            } label: {
                Label(checkingUpdate ? "확인 중…" : "업데이트 확인", systemImage: "arrow.down.circle")
                    .font(.subheadline.weight(.medium))
                    .frame(maxWidth: .infinity)
            }
            .disabled(checkingUpdate)
            .liquidGlassButton()
        }
        .padding(20)
        .frame(maxWidth: .infinity, alignment: .leading)
        .liquidGlassSurface(cornerRadius: 24)
    }

    private var actionButtons: some View {
        HStack(spacing: 12) {
            if let onClose {
                Button("닫기", action: onClose)
                    .liquidGlassButton()
            }
            Button {
                save()
            } label: {
                Text(isInitialSetup ? "연결하고 시작하기" : "저장")
                    .font(.headline)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 6)
            }
            .liquidGlassProminentButton()
        }
        .padding(.top, 4)
    }

    private func save() {
        let trimmed = serverText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard AppSettings.parseServer(trimmed) != nil else {
            errorMessage = "올바른 서버 주소를 입력해 주세요."
            return
        }
        errorMessage = nil
        UserDefaults.standard.set(trimmed, forKey: "server_url")
        UserDefaults.standard.set(strongKeepAlive, forKey: "strong_keepalive")
        onSaved()
    }
}

// MARK: - iOS 26 Liquid Glass Modifiers (with iOS 17-18 Material fallback)

private extension View {
    @ViewBuilder
    func liquidGlassSurface(cornerRadius: CGFloat) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        if #available(iOS 26.0, *) {
            self.glassEffect(.regular, in: shape)
        } else {
            self
                .background(.ultraThinMaterial, in: shape)
                .overlay(shape.stroke(Color.white.opacity(0.16), lineWidth: 1))
                .shadow(color: .black.opacity(0.35), radius: 18, y: 10)
        }
    }

    @ViewBuilder
    func liquidGlassProminentButton() -> some View {
        if #available(iOS 26.0, *) {
            self
                .buttonStyle(.glassProminent)
                .tint(Color(red: 0.204, green: 0.827, blue: 0.600))
        } else {
            self
                .buttonStyle(.borderedProminent)
                .tint(Color(red: 0.204, green: 0.827, blue: 0.600))
        }
    }

    @ViewBuilder
    func liquidGlassButton() -> some View {
        if #available(iOS 26.0, *) {
            self.buttonStyle(.glass)
        } else {
            self.buttonStyle(.bordered)
        }
    }
}

/// Values from the Settings bundle (설정 앱 › PocketRisu) or in-app setup/settings screen.
struct AppSettings: Equatable, Hashable {
    var serverURL: URL?
    var strongKeepAlive: Bool

    /// Must be called once at app launch, NEVER inside `load()` (registering
    /// defaults posts `UserDefaults.didChangeNotification` synchronously).
    static func registerDefaults() {
        UserDefaults.standard.register(defaults: ["server_url": "", "strong_keepalive": true])
    }

    static func parseServer(_ input: String) -> URL? {
        var raw = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if raw.isEmpty { return nil }
        if !raw.contains("://") { raw = "https://" + raw }
        guard let url = URL(string: raw),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              let host = url.host, !host.isEmpty else { return nil }
        return url
    }

    static func load() -> AppSettings {
        let defaults = UserDefaults.standard
        let raw = defaults.string(forKey: "server_url") ?? ""
        let strong = defaults.object(forKey: "strong_keepalive") as? Bool ?? true
        return AppSettings(serverURL: parseServer(raw), strongKeepAlive: strong)
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        AppSettings.registerDefaults()
        MainActor.assumeIsolated { GenerationTracker.shared.endLeftovers() }
        let downloadsDir = FileManager.default.temporaryDirectory.appendingPathComponent("downloads", isDirectory: true)
        try? FileManager.default.removeItem(at: downloadsDir)
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        center.requestAuthorization(options: [.alert, .sound]) { _, _ in }
        return true
    }

    func application(_ application: UIApplication,
                     configurationForConnecting connectingSceneSession: UISceneSession,
                     options: UIScene.ConnectionOptions) -> UISceneConfiguration {
        if options.shortcutItem?.type == "com.pocketrisu.app.settings" {
            DispatchQueue.main.async {
                NotificationCenter.default.post(name: .pocketRisuOpenSettings, object: nil)
            }
        }
        let config = UISceneConfiguration(name: nil, sessionRole: connectingSceneSession.role)
        config.delegateClass = SceneDelegate.self
        return config
    }

    // In the foreground the answer is on screen already: no banner.
    func userNotificationCenter(_ center: UNUserNotificationCenter, willPresent notification: UNNotification,
                                withCompletionHandler completionHandler: @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([])
    }

    // Tapping a finished-answer notification opens that specific chat.
    func userNotificationCenter(_ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse,
                                withCompletionHandler completionHandler: @escaping () -> Void) {
        if let jobId = response.notification.request.content.userInfo["jobId"] as? String, !jobId.isEmpty {
            MainActor.assumeIsolated { GenerationTracker.shared.openChat(jobId: jobId) }
        }
        completionHandler()
    }
}

final class SceneDelegate: NSObject, UIWindowSceneDelegate {
    func windowScene(_ windowScene: UIWindowScene,
                     performActionFor shortcutItem: UIApplicationShortcutItem,
                     completionHandler: @escaping (Bool) -> Void) {
        if shortcutItem.type == "com.pocketrisu.app.settings" {
            NotificationCenter.default.post(name: .pocketRisuOpenSettings, object: nil)
            completionHandler(true)
        } else {
            completionHandler(false)
        }
    }
}
