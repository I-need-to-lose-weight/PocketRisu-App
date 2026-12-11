package com.pocketrisu.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.Locale

/**
 * Turns the page's generation events into a live notification — a Live Update
 * (Android 16 promoted ongoing notification), which One UI shows in the Now Bar
 * and the status bar chip — keeps the app running meanwhile through
 * [GenerationService], and notifies when an answer finishes while the app is
 * in the background.
 *
 * Main thread only.
 */
@SuppressLint("StaticFieldLeak") // holds the application context only
object GenerationTracker {
    // Colors match PocketRisu's chat-process-stage-1..4 spinner exactly:
    //   Stage 1 (blue)   #60A5FA — prompt/lorebook preparation
    //   Stage 2 (rose)   #DB2777 — memory processing (HypaV3)
    //   Stage 3 (teal)   #34D399 — AI generation (waiting / thinking / writing)
    //   Stage 4 (purple) #8B5CF6 — post-processing (Lightboard / scripts)
    enum class Phase(val title: String, val tint: Int, val iconRes: Int) {
        PREPARING("준비 중", COLOR_STAGE_1, R.drawable.ic_stat_prepare),
        MEMORY("메모리 처리", COLOR_STAGE_2, R.drawable.ic_stat_memory),
        WAITING("응답 대기", COLOR_STAGE_3, R.drawable.ic_stat_writing),
        THINKING("생각 중", COLOR_STAGE_3, R.drawable.ic_stat_writing),
        WRITING("응답 생성 중", COLOR_STAGE_3, R.drawable.ic_stat_writing),
        EXTRAS("후처리 중", COLOR_STAGE_4, R.drawable.ic_stat_extras),
        RECONNECTING("재연결 중", COLOR_STAGE_1, R.drawable.ic_stat_cube),
        DONE("응답 완료", 0xFF22C55E.toInt(), R.drawable.ic_stat_cube),
        FAILED("생성 실패", 0xFFEF4444.toInt(), R.drawable.ic_stat_cube),
        STOPPED("중지됨", Color.GRAY, R.drawable.ic_stat_cube);
    }

    private class Job(
        val jobId: String,
        val notificationId: Int,
        var title: String,
        var model: String,
        /** Wall clock, for the notification's chronometer. */
        val startedAt: Long,
    ) {
        var phase = Phase.WAITING
        var chars = 0
        var preview = ""
        var recovering = false
        var firstTextAt = 0L
        var lastEvent = SystemClock.elapsedRealtime()
        var lastPushed = 0L
        var pendingPush: Runnable? = null

        val subtitle: String get() = listOf(title, model).filter { it.isNotEmpty() }.joinToString(" · ")
    }

    const val EXTRA_OPEN_JOB_ID = "open_job_id"

    private const val COLOR_STAGE_1 = 0xFF60A5FA.toInt() // blue: preparing
    private const val COLOR_STAGE_2 = 0xFFDB2777.toInt() // rose/red: memory
    private const val COLOR_STAGE_3 = 0xFF34D399.toInt() // emerald/teal: generating
    private const val COLOR_STAGE_4 = 0xFF8B5CF6.toInt() // violet/purple: post-processing

    private const val TAG = "Generation"
    /** No event from the page for this long: give up on that job. */
    private const val STALE_AFTER_MS = 30 * 60 * 1000L
    /** Grace period to keep FGS alive while a crashed renderer reloads and re-attaches. */
    private const val RECOVERY_GRACE_MS = 25_000L
    /** The system drops bursts of updates anyway; once a second is plenty. */
    private const val MIN_PUSH_INTERVAL_MS = 1000L
    private const val PREVIEW_CHARS = 200

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val jobs = LinkedHashMap<String, Job>()
    private var nextNotificationId = 1000

    /** Set by the visible MainActivity. */
    var appVisible = false
    /** Called with true when the first generation starts, false when the last ends. */
    var onRunningChanged: ((Boolean) -> Unit)? = null
    /** Called when the user taps the Stop action on a live notification. */
    var onStopRequested: ((String) -> Unit)? = null

    private var service: GenerationService? = null
    private var foregroundId: Int? = null

    val isRunning: Boolean get() = jobs.isNotEmpty()

    fun init(context: Context) {
        app = context.applicationContext
    }

    // ---- events from the page ----

    fun handle(msg: JSONObject) {
        val jobId = msg.optString("jobId")
        if (jobId.isEmpty()) return
        when (msg.optString("type")) {
            "start" -> start(jobId, msg.optString("title"), msg.optString("model"), msg.optInt("stage", 0))
            "progress" -> progress(
                jobId,
                chars = msg.optInt("chars"),
                preview = msg.optString("preview"),
                thinking = msg.optBoolean("thinking"),
                extras = msg.optBoolean("extras"),
                stage = msg.optInt("stage", 0),
            )
            "end" -> finish(
                jobId,
                phase = when (msg.optString("status")) {
                    "done" -> Phase.DONE
                    "stopped" -> Phase.STOPPED
                    else -> Phase.FAILED
                },
                chars = if (msg.has("chars")) msg.optInt("chars") else null,
                preview = if (msg.has("preview")) msg.optString("preview") else null,
            )
        }
    }

    /** The page's renderer died: keep the foreground service alive briefly while
     *  the reloaded page picks up any server-side job, so Android does not block
     *  restarting the service from the background. */
    fun pageWasLost(allowRecovery: Boolean = true) {
        if (!allowRecovery || jobs.isEmpty()) {
            main.removeCallbacks(recoveryTimeout)
            for (jobId in jobs.keys.toList()) end(jobId, notifyPhase = null)
            return
        }
        for (job in jobs.values) {
            job.recovering = true
            job.phase = Phase.RECONNECTING
            job.lastEvent = SystemClock.elapsedRealtime()
            post(job)
        }
        main.removeCallbacks(recoveryTimeout)
        main.postDelayed(recoveryTimeout, RECOVERY_GRACE_MS)
    }

    fun requestStop(jobId: String) {
        onStopRequested?.invoke(jobId)
    }

    /** API 36 diagnostic: checks whether our live notification satisfies Live Update promotion rules. */
    fun hasPromotableCharacteristics(): Boolean? {
        if (Build.VERSION.SDK_INT < 36) return null
        val sample = Job("diag", 0, "진단", "PocketRisu", System.currentTimeMillis()).apply {
            phase = Phase.WRITING
            chars = 120
            preview = "진단용 미리보기"
        }
        return build(sample).hasPromotableCharacteristics()
    }

    /** At launch: live notifications left by a process that died. */
    fun endLeftovers() {
        val nm = app.getSystemService(NotificationManager::class.java)
        for (sbn in nm.activeNotifications) {
            if (sbn.notification.channelId == PocketRisuApp.CHANNEL_LIVE) nm.cancel(sbn.tag, sbn.id)
        }
    }

    // ---- service hand-off ----

    /** GenerationService started: it becomes foreground with the oldest job's notification. */
    internal fun attach(s: GenerationService): Pair<Int, Notification>? {
        val job = jobs.values.firstOrNull() ?: return null
        service = s
        foregroundId = job.notificationId
        return job.notificationId to build(job)
    }

    internal fun detach(s: GenerationService) {
        if (service === s) {
            service = null
            foregroundId = null
        }
    }

    // ---- lifecycle of one job ----

    private fun start(jobId: String, title: String, model: String, stage: Int = 0) {
        val existing = jobs[jobId]
        if (existing != null) {
            if (!existing.recovering) return
            existing.recovering = false
            if (title.isNotEmpty()) existing.title = title
            if (model.isNotEmpty()) existing.model = model
            existing.phase = phaseFor(stage, existing.chars, thinking = false, extras = false)
            existing.lastEvent = SystemClock.elapsedRealtime()
            post(existing)
            if (jobs.values.none { it.recovering }) main.removeCallbacks(recoveryTimeout)
            return
        }
        val wasRunning = isRunning
        val job = Job(jobId, nextNotificationId++, title, model.ifEmpty { "PocketRisu" }, System.currentTimeMillis()).apply {
            phase = phaseFor(stage, chars = 0, thinking = false, extras = false)
        }
        jobs[jobId] = job
        post(job)
        if (service == null) {
            try {
                ContextCompat.startForegroundService(app, Intent(app, GenerationService::class.java))
            } catch (e: Exception) {
                // Started from the background (a page reloaded there picking a job
                // up again): the notification still shows, without the service.
                Log.w(TAG, "foreground service refused", e)
            }
        }
        if (!wasRunning) {
            onRunningChanged?.invoke(true)
            main.postDelayed(watchdog, 60_000)
        }
    }

    private fun progress(jobId: String, chars: Int, preview: String, thinking: Boolean, extras: Boolean, stage: Int = 0) {
        val job = jobs[jobId] ?: return
        if (job.recovering) {
            job.recovering = false
            if (jobs.values.none { it.recovering }) main.removeCallbacks(recoveryTimeout)
        }
        job.lastEvent = SystemClock.elapsedRealtime()
        if (chars > 0 && job.firstTextAt == 0L) job.firstTextAt = job.lastEvent
        job.chars = chars
        job.preview = clip(preview)
        val previousPhase = job.phase
        val phase = phaseFor(stage, chars, thinking, extras)
        job.phase = phase
        val phaseChanged = phase != previousPhase
        val briefMemoryExit = previousPhase == Phase.MEMORY && phase == Phase.PREPARING
        schedulePush(
            job,
            immediate = phaseChanged && !briefMemoryExit,
            coalesceDelayMs = if (briefMemoryExit) 150L else null,
        )
    }

    private fun phaseFor(stage: Int, chars: Int, thinking: Boolean, extras: Boolean): Phase = when {
        extras || stage == 4 -> Phase.EXTRAS
        chars > 0 -> Phase.WRITING
        thinking -> Phase.THINKING
        stage == 3 -> Phase.WAITING
        stage == 2 -> Phase.MEMORY
        stage == 1 -> Phase.PREPARING
        else -> Phase.WAITING
    }

    private fun finish(jobId: String, phase: Phase, chars: Int?, preview: String?) {
        val job = jobs[jobId] ?: return
        job.phase = phase
        if (chars != null) job.chars = chars
        if (preview != null) job.preview = clip(preview)
        end(jobId, notifyPhase = phase)
    }

    private fun end(jobId: String, notifyPhase: Phase?) {
        val job = jobs.remove(jobId) ?: return
        job.pendingPush?.let { main.removeCallbacks(it) }
        job.pendingPush = null
        val nm = NotificationManagerCompat.from(app)
        val s = service
        if (s != null && foregroundId == job.notificationId) {
            val next = jobs.values.firstOrNull()
            if (next != null) {
                foregroundId = next.notificationId
                s.switchTo(next.notificationId, build(next))
            } else {
                s.finish()
                service = null
                foregroundId = null
            }
        }
        nm.cancel(job.notificationId)

        if (!appVisible && (notifyPhase == Phase.DONE || notifyPhase == Phase.FAILED)) {
            notifyFinished(job, notifyPhase)
        }
        if (jobs.isEmpty()) {
            main.removeCallbacks(watchdog)
            main.removeCallbacks(recoveryTimeout)
            onRunningChanged?.invoke(false)
        } else if (jobs.values.none { it.recovering }) {
            main.removeCallbacks(recoveryTimeout)
        }
    }

    // ---- notifications ----

    private fun schedulePush(job: Job, immediate: Boolean = false, coalesceDelayMs: Long? = null) {
        if (immediate) {
            job.pendingPush?.let { main.removeCallbacks(it) }
            job.pendingPush = null
            post(job)
            return
        }
        val wait: Long
        if (coalesceDelayMs != null) {
            job.pendingPush?.let { main.removeCallbacks(it) }
            job.pendingPush = null
            wait = coalesceDelayMs
        } else {
            wait = job.lastPushed + MIN_PUSH_INTERVAL_MS - SystemClock.elapsedRealtime()
            if (wait <= 0L) {
                job.pendingPush?.let { main.removeCallbacks(it) }
                job.pendingPush = null
                post(job)
                return
            }
            if (job.pendingPush != null) return
        }
        val task = Runnable {
            job.pendingPush = null
            if (jobs[job.jobId] === job) post(job)
        }
        job.pendingPush = task
        main.postDelayed(task, wait)
    }

    private fun post(job: Job) {
        job.lastPushed = SystemClock.elapsedRealtime()
        if (!canNotify()) return
        try {
            NotificationManagerCompat.from(app).notify(job.notificationId, build(job))
        } catch (e: SecurityException) {
            Log.w(TAG, "notify refused", e)
        }
    }

    private fun build(job: Job): Notification {
        val hidePreview = AppLock.shouldHideNotificationPreview(app)
        val preview = if (hidePreview) "" else flatten(job.preview)
        val stageMessage = when (job.phase) {
            Phase.PREPARING -> "프롬프트와 로어북을 준비하는 중이에요…"
            Phase.MEMORY -> "메모리(기억)를 정리하는 중이에요…"
            Phase.THINKING -> "모델이 생각하는 중이에요…"
            Phase.WRITING -> "응답을 생성하는 중이에요…"
            Phase.EXTRAS -> "Lightboard 후처리를 진행하는 중이에요…"
            Phase.RECONNECTING -> "페이지를 다시 불러오는 중이에요…"
            else -> "응답을 기다리는 중이에요…"
        }
        val showPreview = !hidePreview && (job.phase == Phase.WRITING || (job.phase == Phase.EXTRAS && preview.isNotEmpty()))
        val body = if (showPreview) preview.ifEmpty { stageMessage } else stageMessage
        val collapsedBody = if (body.length > 80) "…${body.takeLast(79)}" else body
        val displayTitle = if (hidePreview) "" else job.title
        val title = if (displayTitle.isNotEmpty()) "$displayTitle · ${job.phase.title}" else job.phase.title
        val sub = buildSubText(job)

        val b = NotificationCompat.Builder(app, PocketRisuApp.CHANNEL_LIVE)
            .setSmallIcon(job.phase.iconRes)
            .setContentTitle(title)
            .setContentText(collapsedBody)
            .setSubText(sub)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setProgress(0, 0, true)
            .setColor(job.phase.tint)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openApp(job.jobId, job.notificationId))
            .addAction(0, "중지", stopJobIntent(job))
            // Counts up on its own: it keeps moving even when the page sends nothing.
            .setWhen(job.startedAt)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            // Live Update: Now Bar, lock screen and the status bar chip (Android 16+).
            .setRequestPromotedOngoing(true)
        shortChip(job)?.let { b.setShortCriticalText(it) }
        return b.build()
    }

    private fun buildSubText(job: Job): String {
        val parts = mutableListOf<String>()
        if (job.model.isNotEmpty()) parts.add(job.model)
        if (job.chars > 0) {
            parts.add(formatChars(job.chars))
            if (job.phase == Phase.WRITING && job.firstTextAt > 0L) {
                val elapsedMs = SystemClock.elapsedRealtime() - job.firstTextAt
                if (elapsedMs >= 1500L) {
                    val cps = (job.chars * 1000L / elapsedMs).toInt()
                    if (cps > 0) parts.add("${cps}자/초")
                }
            }
        }
        return parts.joinToString(" · ")
    }

    private fun shortChip(job: Job): String? = when (job.phase) {
        Phase.PREPARING -> "준비"
        Phase.MEMORY -> "메모리"
        Phase.THINKING -> "생각 중"
        Phase.WRITING -> formatChars(job.chars)
        Phase.EXTRAS -> "후처리"
        Phase.RECONNECTING -> "재연결"
        else -> null
    }

    private fun notifyFinished(job: Job, phase: Phase) {
        if (!canNotify()) return
        val hidePreview = AppLock.shouldHideNotificationPreview(app)
        val tail = if (hidePreview) "" else flatten(job.preview)
        val body = if (tail.isEmpty()) "탭해서 확인하세요." else tail.takeLast(160)
        val statusLabel = if (phase == Phase.DONE) "응답 완료" else "생성 실패"
        val displayTitle = if (hidePreview) "" else job.title
        val title = if (displayTitle.isNotEmpty()) "$displayTitle · $statusLabel" else statusLabel
        val subParts = mutableListOf<String>()
        if (job.model.isNotEmpty()) subParts.add(job.model)
        if (job.chars > 0) subParts.add(formatChars(job.chars))
        val doneId = nextNotificationId++
        val n = NotificationCompat.Builder(app, PocketRisuApp.CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_stat_cube)
            .setContentTitle(title)
            .setSubText(subParts.joinToString(" · "))
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setColor(phase.tint)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(openApp(job.jobId, doneId))
            .build()
        try {
            NotificationManagerCompat.from(app).notify(doneId, n)
        } catch (e: SecurityException) {
            Log.w(TAG, "notify refused", e)
        }
    }

    private fun openApp(jobId: String, requestCode: Int): PendingIntent {
        val intent = Intent(app, MainActivity::class.java)
            .putExtra(EXTRA_OPEN_JOB_ID, jobId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(app, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun stopJobIntent(job: Job): PendingIntent {
        val intent = Intent(app, GenerationService::class.java)
            .setAction(GenerationService.ACTION_STOP_JOB)
            .putExtra(GenerationService.EXTRA_JOB_ID, job.jobId)
        return PendingIntent.getService(app, job.notificationId + 50_000, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    // Not checkSelfPermission(POST_NOTIFICATIONS): before Android 13 that permission
    // does not exist and always reads as denied.
    private fun canNotify(): Boolean = NotificationManagerCompat.from(app).areNotificationsEnabled()

    private val recoveryTimeout = Runnable {
        for (job in jobs.values.toList()) {
            if (job.recovering) end(job.jobId, notifyPhase = null)
        }
    }

    private val watchdog = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            for (job in jobs.values.toList()) {
                if (now - job.lastEvent > STALE_AFTER_MS) end(job.jobId, notifyPhase = null)
            }
            if (jobs.isNotEmpty()) main.postDelayed(this, 60_000)
        }
    }

    private fun clip(s: String) = s.takeLast(PREVIEW_CHARS)

    private fun flatten(s: String) = s.replace(Regex("\\s*\\n\\s*"), " ").trim()

    /** 1234 → "1,234자", 12345 → "1.2만자". */
    private fun formatChars(n: Int): String =
        if (n >= 10_000) String.format(Locale.ROOT, "%.1f만자", n / 10_000.0) else String.format(Locale.ROOT, "%,d자", n)
}
