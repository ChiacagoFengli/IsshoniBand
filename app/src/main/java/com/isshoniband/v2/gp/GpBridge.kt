package com.isshoniband.v2.gp

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.json.JSONObject

private const val ORIGIN = "https://appassets.androidplatform.net"
private const val ROOT = "$ORIGIN/gp/"
private const val START = ROOT + "index.html"
private val packaged = mapOf(
    "index.html" to "text/html",
    "reader.js" to "application/javascript",
    "alphaTab.min.js" to "application/javascript",
    "parse.js" to "application/javascript",
    "Bravura.woff2" to "font/woff2"
)

internal interface GpListener {
    fun loaded(chart: GpChart)
    fun error(reason: String)
    fun picked(bar: Int, beat: Int)
    fun zoom(value: Int)
    fun browse()
    fun toggle()
    fun missingBar()
}

/**
 * Only bundled code and the one selected file can be read. A fresh message channel is
 * transferred to the exact app origin. No JS interface, file:// access or external intents.
 */
internal class GpBridge(private val source: File, private val listener: GpListener) {
    private var port: WebMessagePort? = null
    private var disposed = false
    private var view: WebView? = null
    private var options = GpViewOptions()
    private var ready = false
    private var lastFrame = ""
    private val json = Json { ignoreUnknownKeys = true }

    @SuppressLint("SetJavaScriptEnabled")
    fun create(context: Context, initial: GpViewOptions): WebView {
        options = initial
        val assets = context.applicationContext.assets
        return WebView(context).also { web ->
            view = web
            web.settings.apply {
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkLoads = true
                cacheMode = WebSettings.LOAD_NO_CACHE
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                setSupportZoom(false)
                textZoom = 100
                javaScriptEnabled = true
            }
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    val url = request.url.toString()
                    fun denied() = WebResourceResponse("text/plain", "UTF-8", 404, "Not Found",
                        emptyMap(), ByteArrayInputStream(ByteArray(0)))
                    if (!url.startsWith(ROOT) || request.method != "GET") return denied()
                    val key = url.removePrefix(ROOT)
                    return try {
                        val mime = if (key == "source") "application/octet-stream" else packaged[key] ?: return denied()
                        val input = if (key == "source") source.inputStream() else assets.open("gp/$key")
                        WebResourceResponse(mime, null, 200, "OK",
                            mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"), input)
                    } catch (_: Exception) { denied() }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (disposed || url != START || port != null) return
                    runCatching {
                        val ports = view.createWebMessageChannel()
                        port = ports[0]
                        ports[0].setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                            override fun onMessage(port: WebMessagePort, message: WebMessage) {
                                if (disposed || this@GpBridge.port == null) return
                                runCatching { receive(message.data.orEmpty()) }.onFailure {
                                    listener.error("无法解析乐谱数据，请换一份谱。")
                                }
                            }
                        })
                        view.postWebMessage(WebMessage("gp-start", arrayOf(ports[1])), Uri.parse(ORIGIN))
                    }.onFailure { listener.error("读谱需要更新 Android 系统 WebView") }
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    if (!disposed) listener.error("读谱组件已退出，请重新打开或换一份较小的谱。")
                    return true
                }
            }
            web.loadUrl(START)
        }
    }

    private fun receive(message: String) {
        require(message.length <= 800000)
        val event = JSONObject(message)
        when (event.getString("type")) {
            "hello" -> configure("load")
            "score" -> listener.loaded(json.decodeFromString(message))
            "ready" -> { ready = true; lastFrame = "" }
            "error" -> listener.error(event.optString("message", "读取乐谱失败").take(140))
            "tap" -> listener.picked(event.getInt("bar"), event.getInt("beat"))
            "zoom" -> listener.zoom(event.getInt("value").coerceIn(55, 180))
            "browse" -> listener.browse()
            "blank" -> listener.toggle()
            "noBounds" -> listener.missingBar()
        }
    }

    private fun post(data: String) {
        if (!disposed) runCatching { port?.postMessage(WebMessage(data)) }
            .onFailure { listener.error("乐谱窗口已关闭，请重新打开。") }
    }

    private fun configure(type: String) {
        post("""{"type":"$type","track":${options.track},"zoom":${options.zoom},"profile":${options.profile}}""")
    }

    fun render(newOptions: GpViewOptions) {
        if (options == newOptions) return
        options = newOptions
        lastFrame = ""
        configure("render")
    }

    fun frame(place: GpPlace?, follow: Boolean, resume: Boolean) {
        if (!ready) return
        val bar = place?.bar ?: -1
        val beat = ((place?.beat ?: 0.0) * 1000).toInt() / 1000.0
        val msg = """{"type":"frame","bar":$bar,"beat":$beat,"follow":$follow,"resume":$resume}"""
        if (msg != lastFrame) {
            lastFrame = msg
            post(msg)
        }
    }

    fun scrollBy(x: Float, y: Float) {
        if (!disposed && ready) view?.scrollBy(x.toInt(), y.toInt())
    }

    fun reveal(bar: Int) = post("""{"type":"reveal","bar":$bar}""")

    fun dispose() {
        disposed = true
        runCatching { port?.close() }
        port = null
        view?.let { web ->
            (web.parent as? android.view.ViewGroup)?.removeView(web)
            web.destroy()
        }
        view = null
    }
}
