package com.pocketrisu.app

import android.content.Context
import android.net.Uri

/** Values set in 설정 (SettingsActivity). */
data class AppSettings(val serverUrl: Uri?, val strongKeepAlive: Boolean) {
    companion object {
        const val DEFAULT_SERVER = ""
        private const val PREFS = "settings"
        const val KEY_SERVER = "server_url"
        const val KEY_STRONG = "strong_keepalive"

        fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        fun rawServer(context: Context): String =
            prefs(context).getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER

        fun load(context: Context): AppSettings {
            val p = prefs(context)
            return AppSettings(parseServer(rawServer(context)), p.getBoolean(KEY_STRONG, true))
        }

        /** "risu.example.com" → https://risu.example.com; null when empty or invalid. */
        fun parseServer(input: String): Uri? {
            var raw = input.trim()
            if (raw.isEmpty()) return null
            if (!raw.contains("://")) raw = "https://$raw"
            val uri = Uri.parse(raw)
            val scheme = uri.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            return if (uri.host.isNullOrEmpty()) null else uri
        }

        /** scheme://host[:port], normalized as WebView origin rules want it. */
        fun originOf(uri: Uri): String {
            val scheme = uri.scheme?.lowercase().orEmpty()
            val host = uri.host?.lowercase().orEmpty()
            val isDefaultPort = (scheme == "https" && uri.port == 443) || (scheme == "http" && uri.port == 80)
            val port = if (uri.port != -1 && !isDefaultPort) ":${uri.port}" else ""
            return "$scheme://$host$port"
        }
    }
}
