import ActivityKit
import SwiftUI
import UserNotifications
import WebKit

@main
struct PocketRisuApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @State private var reloadTrigger = 0
    @State private var showSettings = false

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
    @State private var onboardingURL = ""
    @State private var onboardingError: String?

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let url = settings.serverURL {
                WebView(url: url,
                        strongKeepAlive: settings.strongKeepAlive,
                        reloadToken: reloadTrigger,
                        loadError: $loadError,
                        onOpenSettings: { showSettings = true })
                .id(settings)
                if let loadError {
                    VStack(spacing: 14) {
                        Text("페이지를 불러오지 못했습니다").font(.headline)
                        Text(loadError)
                            .font(.subheadline)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                        HStack(spacing: 12) {
                            Button("다시 시도") {
                                self.loadError = nil
                                reloadTrigger += 1
                            }
                            .buttonStyle(.borderedProminent)
                            Button("앱 설정") {
                                showSettings = true
                            }
                            .buttonStyle(.bordered)
                        }
                    }
                    .foregroundStyle(.white)
                    .padding(24)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(Color.black)
                }
            } else {
                VStack(spacing: 16) {
                    Text("PocketRisu 서버 연결")
                        .font(.title2.weight(.semibold))
                    Text("본인의 PocketRisu 서버 주소를 입력하세요.\n(예: https://risu.example.com 또는 http://192.168.0.10:6001)")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                    TextField("https://risu.example.com", text: $onboardingURL)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .padding(12)
                        .background(Color.white.opacity(0.1), in: RoundedRectangle(cornerRadius: 10))
                        .frame(maxWidth: 420)
                        .onSubmit { connectOnboarding() }
                    if let onboardingError {
                        Text(onboardingError)
                            .font(.footnote)
                            .foregroundStyle(.red)
                    }
                    HStack(spacing: 12) {
                        Button("연결") { connectOnboarding() }
                            .buttonStyle(.borderedProminent)
                        Button("설정") { showSettings = true }
                            .buttonStyle(.bordered)
                    }
                }
                .foregroundStyle(.white)
                .padding(24)
            }
        }
        .preferredColorScheme(.dark)
        .sheet(isPresented: $showSettings) {
            SettingsSheet(onReload: {
                loadError = nil
                reloadTrigger += 1
            })
            .preferredColorScheme(.dark)
        }
        .onOpenURL { url in
            handleDeepLink(url)
        }
        .onChange(of: scenePhase) { _, newPhase in
            if newPhase == .active {
                refreshSettingsIfChanged()
                GenerationTracker.shared.ensureLiveActivitiesIfNeeded()
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: UserDefaults.didChangeNotification)) { _ in
            refreshSettingsIfChanged()
        }
    }

    private func handleDeepLink(_ url: URL) {
        guard url.scheme?.lowercased() == "pocketrisu" else { return }
        let comps = URLComponents(url: url, resolvingAgainstBaseURL: false)
        let jobId = comps?.queryItems?.first(where: { $0.name == "jobId" })?.value ?? ""
        guard !jobId.isEmpty else { return }
        if url.host?.lowercased() == "open" {
            GenerationTracker.shared.openChat(jobId: jobId)
        } else if url.host?.lowercased() == "stop" {
            GenerationTracker.shared.onStopRequested?(jobId)
        }
    }

    private func connectOnboarding() {
        let trimmed = onboardingURL.trimmingCharacters(in: .whitespacesAndNewlines)
        guard AppSettings.parseServer(trimmed) != nil else {
            onboardingError = "올바른 서버 주소를 입력해 주세요."
            return
        }
        onboardingError = nil
        UserDefaults.standard.set(trimmed, forKey: "server_url")
        refreshSettingsIfChanged()
    }

    private func refreshSettingsIfChanged() {
        let updated = AppSettings.load()
        guard updated != settings else { return }
        GenerationTracker.shared.pageWasLost(allowRecovery: false)
        loadError = nil
        settings = updated
    }
}

/// In-app settings sheet (opened via Cmd+, or 3-finger tap).
private struct SettingsSheet: View {
    @Environment(\.dismiss) private var dismiss
    let onReload: () -> Void

    @State private var serverText: String = UserDefaults.standard.string(forKey: "server_url") ?? ""
    @State private var strongKeepAlive: Bool = {
        UserDefaults.standard.register(defaults: ["strong_keepalive": true])
        return UserDefaults.standard.bool(forKey: "strong_keepalive")
    }()
    @State private var notificationsAllowed: Bool?
    @State private var liveActivitiesEnabled: Bool = ActivityAuthorizationInfo().areActivitiesEnabled
    @State private var statusMessage: String?

    var body: some View {
        NavigationStack {
            Form {
                Section(header: Text("서버"),
                        footer: Text("본인의 PocketRisu 서버 주소를 입력하세요. (예: https://risu.example.com 또는 http://192.168.0.10:6001)")) {
                    TextField("https://risu.example.com", text: $serverText)
                        .keyboardType(.URL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                }
                Section(header: Text("백그라운드"),
                        footer: Text("켜 두면 생성 중에 웹 페이지에서도 들리지 않는 소리를 재생해 백그라운드에서 멈추지 않게 합니다.")) {
                    Toggle("강력 유지 모드", isOn: $strongKeepAlive)
                }
                Section(header: Text("권한 상태")) {
                    HStack {
                        Text("알림")
                        Spacer()
                        Text(notificationsAllowed == true ? "허용됨" : (notificationsAllowed == false ? "꺼짐" : "확인 중"))
                            .foregroundStyle(.secondary)
                    }
                    HStack {
                        Text("라이브 액티비티")
                        Spacer()
                        Text(liveActivitiesEnabled ? "허용됨" : "꺼짐")
                            .foregroundStyle(.secondary)
                    }
                    if let url = URL(string: UIApplication.openSettingsURLString) {
                        Button("시스템 설정 열기") { UIApplication.shared.open(url) }
                    }
                }
                Section(header: Text("도구"), footer: Text("팁: 세 손가락 탭 또는 Cmd+, 로 언제든 설정을 열 수 있고, Cmd+R 로 새로고침합니다.")) {
                    Button("페이지 새로고침") {
                        dismiss()
                        onReload()
                    }
                    Button("웹 캐시 비우기 (로그인 유지)") {
                        let types: Set<String> = [WKWebsiteDataTypeDiskCache, WKWebsiteDataTypeMemoryCache]
                        WKWebsiteDataStore.default().removeData(ofTypes: types, modifiedSince: .distantPast) {
                            statusMessage = "웹 캐시를 비웠습니다."
                        }
                    }
                    if let statusMessage {
                        Text(statusMessage).font(.footnote).foregroundStyle(.green)
                    }
                }
            }
            .navigationTitle("PocketRisu 설정")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("닫기") { dismiss() }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button("저장") { save() }
                }
            }
            .task {
                let s = await UNUserNotificationCenter.current().notificationSettings()
                notificationsAllowed = s.authorizationStatus == .authorized || s.authorizationStatus == .provisional
                liveActivitiesEnabled = ActivityAuthorizationInfo().areActivitiesEnabled
            }
        }
    }

    private func save() {
        let trimmed = serverText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard AppSettings.parseServer(trimmed) != nil else {
            statusMessage = "서버 주소가 올바르지 않습니다."
            return
        }
        UserDefaults.standard.set(trimmed, forKey: "server_url")
        UserDefaults.standard.set(strongKeepAlive, forKey: "strong_keepalive")
        dismiss()
    }
}

/// Values from the Settings bundle (설정 앱 › PocketRisu) or in-app settings sheet.
struct AppSettings: Equatable, Hashable {
    var serverURL: URL?
    var strongKeepAlive: Bool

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
        defaults.register(defaults: ["server_url": "", "strong_keepalive": true])
        let raw = defaults.string(forKey: "server_url") ?? ""
        return AppSettings(serverURL: parseServer(raw), strongKeepAlive: defaults.bool(forKey: "strong_keepalive"))
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        MainActor.assumeIsolated { GenerationTracker.shared.endLeftovers() }
        let downloadsDir = FileManager.default.temporaryDirectory.appendingPathComponent("downloads", isDirectory: true)
        try? FileManager.default.removeItem(at: downloadsDir)
        let center = UNUserNotificationCenter.current()
        center.delegate = self
        center.requestAuthorization(options: [.alert, .sound]) { _, _ in }
        return true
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
