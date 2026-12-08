import ActivityKit
import AppIntents
import Foundation

extension Notification.Name {
    static let pocketRisuStopRequested = Notification.Name("com.pocketrisu.app.stopRequested")
}

/// Interactive Live Activity button intent (iOS 17+): executes in the host app
/// process without opening the app or requiring App Groups.
struct StopGenerationIntent: LiveActivityIntent {
    static var title: LocalizedStringResource = "응답 생성 중지"
    static var description = IntentDescription("진행 중인 AI 응답 생성을 중지합니다.")

    @Parameter(title: "Job ID")
    var jobId: String

    init() { self.jobId = "" }
    init(jobId: String) { self.jobId = jobId }

    func perform() async throws -> some IntentResult {
        await MainActor.run {
            NotificationCenter.default.post(
                name: .pocketRisuStopRequested,
                object: nil,
                userInfo: ["jobId": jobId]
            )
        }
        return .result()
    }
}

/// One Live Activity per chat generation (one server model job).
/// Shared by the app (which starts and updates it) and the widget (which draws it).
struct GenerationAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        enum Phase: String, Codable, Hashable {
            /// Stage 1 (#60A5FA blue): prompt / lorebook preparation.
            case preparing
            /// Stage 2 (#DB2777 rose/red): memory processing (HypaV3).
            case memory
            /// Stage 3 (#34D399 emerald/teal): model request created, no answer bytes yet.
            case waiting
            /// Stage 3 (#34D399 emerald/teal): only reasoning/thought deltas so far.
            case thinking
            /// Stage 3 (#34D399 emerald/teal): answer text is arriving.
            case writing
            /// Stage 4 (#8B5CF6 purple): post-processing (Lightboard modules, scripts).
            case extras
            /// Web process died in the background; reloading to pick the server job back up.
            case reconnecting
            case done
            case failed
            case stopped
        }

        var phase: Phase
        /// Characters of answer text received so far.
        var chars: Int
        /// Approximate generation speed in characters/sec while writing.
        var charsPerSec: Int?
        /// Tail of the answer text (kept short: the whole payload must stay under 4 KB).
        var preview: String
        var endedAt: Date?

        var isFinished: Bool {
            phase == .done || phase == .failed || phase == .stopped
        }
    }

    /// Job identifier (`chat:<chatKey>` or legacy server job id) for deep-link & stop.
    var jobId: String
    /// Character the answer is for (empty when unknown).
    var title: String
    /// Model / preset label the generation runs on.
    var model: String
    var startedAt: Date
}
