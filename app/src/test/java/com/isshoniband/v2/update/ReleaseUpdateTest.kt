package com.isshoniband.v2.update

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ReleaseUpdateTest {
    private val data = ByteArray(345_678) { (it % 197).toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
    private val info = ReleaseInfo("3.5.10", 360, data.size.toLong(), hash, listOf("新的排练功能", "修复问题"), 26)
    private fun encoded(value: ReleaseInfo) = Json.encodeToString(ReleaseInfo.serializer(), value)

    @Test fun latestAssetAndApkArePinnedToThisProject() {
        val raw = encoded(info).dropLast(1) + ""","url":"https://example.org/other.apk"}"""
        val item = ReleaseInfo.parse(raw.toByteArray())
        assertEquals(info, item)
        assertEquals("https://github.com/ChiacagoFengli/IsshoniBand/releases/latest/download/update.json", UPDATE_URL)
        assertEquals("https://github.com/ChiacagoFengli/IsshoniBand/releases/download/v3.5.10/IsshoniBand-3.5.10.apk",
            item.apkUrl)
        for (url in listOf(UPDATE_URL, item.apkUrl, "https://release-assets.githubusercontent.com/path?key=value",
            "https://objects.githubusercontent.com/file")) assertTrue(allowedReleaseUri(URI(url)))
        for (url in listOf("http://github.com/ChiacagoFengli/IsshoniBand/releases/latest",
            "https://github.com/other/project/releases/latest", "https://release-assets.githubusercontent.com.example.org/",
            "https://github.com@objects.githubusercontent.com/file", "https://objects.githubusercontent.com:8080/file",
            "https://github.com/ChiacagoFengli/IsshoniBand/releases/../elsewhere", "file:/test", "relative"))
            assertFalse(url, allowedReleaseUri(URI(url)))
    }

    @Test fun invalidMetadataNeverBecomesAnUpdate() {
        for (bad in listOf(info.copy(versionName = "v3.5.2"), info.copy(versionName = "3.5.1/../x"),
            info.copy(versionName = "3.5.2-rc1"), info.copy(versionCode = 0), info.copy(minSdk = -1),
            info.copy(sha256 = "f".repeat(63)), info.copy(sha256 = "z".repeat(64)),
            info.copy(size = 0), info.copy(size = 128L * 1024 * 1024 + 1),
            info.copy(notes = listOf("")), info.copy(notes = List(13) { "x" }))) {
            assertTrue(runCatching { ReleaseInfo.parse(encoded(bad).toByteArray()) }.isFailure)
        }
        for (bad in listOf("{}", "error", "<html/>", " ".repeat(32 * 1024) + encoded(info)))
            assertTrue(runCatching { ReleaseInfo.parse(bad.toByteArray()) }.isFailure)
    }

    @Test fun progressReaches100OnlyForACompleteVerifiedFile() = runBlocking {
        val sink = ByteArrayOutputStream()
        val steps = mutableListOf<Int>()
        copyVerified(data.inputStream(), sink, info) { steps += it }
        assertEquals(100, steps.last())
        assertTrue(steps.zipWithNext().all { it.first < it.second })
        assertArrayEquals(data, sink.toByteArray())
    }

    @Test fun shortLongAndDamagedDownloadsFailBeforeCompletion() = runBlocking {
        for (bytes in listOf(data.copyOf(data.size - 1), data + 1.toByte(), data.copyOf().also { it[2] = 0 })) {
            val sink = ByteArrayOutputStream()
            var progress = 0
            val result = runCatching { copyVerified(bytes.inputStream(), sink, info) { progress = it } }
            assertTrue(result.isFailure)
            assertTrue(sink.size() <= info.size)
            assertTrue(progress < 100)
        }
    }

    @Test fun cancellationDoesNotPublishPartialBytes() = runBlocking {
        val sink = ByteArrayOutputStream()
        val job = launch {
            val stream: InputStream = data.inputStream()
            copyVerified(stream, sink, info) { if (it > 0) this.coroutineContext[kotlinx.coroutines.Job]!!.cancel() }
        }
        yield()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertTrue(sink.size() in 1 until data.size)
    }

    @Test fun onlyTheSameSignedApplicationWithThePromisedNewerVersionCanInstall() {
        val installed = PackageIdentity("com.isshoniband.v2", "3.5.1", 351, setOf("signer"))
        val apk = installed.copy(version = info.versionName, code = info.versionCode.toLong())
        assertTrue(apk.matches(installed, info))
        for (bad in listOf(apk.copy(name = "another.app"), apk.copy(signers = emptySet()),
            apk.copy(signers = setOf("different")), apk.copy(signers = setOf("signer", "other")),
            apk.copy(version = "3.6.0"), apk.copy(code = 361)))
            assertFalse(bad.matches(installed, info))
        assertFalse(apk.matches(apk, info))
        assertFalse(apk.matches(apk.copy(code = 370), info))
    }
}
