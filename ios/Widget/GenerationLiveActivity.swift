import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

@main
struct PocketRisuWidgetBundle: WidgetBundle {
    var body: some Widget {
        GenerationLiveActivity()
    }
}

struct GenerationLiveActivity: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: GenerationAttributes.self) { context in
            LockScreenView(context: context)
                .activityBackgroundTint(Color.black.opacity(0.84))
                .activitySystemActionForegroundColor(.white)
                .widgetURL(context.attributes.deepLinkURL)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.leading) {
                    if context.state.phase.isTerminal {
                        PhaseIcon(phase: context.state.phase)
                            .font(.title3)
                            .padding(.leading, 4)
                    } else {
                        ProgressView()
                            .progressViewStyle(.circular)
                            .tint(context.state.phase.tint)
                            .id(context.state.phase)
                            .controlSize(.small)
                            .padding(.leading, 6)
                    }
                }
                DynamicIslandExpandedRegion(.trailing) {
                    VStack(alignment: .trailing, spacing: 1) {
                        ElapsedText(context: context)
                            .font(.subheadline.weight(.semibold).monospacedDigit())
                        if context.state.chars > 0 {
                            Text("\(context.state.chars.formatted())자")
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                    }
                    .padding(.trailing, 4)
                }
                DynamicIslandExpandedRegion(.center) {
                    VStack(spacing: 1) {
                        Text(context.attributes.primaryHeading)
                            .font(.subheadline.weight(.semibold))
                            .lineLimit(1)
                        Text(context.state.phase.title + (context.attributes.model.isEmpty ? "" : " · \(context.attributes.model)"))
                            .font(.caption2)
                            .foregroundStyle(context.state.phase.tint)
                            .lineLimit(1)
                    }
                }
                DynamicIslandExpandedRegion(.bottom) {
                    HStack(alignment: .bottom, spacing: 8) {
                        PreviewText(state: context.state, lines: 3)
                        if !context.state.isFinished {
                            Button(intent: StopGenerationIntent(jobId: context.attributes.jobId)) {
                                Image(systemName: "stop.fill")
                                    .font(.caption.weight(.semibold))
                                    .padding(8)
                                    .background(Color.white.opacity(0.16), in: Circle())
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, 4)
                }
            } compactLeading: {
                PhaseIcon(phase: context.state.phase)
            } compactTrailing: {
                if context.state.isFinished {
                    Text(context.state.phase.short)
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(context.state.phase.tint)
                } else {
                    ElapsedText(context: context)
                        .font(.caption2.monospacedDigit())
                        .frame(maxWidth: 44)
                }
            } minimal: {
                PhaseIcon(phase: context.state.phase)
            }
            .widgetURL(context.attributes.deepLinkURL)
            .keylineTint(context.state.phase.tint)
        }
    }
}

// MARK: - Views

private struct LockScreenView: View {
    let context: ActivityViewContext<GenerationAttributes>

    var body: some View {
        ZStack(alignment: .top) {
            LinearGradient(
                colors: [context.state.phase.tint.opacity(0.22), Color.clear],
                startPoint: .top,
                endPoint: .center
            )
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .center, spacing: 8) {
                    StageBadge(phase: context.state.phase)
                    Spacer(minLength: 8)
                    ElapsedText(context: context)
                        .font(.subheadline.weight(.semibold).monospacedDigit())
                        .foregroundStyle(.white.opacity(0.9))
                    if !context.state.isFinished {
                        Button(intent: StopGenerationIntent(jobId: context.attributes.jobId)) {
                            Image(systemName: "stop.fill")
                                .font(.caption2.weight(.bold))
                                .foregroundStyle(.white)
                                .padding(7)
                                .background(Color.white.opacity(0.16), in: Circle())
                        }
                        .buttonStyle(.plain)
                    }
                }

                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    Text(context.attributes.primaryHeading)
                        .font(.headline)
                        .foregroundStyle(.white)
                        .lineLimit(1)
                    if !context.attributes.model.isEmpty && !context.attributes.title.isEmpty {
                        Text("· \(context.attributes.model)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    Spacer(minLength: 4)
                }

                PreviewText(state: context.state, lines: 3)

                if context.state.chars > 0 {
                    HStack {
                        Spacer()
                        let speed = (context.state.phase == .writing ? context.state.charsPerSec : nil)
                            .flatMap { $0 > 0 ? " · \($0)자/초" : nil } ?? ""
                        Text("\(context.state.chars.formatted())자\(speed)")
                            .font(.caption2.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                }
            }
            .foregroundStyle(.white)
            .padding(16)
        }
    }
}

private struct StageBadge: View {
    let phase: GenerationAttributes.ContentState.Phase

    var body: some View {
        HStack(spacing: 6) {
            if phase.isTerminal {
                PhaseIcon(phase: phase)
                    .font(.caption.weight(.semibold))
            } else {
                ProgressView()
                    .progressViewStyle(.circular)
                    .tint(phase.tint)
                    .id(phase)
                    .controlSize(.mini)
            }
            Text(phase.title)
                .font(.caption.weight(.semibold))
        }
        .foregroundStyle(phase.tint)
        .padding(.horizontal, 9)
        .padding(.vertical, 4)
        .background(phase.tint.opacity(0.18), in: Capsule())
    }
}

private struct PhaseIcon: View {
    let phase: GenerationAttributes.ContentState.Phase

    var body: some View {
        Group {
            switch phase {
            case .preparing: Image(systemName: "doc.text.magnifyingglass")
            case .memory: Image(systemName: "square.stack.3d.up")
            case .waiting: Image(systemName: "ellipsis.bubble")
            case .thinking: Image(systemName: "brain")
            case .writing: Image(systemName: "text.bubble")
            case .extras: Image(systemName: "wand.and.stars")
            case .reconnecting: Image(systemName: "arrow.clockwise")
            case .done: Image(systemName: "checkmark.circle.fill")
            case .failed: Image(systemName: "exclamationmark.triangle.fill")
            case .stopped: Image(systemName: "stop.circle.fill")
            }
        }
        .foregroundStyle(phase.tint)
        .symbolEffect(.pulse, isActive: !phase.isTerminal)
    }
}

/// Counts up by itself on the device: it keeps moving even when the app is
/// frozen and cannot send updates.
private struct ElapsedText: View {
    let context: ActivityViewContext<GenerationAttributes>

    var body: some View {
        if let end = context.state.endedAt {
            Text(Duration.seconds(max(0, end.timeIntervalSince(context.attributes.startedAt)))
                .formatted(.time(pattern: .minuteSecond)))
        } else {
            Text(timerInterval: context.attributes.startedAt...Date.distantFuture, countsDown: false)
                .multilineTextAlignment(.trailing)
        }
    }
}

private struct PreviewText: View {
    let state: GenerationAttributes.ContentState
    let lines: Int

    var body: some View {
        let collapsed = state.preview
            .replacingOccurrences(of: "\\s*\\n\\s*", with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        // SwiftUI's .truncationMode(.head) is unreliable on multi-line Text, so
        // trim to the newest ~120 characters ourselves.
        let text = collapsed.count > 120 ? "…" + String(collapsed.suffix(119)) : collapsed
        let showPreview = (state.phase == .writing || state.phase == .extras || state.isFinished) && !text.isEmpty
        if showPreview {
            Text(text)
                .font(.subheadline)
                .foregroundStyle(.white.opacity(0.88))
                .lineLimit(lines)
                .frame(maxWidth: .infinity, alignment: .leading)
        } else if !state.isFinished {
            Text(state.phase.placeholderMessage)
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

private extension Color {
    // PocketRisu DefaultChatScreen.svelte .chat-process-stage-1..4 exact colors
    static let pocketRisuBlue = Color(red: 0.376, green: 0.647, blue: 0.980)   // #60A5FA
    static let pocketRisuRose = Color(red: 0.859, green: 0.153, blue: 0.467)   // #DB2777
    static let pocketRisuTeal = Color(red: 0.204, green: 0.827, blue: 0.600)   // #34D399
    static let pocketRisuPurple = Color(red: 0.545, green: 0.361, blue: 0.965) // #8B5CF6
    static let pocketRisuDone = Color(red: 0.133, green: 0.773, blue: 0.369)   // #22C55E
    static let pocketRisuFail = Color(red: 0.937, green: 0.267, blue: 0.267)   // #EF4444
}

private extension GenerationAttributes {
    var primaryHeading: String {
        if !title.isEmpty { return title }
        if !model.isEmpty { return model }
        return "PocketRisu"
    }

    var deepLinkURL: URL? {
        var comps = URLComponents()
        comps.scheme = "pocketrisu"
        comps.host = "open"
        comps.queryItems = [URLQueryItem(name: "jobId", value: jobId)]
        return comps.url
    }
}

private extension GenerationAttributes.ContentState.Phase {
    var isTerminal: Bool { self == .done || self == .failed || self == .stopped }

    var title: String {
        switch self {
        case .preparing: "준비 중"
        case .memory: "메모리 처리"
        case .waiting: "응답 대기"
        case .thinking: "생각 중"
        case .writing: "응답 생성 중"
        case .extras: "후처리 중"
        case .reconnecting: "재연결 중"
        case .done: "응답 완료"
        case .failed: "생성 실패"
        case .stopped: "중지됨"
        }
    }

    var placeholderMessage: String {
        switch self {
        case .preparing: "프롬프트와 로어북을 준비하는 중이에요…"
        case .memory: "메모리(기억)를 정리하는 중이에요…"
        case .thinking: "모델이 생각하는 중이에요…"
        case .extras: "Lightboard 후처리를 진행하는 중이에요…"
        case .reconnecting: "페이지를 다시 불러오는 중이에요…"
        default: "응답을 기다리는 중이에요…"
        }
    }

    var short: String {
        switch self {
        case .done: "완료"
        case .failed: "실패"
        case .stopped: "중지"
        default: ""
        }
    }

    var tint: Color {
        switch self {
        case .preparing, .reconnecting: .pocketRisuBlue
        case .memory: .pocketRisuRose
        case .waiting, .thinking, .writing: .pocketRisuTeal
        case .extras: .pocketRisuPurple
        case .done: .pocketRisuDone
        case .failed: .pocketRisuFail
        case .stopped: .gray
        }
    }
}
