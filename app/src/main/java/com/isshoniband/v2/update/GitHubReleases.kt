package com.isshoniband.v2.update

import com.isshoniband.v2.ReleaseVersion
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val PROJECT_URL = "https://github.com/ChiacagoFengli/IsshoniBand"
internal const val LATEST_URL = "$PROJECT_URL/releases/latest"
internal const val UPDATE_URL = "$LATEST_URL/download/update.json"
private const val MAX_MANIFEST = 32 * 1024
private const val MAX_APK = 128 * 1024 * 1024L
private val json = Json { ignoreUnknownKeys = true }

@Serializable
internal data class ReleaseInfo(
    val versionName: String,
    val versionCode: Int,
    val size: Long,
    val sha256: String,
    val notes: List<String>,
    val minSdk: Int
) {
    // 地址始终由项目和已校验的版本号生成，不能通过更新说明指定外部下载源。
    val apkUrl: String get() = "$PROJECT_URL/releases/download/v$versionName/IsshoniBand-$versionName.apk"

    companion object {
        fun parse(bytes: ByteArray): ReleaseInfo {
            require(bytes.size in 1..MAX_MANIFEST)
            return json.decodeFromString(serializer(), bytes.decodeToString(throwOnInvalidSequence = true)).also {
                require(ReleaseVersion.parse(it.versionName) != null && it.versionCode > 0)
                require(it.minSdk > 0 && it.size in 1..MAX_APK)
                require(it.sha256.matches(Regex("[0-9a-f]{64}")))
                require(it.notes.size in 1..12 && it.notes.all { line -> line.isNotBlank() && line.length <= 300 })
            }
        }
    }
}

/** GitHub 会把最新版本重定向到固定标签，再跳到临时的 HTTPS 资源地址。 */
internal fun allowedReleaseUri(uri: URI): Boolean {
    if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in listOf(-1, 443)) return false
    return when (uri.host) {
        "github.com" -> uri.normalize().rawPath.startsWith("/ChiacagoFengli/IsshoniBand/releases/")
        "release-assets.githubusercontent.com", "objects.githubusercontent.com",
        "github-releases.githubusercontent.com" -> true
        else -> false
    }
}

/** 仅由用户在关于页发起，在 IO 线程运行。 */
internal object GitHubReleases {
    suspend fun latest(): ReleaseInfo = fetch(UPDATE_URL, MAX_MANIFEST.toLong()) { stream ->
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (true) {
            currentCoroutineContext().ensureActive()
            val count = stream.read(buffer)
            if (count < 0) break
            require(bytes.size() + count <= MAX_MANIFEST)
            bytes.write(buffer, 0, count)
        }
        ReleaseInfo.parse(bytes.toByteArray())
    }

    suspend fun download(info: ReleaseInfo, output: OutputStream, progress: (Int) -> Unit) {
        fetch(info.apkUrl, info.size) { stream -> copyVerified(stream, output, info, progress) }
    }

    private suspend inline fun <T> fetch(url: String, limit: Long, read: (InputStream) -> T): T {
        var uri = URI(url)
        repeat(6) {
            currentCoroutineContext().ensureActive()
            require(allowedReleaseUri(uri))
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.useCaches = false
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("User-Agent", "IsshoniBand-Android")
                when (connection.responseCode) {
                    301, 302, 303, 307, 308 -> uri = uri.resolve(requireNotNull(connection.getHeaderField("Location")))
                    200 -> {
                        require(connection.contentLengthLong <= limit)
                        return connection.inputStream.use { read(it) }
                    }
                    else -> throw java.io.IOException("HTTP ${connection.responseCode}")
                }
            } finally {
                connection.disconnect()
            }
        }
        throw java.io.IOException("Too many redirects")
    }
}

/** 只在精确长度和校验值都通过后返回。中断或错误时外层丢弃临时文件。 */
internal suspend fun copyVerified(
    input: InputStream, output: OutputStream, info: ReleaseInfo, progress: (Int) -> Unit
) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    var last = -1
    while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        total += count
        require(total <= info.size)
        output.write(buffer, 0, count)
        digest.update(buffer, 0, count)
        val percent = (total * 100 / info.size).toInt().coerceAtMost(99)
        if (last != percent) {
            progress(percent)
            last = percent
        }
    }
    require(total == info.size)
    val expected = ByteArray(32) { info.sha256.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    require(MessageDigest.isEqual(digest.digest(), expected))
    progress(100)
}
