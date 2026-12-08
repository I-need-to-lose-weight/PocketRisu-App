import ActivityKit
import Foundation
import UIKit
import UserNotifications

/// Turns the page's generation events into a Live Activity (Lock Screen,
/// Dynamic Island), keeps the app awake meanwhile, and notifies when an
/// answer finishes while the app is in the background.
@MainActor
final class GenerationTracker {
    static let shared = GenerationTracker()

    private struct Tracked {
        let token = UUID()
        let attributes: GenerationAttributes
        var activity: Activity<GenerationAttributes>?
        var state: GenerationAttributes.ContentState
        var recovering: Bool = false
        var firstTextAt: Date?
        var lastPushed: Date
        var lastEvent: Date
    }

    private var tracked: [String: Tracked] = [:]
    private var pendingPush: [String: Task<Void, Never>] = [:]
    private var updateTasks: [String: Task<Void, Never>] = [:]
    private var watchdog: Timer?
    private var recoveryTask: Task<Void, Never>?
    private var stopObserver: NSObjectProtocol?

    var onStopRequested: ((String) -> Void)?
    var onOpenChatRequested: ((String) -> Void)?

    /// No event from the page for this long (it stayed frozen, or reloaded and
    /// never picked the job up again): give up on that job.
    private let staleAfter: TimeInterval = 30 * 60
    /// Grace period to keep audio keep-alive & Live Activity alive while a
    /// terminated web process reloads and re-attaches to its server job.
    private let recoveryGrace: TimeInterval = 25
    /// Live Activity updates are budgeted by the system; one every ~2 s is plenty.
    private let minPushInterval: TimeInterval = 2

    private init() {
        stopObserver = NotificationCenter.default.addObserver(
            forName: .pocketRisuStopRequested,
            object: nil,
            queue: .main
        ) { [weak self] note in
            guard let jobId = note.userInfo?["jobId"] as? String, !jobId.isEmpty else { return }
            MainActor.assumeIsolated { self?.onStopRequested?(jobId) }
        }
    }

    // MARK: Events from the page

    func handle(_ body: [String: Any]) {
        guard let type = body["type"] as? String,
              let jobId = body["jobId"] as? String, !jobId.isEmpty else { return }
        switch type {
        case "start":
            start(jobId: jobId,
                  title: body["title"] as? String ?? "",
                  model: body["model"] as? String ?? "",
                  stage: body["stage"] as? Int ?? 0)
        case "progress":
            progress(jobId: jobId,
                     chars: body["chars"] as? Int ?? 0,
                     preview: body["preview"] as? String ?? "",
                     thinking: body["thinking"] as? Bool ?? false,
                     extras: body["extras"] as? Bool ?? false,
                     stage: body["stage"] as? Int ?? 0)
        case "end":
            let phase: GenerationAttributes.ContentState.Phase
            switch body["status"] as? String {
            case "done": phase = .done
            case "stopped": phase = .stopped
            default: phase = .failed
            }
            finish(jobId: jobId, phase: phase,
                   chars: body["chars"] as? Int,
                   preview: body["preview"] as? String)
        default:
            break
        }
    }

    /// Live Activities outlive the app: one still running at launch belongs to
    /// a page that died with the previous process. A finished one is left to
    /// its own dismissal.
    func endLeftovers() {
        for activity in Activity<GenerationAttributes>.activities
        where activity.activityState == .active && !activity.content.state.isFinished {
            var state = activity.content.state
            state.phase = .stopped
            state.endedAt = Date()
            Task { await activity.end(.init(state: state, staleDate: nil), dismissalPolicy: .immediate) }
        }
    }

    /// The page's web process died: keep audio keep-alive and the Live Activity
    /// alive briefly while the reloaded page picks up any server-side job, so
    /// iOS does not suspend the reload or block Activity.request in the background.
    func pageWasLost(allowRecovery: Bool = true) {
        if !allowRecovery || tracked.isEmpty {
            recoveryTask?.cancel()
            recoveryTask = nil
            for jobId in Array(tracked.keys) {
                end(jobId: jobId, finalState: nil)
            }
            return
        }
        let now = Date()
        for jobId in Array(tracked.keys) {
            guard var t = tracked[jobId] else { continue }
            t.recovering = true
            t.state.phase = .reconnecting
            t.lastEvent = now
            tracked[jobId] = t
            push(jobId)
        }
        recoveryTask?.cancel()
        recoveryTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64((self?.recoveryGrace ?? 25) * 1_000_000_000))
            guard !Task.isCancelled, let self else { return }
            for (jobId, t) in self.tracked where t.recovering {
                self.end(jobId: jobId, finalState: nil)
            }
        }
    }

    /// Called when the app returns to the foreground: if a job started in the
    /// background when iOS refused Activity.request(), create its Live Activity now.
    func ensureLiveActivitiesIfNeeded() {
        guard ActivityAuthorizationInfo().areActivitiesEnabled else { return }
        for (jobId, var t) in tracked where t.activity == nil && !t.state.isFinished {
            do {
                t.activity = try Activity.request(attributes: t.attributes,
                                                  content: .init(state: t.state, staleDate: nil),
                                                  pushType: nil)
                t.lastPushed = Date()
                tracked[jobId] = t
            } catch {
                NSLog("[Generation] deferred Live Activity refused: \(error)")
            }
        }
    }

    func openChat(jobId: String) {
        guard !jobId.isEmpty else { return }
        onOpenChatRequested?(jobId)
    }

    // MARK: -

    private func start(jobId: String, title: String, model: String, stage: Int = 0) {
        if var existing = tracked[jobId] {
            guard existing.recovering else { return }
            existing.recovering = false
            existing.state.phase = Self.phaseFor(stage: stage, chars: existing.state.chars, thinking: false, extras: false)
            existing.lastEvent = Date()
            tracked[jobId] = existing
            push(jobId)
            if !tracked.values.contains(where: \.recovering) {
                recoveryTask?.cancel()
                recoveryTask = nil
            }
            return
        }
        let initialPhase = Self.phaseFor(stage: stage, chars: 0, thinking: false, extras: false)
        let state = GenerationAttributes.ContentState(phase: initialPhase, chars: 0, charsPerSec: nil, preview: "", endedAt: nil)
        let attributes = GenerationAttributes(jobId: jobId,
                                              title: title,
                                              model: model.isEmpty ? "PocketRisu" : model,
                                              startedAt: Date())
        var activity: Activity<GenerationAttributes>?
        if ActivityAuthorizationInfo().areActivitiesEnabled {
            do {
                activity = try Activity.request(attributes: attributes,
                                                content: .init(state: state, staleDate: nil),
                                                pushType: nil)
            } catch {
                NSLog("[Generation] Live Activity refused: \(error)")
            }
        }
        tracked[jobId] = Tracked(attributes: attributes, activity: activity, state: state, lastPushed: Date(), lastEvent: Date())
        KeepAlive.shared.start()
        startWatchdog()
    }

    private func progress(jobId: String, chars: Int, preview: String, thinking: Bool, extras: Bool, stage: Int = 0) {
        guard var t = tracked[jobId] else { return }
        let now = Date()
        let wasRecovering = t.recovering
        t.recovering = false
        t.lastEvent = now
        if chars > 0 && t.firstTextAt == nil { t.firstTextAt = now }
        t.state.chars = chars
        t.state.preview = Self.clip(preview)
        let previousPhase = t.state.phase
        let phase = Self.phaseFor(stage: stage, chars: chars, thinking: thinking, extras: extras)
        t.state.phase = phase
        if phase == .writing, let first = t.firstTextAt {
            let elapsed = now.timeIntervalSince(first)
            if elapsed >= 1.5 {
                let cps = Int(Double(chars) / elapsed)
                t.state.charsPerSec = cps > 0 ? cps : nil
            }
        } else {
            t.state.charsPerSec = nil
        }
        tracked[jobId] = t
        if wasRecovering && !tracked.values.contains(where: \.recovering) {
            recoveryTask?.cancel()
            recoveryTask = nil
        }
        let phaseChanged = phase != previousPhase
        let briefMemoryExit = previousPhase == .memory && phase == .preparing
        schedulePush(jobId, immediate: phaseChanged && !briefMemoryExit,
                     coalesceDelay: briefMemoryExit ? 0.15 : nil)
    }

    private static func phaseFor(stage: Int, chars: Int, thinking: Bool, extras: Bool) -> GenerationAttributes.ContentState.Phase {
        if extras || stage == 4 { return .extras }
        if chars > 0 { return .writing }
        if thinking { return .thinking }
        if stage == 3 { return .waiting }
        if stage == 2 { return .memory }
        if stage == 1 { return .preparing }
        return .waiting
    }

    private func finish(jobId: String, phase: GenerationAttributes.ContentState.Phase, chars: Int?, preview: String?) {
        guard var t = tracked[jobId] else { return }
        t.state.phase = phase
        if let chars { t.state.chars = chars }
        if let preview { t.state.preview = Self.clip(preview) }
        t.state.endedAt = Date()
        tracked[jobId] = t
        if UIApplication.shared.applicationState != .active {
            notify(phase: phase, attributes: t.attributes, chars: t.state.chars, preview: t.state.preview)
        }
        end(jobId: jobId, finalState: t.state)
    }

    private func end(jobId: String, finalState: GenerationAttributes.ContentState?) {
        guard let t = tracked.removeValue(forKey: jobId) else { return }
        pendingPush.removeValue(forKey: jobId)?.cancel()
        let previousUpdate = updateTasks.removeValue(forKey: jobId)
        if let activity = t.activity {
            let state = finalState ?? {
                var s = t.state
                s.phase = .stopped
                s.endedAt = Date()
                return s
            }()
            // A finished answer stays on the Lock Screen for a while; a stop
            // or a lost page goes away at once.
            let policy: ActivityUIDismissalPolicy = state.phase == .done || state.phase == .failed
                ? .after(Date().addingTimeInterval(15 * 60))
                : .immediate
            Task {
                _ = await previousUpdate?.value
                await activity.end(.init(state: state, staleDate: nil), dismissalPolicy: policy)
            }
        }
        if tracked.isEmpty {
            KeepAlive.shared.stop()
            watchdog?.invalidate()
            watchdog = nil
            recoveryTask?.cancel()
            recoveryTask = nil
        } else if !tracked.values.contains(where: \.recovering) {
            recoveryTask?.cancel()
            recoveryTask = nil
        }
    }

    private func schedulePush(_ jobId: String, immediate: Bool = false, coalesceDelay: TimeInterval? = nil) {
        guard let t = tracked[jobId], t.activity != nil else { return }
        if immediate {
            pendingPush.removeValue(forKey: jobId)?.cancel()
            push(jobId)
            return
        }
        let wait: TimeInterval
        if let coalesceDelay {
            pendingPush.removeValue(forKey: jobId)?.cancel()
            wait = coalesceDelay
        } else {
            wait = t.lastPushed.addingTimeInterval(minPushInterval).timeIntervalSinceNow
            if wait <= 0 {
                pendingPush.removeValue(forKey: jobId)?.cancel()
                push(jobId)
                return
            }
            if pendingPush[jobId] != nil { return }
        }
        let token = t.token
        pendingPush[jobId] = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
            guard !Task.isCancelled, let self else { return }
            self.pendingPush.removeValue(forKey: jobId)
            guard self.tracked[jobId]?.token == token else { return }
            self.push(jobId)
        }
    }

    private func push(_ jobId: String) {
        guard var t = tracked[jobId], let activity = t.activity else { return }
        t.lastPushed = Date()
        tracked[jobId] = t
        let state = t.state
        let previous = updateTasks[jobId]
        updateTasks[jobId] = Task {
            _ = await previous?.value
            await activity.update(.init(state: state, staleDate: nil))
        }
    }

    private func startWatchdog() {
        guard watchdog == nil else { return }
        watchdog = Timer.scheduledTimer(withTimeInterval: 60, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated {
                guard let self else { return }
                let now = Date()
                for (jobId, t) in self.tracked where now.timeIntervalSince(t.lastEvent) > self.staleAfter {
                    self.end(jobId: jobId, finalState: nil)
                }
            }
        }
    }

    private func notify(phase: GenerationAttributes.ContentState.Phase, attributes: GenerationAttributes?, chars: Int, preview: String) {
        let content = UNMutableNotificationContent()
        let statusLabel: String
        switch phase {
        case .done: statusLabel = "응답 완료"
        case .failed: statusLabel = "생성 실패"
        default: return
        }
        let charTitle = attributes?.title ?? ""
        content.title = charTitle.isEmpty ? statusLabel : "\(charTitle) · \(statusLabel)"
        var subParts: [String] = []
        if let model = attributes?.model, !model.isEmpty { subParts.append(model) }
        if chars > 0 { subParts.append("\(chars.formatted())자") }
        content.subtitle = subParts.joined(separator: " · ")
        let tail = Self.flatten(preview)
        content.body = tail.isEmpty ? "탭해서 확인하세요." : String(tail.suffix(160))
        content.sound = .default
        if let jobId = attributes?.jobId, !jobId.isEmpty {
            content.userInfo = ["jobId": jobId]
        }
        let request = UNNotificationRequest(identifier: UUID().uuidString, content: content, trigger: nil)
        UNUserNotificationCenter.current().add(request)
    }

    /// Keeps the Live Activity payload well under the 4 KB limit.
    private static func clip(_ s: String) -> String {
        String(s.suffix(200))
    }

    private static func flatten(_ s: String) -> String {
        s.replacingOccurrences(of: "\\s*\\n\\s*", with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
