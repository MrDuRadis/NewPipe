// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.util.potoken

import android.webkit.WebSettings
import androidx.annotation.MainThread
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewMediaIntegrityApiStatusConfig.WEBVIEW_MEDIA_INTEGRITY_API_DISABLED
import androidx.webkit.WebViewMediaIntegrityApiStatusConfig.WEBVIEW_MEDIA_INTEGRITY_API_ENABLED
import androidx.webkit.WebViewMediaIntegrityApiStatusConfig.WEBVIEW_MEDIA_INTEGRITY_API_ENABLED_WITHOUT_APP_IDENTITY
import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics.WebViewIntegrityConfig

/**
 * Reads the public WebView API configuration. This does not request an integrity token,
 * change permissions, contact a server or establish native playback authorization.
 */
internal object WebViewIntegrityProbe {
    @MainThread
    fun read(settings: WebSettings): WebViewIntegrityConfig {
        return runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEBVIEW_MEDIA_INTEGRITY_API_STATUS)) {
                WebViewIntegrityConfig.UNSUPPORTED
            } else {
                val config = WebSettingsCompat.getWebViewMediaIntegrityApiStatus(settings)
                classify(config.defaultStatus, config.overrideRules.isNotEmpty())
            }
        }.getOrDefault(WebViewIntegrityConfig.QUERY_FAILED)
    }

    // Do not infer the effective origin state when override rules exist, or log those rules.
    fun classify(defaultStatus: Int, hasOverrides: Boolean): WebViewIntegrityConfig {
        if (hasOverrides) {
            return WebViewIntegrityConfig.ORIGIN_OVERRIDES_PRESENT
        }
        return when (defaultStatus) {
            WEBVIEW_MEDIA_INTEGRITY_API_ENABLED -> WebViewIntegrityConfig.DEFAULT_ENABLED
            WEBVIEW_MEDIA_INTEGRITY_API_ENABLED_WITHOUT_APP_IDENTITY -> WebViewIntegrityConfig.DEFAULT_WITHOUT_APP_IDENTITY
            WEBVIEW_MEDIA_INTEGRITY_API_DISABLED -> WebViewIntegrityConfig.DEFAULT_DISABLED
            else -> WebViewIntegrityConfig.DEFAULT_OTHER
        }
    }
}
