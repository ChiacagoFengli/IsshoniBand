package com.isshoniband.v2.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class UpdateFileProvider : FileProvider()

internal fun installIntent(context: Context, file: File): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
    return Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri("APK", uri) }
}

internal data class PackageIdentity(
    val name: String, val version: String?, val code: Long, val signers: Set<String>
) {
    fun matches(installed: PackageIdentity, release: ReleaseInfo): Boolean =
        name == installed.name && version == release.versionName &&
            code == release.versionCode.toLong() && code > installed.code &&
            signers.isNotEmpty() && signers == installed.signers
}

@Suppress("DEPRECATION")
private fun PackageInfo.identity(): PackageIdentity {
    val signers = if (Build.VERSION.SDK_INT >= 28) {
        signingInfo?.let {
            if (it.hasMultipleSigners()) it.apkContentsSigners.toList()
            else it.signingCertificateHistory?.lastOrNull()?.let(::listOf)
        }
    } else signatures?.toList()
    val code = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
    return PackageIdentity(packageName, versionName, code, signers.orEmpty().map { it.toCharsString() }.toSet())
}

@Suppress("DEPRECATION")
private fun verifyPackage(context: Context, file: File, release: ReleaseInfo) {
    val pm = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES
    val installed = pm.getPackageInfo(context.packageName, flags)
    val archive = requireNotNull(pm.getPackageArchiveInfo(file.path, flags))
    require(archive.identity().matches(installed.identity(), release))
    require(requireNotNull(archive.applicationInfo).minSdkVersion <= Build.VERSION.SDK_INT)
}

/** 未验证的内容放在分享目录之外。FileProvider 只能读取已验证安装包所在的子目录。 */
internal class UpdatePackage(private val context: Context) {
    private val ready = File(context.cacheDir, "updates/IsshoniBand.apk")

    suspend fun cached(release: ReleaseInfo): File? {
        if (!ready.isFile || ready.length() != release.size) return null
        return try {
            val discard = object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) = Unit
            }
            ready.inputStream().use { copyVerified(it, discard, release) {} }
            verifyPackage(context, ready, release)
            ready
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun download(release: ReleaseInfo, progress: (Int) -> Unit): File {
        val temp = File.createTempFile("update-", ".apk", context.cacheDir)
        try {
            temp.outputStream().buffered().use { GitHubReleases.download(release, it, progress) }
            currentCoroutineContext().ensureActive()
            verifyPackage(context, temp, release)
            currentCoroutineContext().ensureActive()
            requireNotNull(ready.parentFile).mkdirs()
            Files.move(temp.toPath(), ready.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            return ready
        } finally {
            if (temp.exists()) temp.delete()
        }
    }
}
