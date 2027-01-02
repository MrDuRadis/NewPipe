// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.util.potoken

import io.reactivex.rxjava3.core.Single
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.services.youtube.PoTokenDiagnostics.Origin
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult

class WebProofSessionCacheTest {
    private class FakeGenerator(val id: Int) : PoTokenGenerator {
        val closes = AtomicInteger()
        val calls = AtomicInteger()
        var expired = false
        var onRequest: (String) -> Unit = {}

        override fun generatePoToken(identifier: String): Single<String> = Single.fromCallable {
            calls.incrementAndGet()
            onRequest(identifier)
            check(closes.get() == 0)
            "fake-$id-$identifier"
        }

        override fun isExpired() = expired

        override fun localExpiryEpochMs() = id.toLong()

        override fun close() {
            closes.incrementAndGet()
        }
    }

    private val next = AtomicInteger()

    private fun cache(vararg generators: FakeGenerator) = WebProofSessionCache(
        visitor = { "visitor-${next.incrementAndGet()}" },
        create = { generators[next.get() - 1] },
        dispose = { it.close() }
    )

    private fun verifySession(result: PoTokenResult, id: Int, video: String, origin: Origin) {
        assertEquals("visitor-$id", result.visitorData)
        assertEquals("fake-$id-visitor-$id", result.streamingDataPoToken)
        assertEquals("fake-$id-$video", result.playerRequestPoToken)
        val snapshot = checkNotNull(result.streamingDiagnostics).snapshot(0L, 0L)
        assertEquals(origin, snapshot.origin())
        assertEquals(id.toLong(), checkNotNull(snapshot.localRemainingMs()))
    }

    @Test
    fun failedInitializationNeverPublishesPartialSession() {
        val old = FakeGenerator(1)
        val broken = FakeGenerator(2)
        val fresh = FakeGenerator(3)
        val sessions = cache(old, broken, fresh)
        verifySession(sessions.get("first"), 1, "first", Origin.FRESH)
        old.expired = true
        broken.onRequest = { error("synthetic initialization failure") }
        assertThrows(IllegalStateException::class.java) { sessions.get("second") }
        assertEquals(1, old.closes.get())
        assertEquals(1, broken.closes.get())
        assertEquals(1, broken.calls.get())
        verifySession(sessions.get("third"), 3, "third", Origin.FRESH)
        verifySession(sessions.get("fourth"), 3, "fourth", Origin.REUSED)
        assertEquals(3, fresh.calls.get())
    }

    @Test
    fun expiredGeneratorStaysAliveUntilItsLastReaderFinishes() {
        replaceDuringRead(failLate = false)
    }

    @Test
    fun lateFailureDoesNotInvalidateTheReplacement() {
        replaceDuringRead(failLate = true)
    }

    private fun replaceDuringRead(failLate: Boolean) {
        val old = FakeGenerator(1)
        val fresh = FakeGenerator(2)
        val sessions = cache(old, fresh)
        sessions.get("initial")
        val started = CountDownLatch(1)
        val resume = CountDownLatch(1)
        old.onRequest = {
            if (it == "slow") {
                started.countDown()
                check(resume.await(10, TimeUnit.SECONDS))
                check(!failLate) { "late failure from a retired session" }
            }
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val slow = executor.submit<PoTokenResult> { sessions.get("slow") }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            old.expired = true
            verifySession(sessions.get("next"), 2, "next", Origin.FRESH)
            assertEquals(0, old.closes.get())
            resume.countDown()
            val result = slow.get(5, TimeUnit.SECONDS)
            verifySession(result, if (failLate) 2 else 1, "slow", Origin.REUSED)
            assertEquals(2, next.get())
            assertEquals(1, old.closes.get())
            verifySession(sessions.get("another"), 2, "another", Origin.REUSED)
            assertEquals(0, fresh.closes.get())
        } finally {
            resume.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun cachedFailureRecoversOnceAndClosesBothFailedGenerators() {
        val old = FakeGenerator(1)
        val replacement = FakeGenerator(2)
        val sessions = cache(old, replacement)
        sessions.get("initial")
        old.onRequest = { error("lost cached generator") }
        replacement.onRequest = {
            if (it == "next") {
                error("failed replacement")
            }
        }
        assertThrows(IllegalStateException::class.java) { sessions.get("next") }
        assertEquals(2, next.get())
        assertEquals(1, old.closes.get())
        assertEquals(1, replacement.closes.get())
    }

    @Test
    fun recoveryKeepsTheReplacementMetadata() {
        val old = FakeGenerator(1)
        val sessions = cache(old, FakeGenerator(2))
        sessions.get("initial")
        old.onRequest = { error("lost cached generator") }
        verifySession(sessions.get("next"), 2, "next", Origin.RECOVERED)
        verifySession(sessions.get("third"), 2, "third", Origin.REUSED)
    }

    @Test
    fun cancellationDoesNotStartRecovery() {
        val generator = FakeGenerator(1)
        val sessions = cache(generator)
        sessions.get("initial")
        generator.onRequest = { throw CancellationException() }
        assertThrows(CancellationException::class.java) { sessions.get("cancelled") }
        assertEquals(1, next.get())
        assertEquals(1, generator.closes.get())
    }
}
