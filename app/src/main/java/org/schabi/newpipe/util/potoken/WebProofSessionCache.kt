// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.util.potoken

import java.util.concurrent.CancellationException
import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult
import org.schabi.newpipe.player.datasource.sabr.SabrProofAudit

/** Only complete WEB sessions may be shared. Player requests can run in parallel. */
internal class WebProofSessionCache(
    private val visitor: () -> String,
    private val create: () -> PoTokenGenerator,
    private val dispose: (PoTokenGenerator) -> Unit
) {
    // Avoid a generated toString containing credentials.
    private class Session(
        val generator: PoTokenGenerator,
        val visitorData: String,
        val streamingProof: String,
        val generatedAt: Long
    ) {
        val expiry = generator.localExpiryEpochMs()
        val integrityConfig = generator.webViewIntegrityConfig()
        var users = 0
    }

    private val lock = Any()
    private var current: Session? = null

    private fun initialize(): Session {
        val visitorData = visitor()
        val generator = create()
        try {
            // Complete the streaming proof before the first player request.
            val proof = generator.generatePoToken(visitorData).blockingGet()
            return Session(generator, visitorData, proof, System.nanoTime())
        } catch (error: Throwable) {
            dispose(generator)
            throw error
        }
    }

    private fun acquire(): Pair<Session, Boolean> = synchronized(lock) {
        val cached = current
        val reuse = cached != null && !cached.generator.isExpired()
        val session = if (cached != null && reuse) {
            cached
        } else {
            current = null
            if (cached != null && cached.users == 0) {
                dispose(cached.generator)
            }
            initialize().also { current = it }
        }
        session.users++
        session to reuse
    }

    private fun release(session: Session, failed: Boolean) {
        synchronized(lock) {
            session.users--
            if (failed && current === session) {
                current = null
            }
            if (session !== current && session.users == 0) {
                dispose(session.generator)
            }
        }
    }

    private fun cancelled(error: Exception): Boolean {
        return error is CancellationException || error.cause is CancellationException ||
            error is InterruptedException || error.cause is InterruptedException ||
            Thread.currentThread().isInterrupted
    }

    fun get(videoId: String): PoTokenResult = get(videoId, recovering = false)

    private fun get(videoId: String, recovering: Boolean): PoTokenResult {
        val (session, reused) = acquire()
        var failed = false
        val playerProof = try {
            session.generator.generatePoToken(videoId).blockingGet()
        } catch (error: Throwable) {
            failed = true
            // Preserve the single local recovery for a lost cached WebView.
            if (!reused || recovering || error !is Exception || cancelled(error)) {
                throw error
            }
            null
        } finally {
            release(session, failed)
        }
        if (playerProof == null) {
            return get(videoId, recovering = true)
        }

        val origin = when {
            reused -> PoTokenDiagnostics.Origin.REUSED
            recovering -> PoTokenDiagnostics.Origin.RECOVERED
            else -> PoTokenDiagnostics.Origin.FRESH
        }
        val diagnostics = PoTokenDiagnostics(
            origin,
            session.generatedAt,
            session.expiry,
            session.integrityConfig
        )
        SabrProofAudit.issued(diagnostics, session.streamingProof)
        return PoTokenResult(session.visitorData, playerProof, session.streamingProof, diagnostics)
    }
}
