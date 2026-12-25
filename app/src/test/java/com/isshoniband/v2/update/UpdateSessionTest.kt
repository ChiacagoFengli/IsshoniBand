package com.isshoniband.v2.update

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class UpdateSessionTest {
    private val release = ReleaseInfo("3.5.2", 352, 123L, "0".repeat(64), listOf("更新说明"), 26)
    private val apk = File("test.apk")

    private fun CoroutineScope.session(
        latest: suspend () -> ReleaseInfo = { release },
        cached: suspend (ReleaseInfo) -> File? = { null },
        fetch: suspend (ReleaseInfo, (Int) -> Unit) -> File = { _, _ -> error("unexpected download") }
    ) = UpdateSession(this, 351, 35, latest, cached, fetch)

    private suspend inline fun <reified T : UpdateState> UpdateSession.await(): T =
        withTimeout(4_000) { state.first { it is T } as T }

    @Test fun noNetworkUntilRequestedAndNeverPromptsForADowngrade() = runBlocking {
        for (code in listOf(350, 351)) {
            var calls = 0
            val updates = session(latest = { calls++; release.copy(versionCode = code) }, cached = { error("no") })
            assertEquals(0, calls)
            assertEquals(UpdateState.Closed, updates.state.value)
            updates.check()
            updates.check()
            updates.await<UpdateState.Current>()
            assertEquals(1, calls)
            updates.close()
            assertEquals(UpdateState.Closed, updates.state.value)
        }
    }

    @Test fun incompatibleSystemOrCheckFailureNeverStartsDownload() = runBlocking {
        var tries = 0
        val updates = session(latest = {
            if (++tries == 1) throw IOException()
            release.copy(minSdk = 36)
        })
        updates.check()
        assertNull(updates.await<UpdateState.Failed>().retryDownload)
        updates.check()
        assertTrue(updates.await<UpdateState.Failed>().message.contains("安卓"))
        assertEquals(2, tries)
    }

    @Test fun readyPackageIsReusedAndInstallerFailureOffersRecovery() = runBlocking {
        val updates = session(cached = { apk })
        updates.check()
        assertEquals(apk, updates.await<UpdateState.Ready>().file)
        updates.installUnavailable()
        assertNull(updates.await<UpdateState.Failed>().retryDownload)
    }

    @Test fun explicitDownloadReportsProgressAndRetryDoesNotDownloadTwice() = runBlocking {
        var calls = 0
        val gate = CompletableDeferred<Unit>()
        val updates = session(fetch = { item, report ->
            assertEquals(release, item)
            if (++calls == 1) throw IOException()
            report(43)
            gate.await()
            apk
        })
        updates.check()
        updates.await<UpdateState.Available>()
        assertEquals(0, calls)
        updates.download()
        assertEquals(release, updates.await<UpdateState.Failed>().retryDownload)
        updates.download()
        updates.download()
        withTimeout(4_000) { updates.state.first { it is UpdateState.Downloading && it.percent == 43 } }
        gate.complete(Unit)
        assertEquals(apk, updates.await<UpdateState.Ready>().file)
        assertEquals(2, calls)
    }

    @Test fun integrityFailureRequiresFreshMetadata() = runBlocking {
        val updates = session(fetch = { _, _ -> throw IllegalArgumentException() })
        updates.check()
        updates.await<UpdateState.Available>()
        updates.download()
        assertNull(updates.await<UpdateState.Failed>().retryDownload)
        updates.download()
        assertTrue(updates.state.value is UpdateState.Failed)
    }

    @Test fun cancelledDownloadCannotOverrideNewCheckEvenIfOldIoThrowsLate() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CountDownLatch(1)
        val updates = session(fetch = { _, progress ->
            started.complete(Unit)
            finish.await(4, TimeUnit.SECONDS)
            progress(88)
            throw IOException()
        })
        updates.check()
        updates.await<UpdateState.Available>()
        updates.download()
        withTimeout(4_000) { started.await() }
        val oldTasks = coroutineContext[kotlinx.coroutines.Job]!!.children.toList()
        updates.close()
        updates.check()
        updates.await<UpdateState.Available>()
        finish.countDown()
        withTimeout(4_000) { oldTasks.forEach { it.join() } }
        assertEquals(UpdateState.Available(release), updates.state.value)
    }
}
