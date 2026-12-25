package com.isshoniband.v2.update

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.isshoniband.v2.BuildConfig
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal sealed interface UpdateState {
    data object Closed : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    data class Available(val info: ReleaseInfo) : UpdateState
    data class Downloading(val info: ReleaseInfo, val percent: Int) : UpdateState
    data class Ready(val info: ReleaseInfo, val file: File) : UpdateState
    data class Failed(val message: String, val retryDownload: ReleaseInfo? = null) : UpdateState
}

internal class UpdateViewModel(application: Application) : AndroidViewModel(application) {
    private val storage = UpdatePackage(application)
    val updates = UpdateSession(viewModelScope, BuildConfig.VERSION_CODE, Build.VERSION.SDK_INT,
        GitHubReleases::latest, storage::cached, storage::download)
}

/** 操作从主线程串行发起。取消后旧任务的进度和结果不能覆盖新一轮检查。 */
internal class UpdateSession(
    private val scope: CoroutineScope,
    private val installed: Int,
    private val sdk: Int,
    private val latest: suspend () -> ReleaseInfo,
    private val cached: suspend (ReleaseInfo) -> File?,
    private val fetch: suspend (ReleaseInfo, (Int) -> Unit) -> File
) {
    private val status = MutableStateFlow<UpdateState>(UpdateState.Closed)
    val state = status.asStateFlow()
    private var task: Job? = null

    fun close() {
        task?.cancel()
        task = null
        status.value = UpdateState.Closed
    }

    fun check() {
        if (status.value !is UpdateState.Closed && status.value !is UpdateState.Failed) return
        status.value = UpdateState.Checking
        task = scope.launch {
            val result = try {
                val release = withContext(Dispatchers.IO) { latest() }
                when {
                    release.versionCode <= installed -> UpdateState.Current
                    release.minSdk > sdk -> UpdateState.Failed("此版本需要更高版本的安卓系统。")
                    else -> {
                        val file = withContext(Dispatchers.IO) { cached(release) }
                        if (file == null) UpdateState.Available(release) else UpdateState.Ready(release, file)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                UpdateState.Failed("暂时无法检查更新，请重试或打开发布页。")
            }
            ensureActive()
            status.value = result
        }
    }

    fun download() {
        val release = when (val now = status.value) {
            is UpdateState.Available -> now.info
            is UpdateState.Failed -> now.retryDownload ?: return
            else -> return
        }
        status.value = UpdateState.Downloading(release, 0)
        task = scope.launch {
            val progressScope = this
            val result = try {
                val file = withContext(Dispatchers.IO) {
                    fetch(release) { percent ->
                        progressScope.launch {
                            if (status.value is UpdateState.Downloading)
                                status.value = UpdateState.Downloading(release, percent)
                        }
                    }
                }
                UpdateState.Ready(release, file)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IllegalArgumentException) {
                UpdateState.Failed("安装包校验未通过，请重新检查更新。")
            } catch (_: Exception) {
                UpdateState.Failed("下载未完成，请检查网络和可用空间。", release)
            }
            ensureActive()
            status.value = result
        }
    }

    fun installUnavailable() {
        if (status.value is UpdateState.Ready)
            status.value = UpdateState.Failed("无法打开安装程序，请重新检查更新或到发布页下载。")
    }
}
