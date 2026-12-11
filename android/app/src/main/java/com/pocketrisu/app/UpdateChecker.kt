package com.pocketrisu.app

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Checks GitHub Releases for a newer PocketRisu-App version, downloads the
 * release APK into cache with progress UI, and hands it to Android's package
 * installer via FileProvider.
 */
object UpdateChecker {
    data class Release(
        val tag: String,
        val version: String,
        val htmlUrl: String,
        val apkUrl: String?,
        val notes: String,
    )

    private const val TAG = "UpdateChecker"
    private const val LATEST_API = "https://api.github.com/repos/I-need-to-lose-weight/PocketRisu-App/releases/latest"
    private const val RELEASES_PAGE = "https://github.com/I-need-to-lose-weight/PocketRisu-App/releases/latest"
    private const val RESUME_COOLDOWN_MS = 30L * 60 * 1000
    private const val KEY_LAST_CHECK = "update_last_check_ms"
    private const val KEY_SKIPPED_TAG = "update_skipped_tag"
    private const val MAX_APK_BYTES = 100L * 1024 * 1024

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var checking = false

    @Volatile
    private var pendingInstallApk: File? = null

    fun cleanupOldApks(context: Context) {
        io.execute {
            try {
                File(context.cacheDir, "updates").listFiles()?.forEach { it.delete() }
            } catch (_: Exception) {}
        }
    }

    /** If the user just granted "install unknown apps" permission, resume installing the downloaded APK. */
    fun resumePendingInstallIfPermitted(activity: Activity) {
        val apk = pendingInstallApk ?: return
        if (!apk.exists()) {
            pendingInstallApk = null
            return
        }
        if (activity.packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = null
            launchInstaller(activity, apk)
        }
    }

    /** Background check on launch (`force = true`: always check) or foreground resume (30 min cooldown). */
    fun checkAutomatically(activity: Activity, force: Boolean = true) {
        val prefs = AppSettings.prefs(activity)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong(KEY_LAST_CHECK, 0L) < RESUME_COOLDOWN_MS) return
        check(activity, manual = false, onStatus = null)
    }

    /** Manual check from Settings (bypasses cooldown and skipped version). */
    fun checkManually(activity: Activity, onStatus: (String) -> Unit) {
        check(activity, manual = true, onStatus = onStatus)
    }

    private fun check(activity: Activity, manual: Boolean, onStatus: ((String) -> Unit)?) {
        if (checking) return
        checking = true
        val appCtx = activity.applicationContext
        val currentVersion = BuildConfig.VERSION_NAME
        if (manual) main.post { onStatus?.invoke("업데이트 확인 중…") }

        io.execute {
            try {
                val release = fetchLatestRelease()
                AppSettings.prefs(appCtx).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                main.post {
                    checking = false
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    if (release == null) {
                        if (manual) onStatus?.invoke("업데이트를 확인하지 못했습니다.")
                        return@post
                    }
                    if (!isNewer(release.version, currentVersion)) {
                        if (manual) onStatus?.invoke("최신 버전입니다 (v$currentVersion)")
                        return@post
                    }
                    val skipped = AppSettings.prefs(appCtx).getString(KEY_SKIPPED_TAG, null)
                    if (!manual && skipped == release.tag) return@post
                    onStatus?.invoke("새 버전 ${release.tag} 사용 가능")
                    showUpdateDialog(activity, release, currentVersion)
                }
            } catch (e: Exception) {
                Log.w(TAG, "update check failed", e)
                main.post {
                    checking = false
                    if (manual && !activity.isFinishing && !activity.isDestroyed) {
                        onStatus?.invoke("업데이트 확인 실패 (네트워크 확인)")
                    }
                }
            }
        }
    }

    private fun showUpdateDialog(activity: Activity, release: Release, currentVersion: String) {
        val summary = buildString {
            append("현재 버전: v$currentVersion → 최신 버전: ${release.tag}")
            if (release.notes.isNotEmpty()) {
                append("\n\n")
                append(release.notes.take(420))
                if (release.notes.length > 420) append("…")
            }
        }
        val builder = AlertDialog.Builder(activity)
            .setTitle("새 업데이트 있음 (${release.tag})")
            .setMessage(summary)
            .setPositiveButton(if (release.apkUrl != null) "지금 업데이트" else "릴리즈 열기") { _, _ ->
                if (release.apkUrl != null) {
                    downloadAndInstall(activity, release)
                } else {
                    openBrowser(activity, release.htmlUrl)
                }
            }
            .setNeutralButton("이 버전 건너뛰기") { _, _ ->
                AppSettings.prefs(activity).edit().putString(KEY_SKIPPED_TAG, release.tag).apply()
            }
            .setNegativeButton("나중에", null)
        try {
            builder.show()
        } catch (e: Exception) {
            Log.w(TAG, "dialog failed", e)
        }
    }

    private fun downloadAndInstall(activity: Activity, release: Release) {
        val apkUrl = release.apkUrl ?: run {
            openBrowser(activity, release.htmlUrl)
            return
        }
        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val statusText = TextView(activity).apply {
            text = "${release.tag} APK 다운로드 준비 중…"
            setPadding(0, 0, 0, pad / 2)
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 100
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
            addView(statusText)
            addView(progressBar)
        }
        val cancelled = AtomicBoolean(false)
        val dialog = AlertDialog.Builder(activity)
            .setTitle("업데이트 다운로드")
            .setView(container)
            .setCancelable(false)
            .setNegativeButton("취소") { _, _ -> cancelled.set(true) }
            .create()
        try {
            dialog.show()
        } catch (_: Exception) {
            return
        }

        val appCtx = activity.applicationContext
        io.execute {
            val dir = File(appCtx.cacheDir, "updates").apply { mkdirs() }
            val temp = File(dir, "PocketRisu-${release.version}.apk.part")
            val dest = File(dir, "PocketRisu-${release.version}.apk")
            try {
                temp.delete()
                dest.delete()
                val conn = openRedirectedConnection(apkUrl, accept = "application/octet-stream")
                try {
                    val code = conn.responseCode
                    if (code !in 200..299) throw IllegalStateException("HTTP $code")
                    val total = conn.contentLengthLong
                    if (total > MAX_APK_BYTES) throw IllegalStateException("APK too large")
                    var downloaded = 0L
                    var lastUi = 0L
                    conn.inputStream.use { input ->
                        FileOutputStream(temp).use { out ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                if (cancelled.get()) throw InterruptedException("cancelled")
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                downloaded += n
                                if (downloaded > MAX_APK_BYTES) throw IllegalStateException("APK too large")
                                val now = System.currentTimeMillis()
                                if (now - lastUi >= 120) {
                                    lastUi = now
                                    val d = downloaded
                                    main.post {
                                        if (total > 0) {
                                            progressBar.isIndeterminate = false
                                            val pct = ((d * 100) / total).toInt().coerceIn(0, 100)
                                            progressBar.progress = pct
                                            statusText.text = String.format(
                                                Locale.ROOT,
                                                "다운로드 중… %d%% (%.1f / %.1f MB)",
                                                pct,
                                                d / 1_048_576.0,
                                                total / 1_048_576.0,
                                            )
                                        } else {
                                            statusText.text = String.format(Locale.ROOT, "다운로드 중… %.1f MB", d / 1_048_576.0)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (downloaded <= 0) throw IllegalStateException("empty download")
                } finally {
                    conn.disconnect()
                }
                if (!temp.renameTo(dest)) {
                    temp.copyTo(dest, overwrite = true)
                    temp.delete()
                }
                main.post {
                    try { dialog.dismiss() } catch (_: Exception) {}
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    requestInstall(activity, dest)
                }
            } catch (_: InterruptedException) {
                temp.delete()
                main.post {
                    try { dialog.dismiss() } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                Log.w(TAG, "APK download failed", e)
                temp.delete()
                main.post {
                    try { dialog.dismiss() } catch (_: Exception) {}
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    AlertDialog.Builder(activity)
                        .setTitle("다운로드 실패")
                        .setMessage("앱 내에서 APK를 받지 못했습니다. 브라우저에서 GitHub 릴리즈 페이지를 열까요?")
                        .setPositiveButton("브라우저로 열기") { _, _ -> openBrowser(activity, release.htmlUrl) }
                        .setNegativeButton("닫기", null)
                        .show()
                }
            }
        }
    }

    private fun requestInstall(activity: Activity, apk: File) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            pendingInstallApk = apk
            AlertDialog.Builder(activity)
                .setTitle("앱 설치 권한 필요")
                .setMessage("앱 안에서 바로 업데이트를 설치하려면 '이 출처 허용'을 켜야 합니다. 설정을 열고 돌아오면 자동으로 설치가 이어집니다.")
                .setPositiveButton("권한 설정 열기") { _, _ ->
                    try {
                        activity.startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                        )
                    } catch (_: Exception) {
                        Toast.makeText(activity, "설정에서 알 수 없는 앱 설치 권한을 허용해 주세요.", Toast.LENGTH_LONG).show()
                    }
                }
                .setNegativeButton("취소") { _, _ -> pendingInstallApk = null }
                .show()
            return
        }
        launchInstaller(activity, apk)
    }

    private fun launchInstaller(activity: Activity, apk: File) {
        try {
            val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apk)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "launchInstaller failed", e)
            Toast.makeText(activity, "설치 화면을 열지 못했습니다.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openBrowser(activity: Activity, url: String) {
        val target = url.ifBlank { RELEASES_PAGE }
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
        } catch (_: Exception) {}
    }

    private fun fetchLatestRelease(): Release? {
        val conn = openRedirectedConnection(LATEST_API, accept = "application/vnd.github+json")
        return try {
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(body)
            if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
            val tag = json.optString("tag_name").trim()
            if (tag.isEmpty()) return null
            val htmlUrl = json.optString("html_url").trim().ifEmpty { RELEASES_PAGE }
            val notes = json.optString("body").trim()
            var apkUrl: String? = null
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name").lowercase(Locale.ROOT)
                    val dl = asset.optString("browser_download_url").trim()
                    if (name.endsWith(".apk") && isAllowedGitHubUrl(dl)) {
                        apkUrl = dl
                        break
                    }
                }
            }
            Release(
                tag = tag,
                version = normalizeVersion(tag),
                htmlUrl = if (isAllowedGitHubUrl(htmlUrl)) htmlUrl else RELEASES_PAGE,
                apkUrl = apkUrl,
                notes = notes,
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun openRedirectedConnection(url: String, accept: String): HttpURLConnection {
        var current = url
        repeat(5) {
            if (!isAllowedGitHubUrl(current)) throw SecurityException("Disallowed update host: $current")
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 8000
                readTimeout = 20000
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "PocketRisu-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code in 301..308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Empty redirect")
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    private fun isAllowedGitHubUrl(raw: String): Boolean {
        val uri = try { Uri.parse(raw) } catch (_: Exception) { return false }
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host == "github.com" ||
            host.endsWith(".github.com") ||
            host == "githubusercontent.com" ||
            host.endsWith(".githubusercontent.com")
    }

    private fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+')

    internal fun isNewer(remote: String, current: String): Boolean {
        val r = normalizeVersion(remote).split('.').map { it.toIntOrNull() ?: 0 }
        val c = normalizeVersion(current).split('.').map { it.toIntOrNull() ?: 0 }
        val len = maxOf(r.size, c.size)
        for (i in 0 until len) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }
}
