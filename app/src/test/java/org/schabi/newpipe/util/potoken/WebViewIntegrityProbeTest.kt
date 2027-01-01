// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.util.potoken

import androidx.webkit.WebViewMediaIntegrityApiStatusConfig.WEBVIEW_MEDIA_INTEGRITY_API_DISABLED
import androidx.webkit.WebViewMediaIntegrityApiStatusConfig.WEBVIEW_MEDIA_INTEGRITY_API_ENABLED
import androidx.webkit.WebViewMediaIntegrityApiStatusConfig.WEBVIEW_MEDIA_INTEGRITY_API_ENABLED_WITHOUT_APP_IDENTITY
import org.junit.Assert.assertEquals
import org.junit.Test
import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics.WebViewIntegrityConfig

class WebViewIntegrityProbeTest {
    @Test
    fun classifiesKnownDefaults() {
        assertEquals(
            WebViewIntegrityConfig.DEFAULT_ENABLED,
            WebViewIntegrityProbe.classify(WEBVIEW_MEDIA_INTEGRITY_API_ENABLED, false)
        )
        assertEquals(
            WebViewIntegrityConfig.DEFAULT_WITHOUT_APP_IDENTITY,
            WebViewIntegrityProbe.classify(WEBVIEW_MEDIA_INTEGRITY_API_ENABLED_WITHOUT_APP_IDENTITY, false)
        )
        assertEquals(
            WebViewIntegrityConfig.DEFAULT_DISABLED,
            WebViewIntegrityProbe.classify(WEBVIEW_MEDIA_INTEGRITY_API_DISABLED, false)
        )
        assertEquals(
            WebViewIntegrityConfig.DEFAULT_OTHER,
            WebViewIntegrityProbe.classify(-1, false)
        )
    }

    @Test
    fun doesNotInferAnOriginDecisionFromAConfiguredDefault() {
        assertEquals(
            WebViewIntegrityConfig.ORIGIN_OVERRIDES_PRESENT,
            WebViewIntegrityProbe.classify(WEBVIEW_MEDIA_INTEGRITY_API_ENABLED, true)
        )
        assertEquals(
            WebViewIntegrityConfig.ORIGIN_OVERRIDES_PRESENT,
            WebViewIntegrityProbe.classify(WEBVIEW_MEDIA_INTEGRITY_API_DISABLED, true)
        )
    }
}
