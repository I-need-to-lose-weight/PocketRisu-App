package com.pocketrisu.app

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Files the page hands out, saved to the Downloads folder:
 * - http(s) downloads (server backups) go to the system DownloadManager with
 *   the page's cookies, so a large file streams straight to disk;
 * - blob:/data: files are read by the page script and arrive in base64 pieces.
 */
class Downloads(private val context: Context) {
    private class Pending(
        val name: String,
        val mime: String,
        val file: File,
        val out: FileOutputStream,
        var bytesWritten: Long = 0L,
    )

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    /** Touched on [io] only. */
    private val pending = HashMap<String, Pending>()

    init {
        io.execute {
            File(context.cacheDir, "downloads").listFiles()?.forEach { it.delete() }
        }
    }

    fun shutdown() {
        io.execute {
            for (p in pending.values) {
                try { p.out.close() } catch (_: Exception) {}
                p.file.delete()
            }
            pending.clear()
        }
        io.shutdown()
    }

    /** download-* messages from the page script. Returns false for other messages. */
    fun handle(msg: JSONObject): Boolean {
        val type = msg.optString("type")
        if (!type.startsWith("download-")) return false
        if (io.isShutdown) return true
        val id = msg.optString("id").replace(Regex("[^A-Za-z0-9_-]"), "")
        if (id.isEmpty()) return true
        when (type) {
            "download-begin" -> {
                val name = safeName(msg.optString("name"), msg.optString("mime"))
                val mime = msg.optString("mime").ifEmpty { mimeFor(name) }
                io.execute {
                    try {
                        val dir = File(context.cacheDir, "downloads").apply { mkdirs() }
                        val file = File(dir, id)
                        pending.remove(id)?.let {
                            try { it.out.close() } catch (_: Exception) {}
                            it.file.delete()
                        }
                        pending[id] = Pending(name, mime, file, FileOutputStream(file))
                    } catch (e: Exception) {
                        Log.w(TAG, "begin failed", e)
                        toast("저장하지 못했어요: $name")
                    }
                }
            }
            "download-chunk" -> {
                val data = msg.optString("data")
                io.execute {
                    val p = pending[id] ?: return@execute
                    try {
                        val decoded = Base64.decode(data, Base64.DEFAULT)
                        p.bytesWritten += decoded.size
                        if (p.bytesWritten > MAX_DOWNLOAD_BYTES) {
                            throw IllegalStateException("File too large")
                        }
                        p.out.write(decoded)
                    } catch (e: Exception) {
                        fail(id, p.name, e)
                    }
                }
            }
            "download-end" -> io.execute {
                val p = pending.remove(id) ?: return@execute
                try {
                    p.out.close()
                    saveToDownloads(p.file, p.name, p.mime)
                    toast("다운로드 폴더에 저장했어요: ${p.name}")
                } catch (e: Exception) {
                    Log.w(TAG, "save failed", e)
                    toast("저장하지 못했어요: ${p.name}")
                } finally {
                    p.file.delete()
                }
            }
            "download-error" -> {
                Log.w(TAG, "page could not read ${msg.optString("name")}: ${msg.optString("message")}")
                io.execute {
                    pending.remove(id)?.let {
                        try { it.out.close() } catch (_: Exception) {}
                        it.file.delete()
                    }
                }
                toast("다운로드 실패: ${msg.optString("message")}")
            }
        }
        return true
    }

    /** A download the WebView itself was asked for (DownloadListener). */
    fun fromWebView(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        val rawName = parseDispositionFilename(contentDisposition)
            ?: URLUtil.guessFileName(url, contentDisposition, mimeType)
        val name = safeName(rawName, mimeType.orEmpty())
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setMimeType(mimeType)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
        CookieManager.getInstance().getCookie(url)?.let { request.addRequestHeader("Cookie", it) }
        userAgent?.let { request.addRequestHeader("User-Agent", it) }
        try {
            context.getSystemService(DownloadManager::class.java).enqueue(request)
            toast("다운로드를 시작했어요: $name")
        } catch (e: Exception) {
            Log.w(TAG, "DownloadManager refused", e)
            toast("다운로드 실패: ${e.message}")
        }
    }

    private fun fail(id: String, name: String, e: Exception) {
        Log.w(TAG, "write failed", e)
        pending.remove(id)?.let {
            try { it.out.close() } catch (_: Exception) {}
            it.file.delete()
        }
        toast("저장하지 못했어요: $name")
    }

    private fun saveToDownloads(file: File, name: String, mime: String) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri).use { out ->
                requireNotNull(out)
                file.inputStream().use { it.copyTo(out) }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun toast(text: String) {
        main.post { Toast.makeText(context, text, Toast.LENGTH_SHORT).show() }
    }

    /** Decodes RFC 5987 `filename*=UTF-8''...` and quoted `filename="..."` from Content-Disposition. */
    private fun parseDispositionFilename(disposition: String?): String? {
        if (disposition.isNullOrBlank()) return null
        val extMatch = Regex("""filename\*\s*=\s*([^';\s]+)'[^']*'([^;\r\n]+)""", RegexOption.IGNORE_CASE)
            .find(disposition)
        if (extMatch != null) {
            val charset = extMatch.groupValues[1].ifBlank { "UTF-8" }
            val encoded = extMatch.groupValues[2].trim().trim('"')
            return try {
                URLDecoder.decode(encoded, charset)
            } catch (_: Exception) {
                try { URLDecoder.decode(encoded, "UTF-8") } catch (_: Exception) { encoded }
            }
        }
        val quotedMatch = Regex("""filename\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE).find(disposition)
        if (quotedMatch != null) return quotedMatch.groupValues[1]
        val plainMatch = Regex("""filename\s*=\s*([^;\r\n]+)""", RegexOption.IGNORE_CASE).find(disposition)
        return plainMatch?.groupValues?.get(1)?.trim()
    }

    private fun safeName(raw: String, mime: String): String {
        var name = raw.substringAfterLast('/').replace(Regex("[\\\\:*?\"<>|\\u0000-\\u001f]"), "_").trim()
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
        if (name.isEmpty() || name == "." || name == ".." || name.equals("downloadfile.bin", ignoreCase = true)) {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date())
            name = if (ext != null) "PocketRisu_$stamp.$ext" else "PocketRisu_$stamp"
        } else if (ext != null && (!name.contains('.') || name.endsWith(".bin", ignoreCase = true))) {
            val base = if (name.endsWith(".bin", ignoreCase = true)) name.dropLast(4) else name
            name = "$base.$ext"
        }
        return name
    }

    private fun mimeFor(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"

    private companion object {
        const val TAG = "Downloads"
        const val MAX_DOWNLOAD_BYTES = 150L * 1024 * 1024
    }
}
