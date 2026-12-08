package com.pocketrisu.app

import android.os.Build
import android.webkit.WebSettings
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/**
 * Presents the WebView as mobile Chrome, as the iOS app presents its web view
 * as Safari: Google refuses to sign in inside a web view ("this browser or app
 * may not be secure"), and the server sits behind Google login.
 *
 * A WebView tells on itself in three places, so all three are changed:
 * - the User-Agent string ("; wv", "Version/4.0", "Build/…") → Chrome's own
 *   reduced form;
 * - the User-Agent client hints (Sec-CH-UA, navigator.userAgentData), whose
 *   brand is "Android WebView" → "Google Chrome";
 * - the X-Requested-With header carrying the app's package name → not sent,
 *   where the WebView still lets an app turn it off (WebView 145 no longer does).
 *
 * The version is the WebView's own: it is the same Chromium as Chrome.
 */
object ChromeIdentity {
    fun apply(settings: WebSettings) {
        val default = settings.userAgentString
        val full = Regex("Chrome/([\\d.]+)").find(default)?.groupValues?.get(1) ?: "140.0.0.0"
        val major = full.substringBefore('.')

        // Chrome's reduced User-Agent: no device model, no build, minor version zeroed.
        settings.userAgentString =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/$major.0.0.0 Mobile Safari/537.36"

        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            fun brand(name: String, version: String) = UserAgentMetadata.BrandVersion.Builder()
                .setBrand(name).setMajorVersion(version.substringBefore('.')).setFullVersion(version).build()
            WebSettingsCompat.setUserAgentMetadata(
                settings,
                UserAgentMetadata.Builder()
                    .setBrandVersionList(
                        listOf(brand("Google Chrome", full), brand("Chromium", full), brand("Not_A Brand", "24.0.0.0"))
                    )
                    .setFullVersion(full)
                    .setPlatform("Android")
                    .setPlatformVersion(Build.VERSION.RELEASE)
                    .setModel(Build.MODEL)
                    .setMobile(true)
                    .build(),
            )
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
        }
    }
}
