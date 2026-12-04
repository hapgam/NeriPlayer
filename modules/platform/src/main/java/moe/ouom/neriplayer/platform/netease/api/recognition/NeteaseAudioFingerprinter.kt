package moe.ouom.neriplayer.platform.netease.api.recognition
/*
 * NeriPlayer - A unified Android player for streaming music and videos from multiple online platforms.
 * Copyright (C) 2025-2025 NeriPlayer developers
 * https://github.com/cwuom/NeriPlayer
 *
 * This software is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation; either version 3 of the License, or
 * (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this software.  If not, see <https://www.gnu.org/licenses/>.
 *
 * File: moe.ouom.neriplayer.platform.netease.api.recognition/NeteaseAudioFingerprinter
 * Created: 2026-10-16
 */

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import moe.ouom.neriplayer.common.logging.NPLogger
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

private const val LOG_TAG = "NERI-NeteaseAudioFP"
private const val FP_ASSET_URL = "file:///android_asset/netease_audio_match/index.html"
private const val FP_BRIDGE_NAME = "NeriAudioFP"
private const val FP_SCRIPT = "window.neriGenerateAudioFP"
private const val FP_TIMEOUT_MS = 30_000L

/**
 * 网易识曲要求的输入采样率。afp.wasm 的 FFT 直接按"样本序号=固定时间轴"解释输入，
 * 喂 44.1kHz 会让整个频谱被拉伸约 5.5 倍而必然识别失败，所以任何来源都要先重采样。
 */
const val NETEASE_MATCH_SAMPLE_RATE = 8_000

/**
 * 单次识别的录音秒数。
 *
 * A/B 定案（同机同歌单轮多次）：保持 3 秒——与 afp.wasm 的官方 demo / Chrome 扩展
 * 的标称窗口一致，`duration` 上报值与指纹实际长度必须严格一致；5 秒未见命中率优势。
 */
const val NETEASE_MATCH_DURATION_SECONDS = 3
const val NETEASE_MATCH_SAMPLE_COUNT = NETEASE_MATCH_SAMPLE_RATE * NETEASE_MATCH_DURATION_SECONDS

/**
 * 用网易官方 afp.wasm 计算音频指纹。
 *
 * 全网能稳定产出正确指纹的实现只有一种：跑网易自己那份 Emscripten 构建产物
 * （导出全局 `GenerateFP`）。这里用一次性离屏 WebView 承载，与仓库里扫码登录、
 * YouTube PoToken / EJS 求解的思路一致，零新增三方依赖。
 *
 * 资产是 CommonJS 风格的普通脚本（不是 ES module），所以可以用
 * [FP_ASSET_URL] 直接加载，无需 WebViewAssetLoader；`blockNetworkLoads` 只拦网络，
 * 不影响 asset 读取，因此这条路径既简单又确保引擎不联网。
 *
 * 输出为 base64 指纹，可直接作为识曲接口的 rawdata。
 */
class NeteaseAudioFingerprinter(
    private val context: Context,
) {

    /** 主线程 Handler：离屏 WebView 永不 attach，只能用 Looper 派发，不能用 View.post。 */
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 麦克风路径：要求恰好 [NETEASE_MATCH_SAMPLE_COUNT] 个 8kHz 样本。
     */
    suspend fun generate(samples: FloatArray): String {
        require(samples.size == NETEASE_MATCH_SAMPLE_COUNT) {
            "指纹需要 $NETEASE_MATCH_SAMPLE_COUNT 个 8kHz 样本，实际 ${samples.size}"
        }
        return runFingerprintWebView(encodePcm(samples))
    }

    /**
     * 外放捕获路径：任意采样率的单声道 Float32 PCM，内部按 [targetSeconds] 截取中段
     * 并重采样到 [NETEASE_MATCH_SAMPLE_RATE]。
     *
     * 截"中段"而不是开头：捕获刚启动时 AudioRecord 常拿到静音/缓冲噪声，
     * 中间若干秒才是真正在播的内容。
     */
    suspend fun generateFromPcm(
        pcm: FloatArray,
        sourceSampleRate: Int,
        targetSeconds: Int = NETEASE_MATCH_DURATION_SECONDS,
    ): String {
        require(pcm.isNotEmpty()) { "pcm must not be empty" }
        require(sourceSampleRate > 0) { "sourceSampleRate must be positive" }
        val resampled = withContext(Dispatchers.Default) {
            resampleToMatchWindow(pcm, sourceSampleRate, targetSeconds)
        }
        if (resampled.size < NETEASE_MATCH_SAMPLE_RATE) {
            throw IOException("捕获音频太短（${resampled.size} 样本）")
        }
        return runFingerprintWebView(encodePcm(resampled))
    }

    private suspend fun encodePcm(samples: FloatArray): String =
        withContext(Dispatchers.Default) {
            val bytes = ByteBuffer
                .allocate(samples.size * Float.SIZE_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply { asFloatBuffer().put(samples) }
                .array()
            Base64.encodeToString(bytes, Base64.NO_WRAP)
        }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun runFingerprintWebView(encodedSamples: String): String =
        withContext(Dispatchers.Main.immediate) {
            val created = System.currentTimeMillis()
            val webView = WebView(context)
            NPLogger.d(LOG_TAG, "stage=webview-created ms=${System.currentTimeMillis() - created}")
            try {
                withTimeout(FP_TIMEOUT_MS.milliseconds) {
                    suspendCancellableCoroutine { continuation ->
                        val submitted = AtomicBoolean(false)
                        val bridge = FingerprintBridge(
                            onResult = { fingerprint ->
                                NPLogger.d(
                                    LOG_TAG,
                                    "stage=result ms=${System.currentTimeMillis() - created} len=${fingerprint.length}",
                                )
                                if (continuation.isActive) continuation.resume(fingerprint)
                            },
                            onError = { message ->
                                NPLogger.e(
                                    LOG_TAG,
                                    "stage=page-error ms=${System.currentTimeMillis() - created} $message",
                                )
                                if (continuation.isActive) {
                                    continuation.resumeWithException(
                                        IOException("指纹计算失败: $message"),
                                    )
                                }
                            },
                            onReady = {
                                NPLogger.d(
                                    LOG_TAG,
                                    "stage=page-ready ms=${System.currentTimeMillis() - created}",
                                )
                                if (continuation.isActive) {
                                    submit(webView, encodedSamples, submitted, "pageReady")
                                }
                            },
                        )

                        webView.settings.javaScriptEnabled = true
                        webView.settings.allowFileAccess = true
                        webView.settings.blockNetworkLoads = true
                        // 诊断：JS console 默认不落 logcat，转发到 NPLogger；
                        // 同时允许 chrome://inspect 远程调试引擎页
                        WebView.setWebContentsDebuggingEnabled(true)

                        // 诊断期专用：把加载生命周期每个节点打到 logcat，
                        // 用于区分"构造阻塞/加载未启动/脚本挂起"三种卡死形态
                        webView.webChromeClient = object : WebChromeClient() {
                            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                                NPLogger.d(
                                    LOG_TAG,
                                    "js ${message.messageLevel()}: ${message.message()}",
                                )
                                return true
                            }
                        }

                        webView.addJavascriptInterface(bridge, FP_BRIDGE_NAME)
                        webView.webViewClient = object : WebViewClient() {
                            override fun onPageStarted(
                                view: WebView,
                                url: String?,
                                favicon: android.graphics.Bitmap?,
                            ) {
                                NPLogger.d(LOG_TAG, "stage=page-started ms=${System.currentTimeMillis() - created} $url")
                            }

                            override fun onReceivedHttpError(
                                view: WebView,
                                request: WebResourceRequest,
                                errorResponse: android.webkit.WebResourceResponse,
                            ) {
                                NPLogger.w(
                                    LOG_TAG,
                                    "stage=http-error ${request.url} code=${errorResponse.statusCode}",
                                )
                            }

                            override fun onReceivedError(
                                view: WebView,
                                request: WebResourceRequest,
                                error: WebResourceError,
                            ) {
                                val asset = request.url.toString()
                                val required = asset.endsWith("/afp.js") ||
                                    asset.endsWith("/afp.wasm.js") ||
                                    asset.endsWith("/index.html")
                                if (continuation.isActive && required) {
                                    NPLogger.e(
                                        LOG_TAG,
                                        "fingerprint asset failed: $asset (${error.description})",
                                    )
                                    continuation.resumeWithException(
                                        IOException("指纹引擎资源加载失败"),
                                    )
                                }
                            }

                            override fun onPageFinished(view: WebView, url: String) {
                                if (continuation.isActive) {
                                    submit(view, encodedSamples, submitted, "pageFinished")
                                }
                            }
                        }
                        webView.loadUrl(FP_ASSET_URL)
                    }
                }
            } finally {
                webView.stopLoading()
                webView.removeJavascriptInterface(FP_BRIDGE_NAME)
                webView.destroy()
            }
        }

    /**
     * 提交 PCM 给页面里的 [FP_SCRIPT]。
     *
     * 两个触发点（引擎主动上报 ready、以及 [WebViewClient.onPageFinished] 兜底）
     * 都可能早于 wasm 真正就绪——这没问题，afp.js 的 `GenerateFP` 内部会轮询等待
     * wasm，重复触发由 JS 侧的"首次结果生效"策略吸收（Kotlin 端用
     * continuation.isActive 保证只取第一个结果）。
     */
    /**
     * 提交 PCM 给页面里的 [FP_SCRIPT]。
     *
     * ⚠ 不能用 [WebView.post] / View.post：离屏 WebView 永远不 attach 到窗口，
     * View 的 run queue 会在 dispatchAttachedToWindow 才排空——post 的任务因此永不执行，
     * 表现为页面加载正常、引擎就绪，但 PCM 从未送达、静默超时（真机实测踩过）。
     * 必须直接 post 到主 Looper（evaluateJavascript 只要求主线程，不要求 attached）。
     */
    private fun submit(
        view: WebView,
        encodedSamples: String,
        submitted: AtomicBoolean,
        reason: String,
    ) {
        mainHandler.post {
            if (submitted.getAndSet(true)) {
                NPLogger.d(LOG_TAG, "fingerprint submit via $reason (re-submit)")
            } else {
                NPLogger.d(LOG_TAG, "fingerprint submit via $reason")
            }
            runCatching {
                view.evaluateJavascript("$FP_SCRIPT(${JSONObject.quote(encodedSamples)})", null)
            }.onFailure { NPLogger.e(LOG_TAG, "evaluateJavascript failed", it) }
        }
    }

    private class FingerprintBridge(
        private val onResult: (String) -> Unit,
        private val onError: (String) -> Unit,
        private val onReady: () -> Unit,
    ) {
        @JavascriptInterface
        fun onResult(fingerprint: String) = onResult.invoke(fingerprint)

        @JavascriptInterface
        fun onError(message: String) = onError.invoke(message)

        @JavascriptInterface
        fun onPageReady() = onReady.invoke()
    }
}

/**
 * 重采样并截取中段窗口（线性插值版）。
 *
 * A/B 实测：boxcar 均值版在低信噪比下命中率反而更低——均值窗相当于额外压掉
 * 3~4kHz 的能量，而 AFP 谱峰有不少落在那附近；线性插值版虽有混叠，但社区
 * （bmsc/Mei）与官方 demo 的等效路径都保持了这部分高频，实测更稳。保留线性版。
 */
internal fun resampleToMatchWindow(
    pcm: FloatArray,
    sourceSampleRate: Int,
    targetSeconds: Int,
): FloatArray {
    val targetCount = targetSeconds * NETEASE_MATCH_SAMPLE_RATE
    val sourceWindow = (targetSeconds * sourceSampleRate).coerceAtMost(pcm.size)
    if (sourceWindow <= 0) return FloatArray(0)

    // 居中截取：丢掉头尾各 (pcm.size - sourceWindow) / 2
    val start = ((pcm.size - sourceWindow) / 2).coerceAtLeast(0)
    if (sourceSampleRate == NETEASE_MATCH_SAMPLE_RATE) {
        return if (sourceWindow >= targetCount) {
            pcm.copyOfRange(start, start + targetCount)
        } else {
            pcm.copyOfRange(start, start + sourceWindow)
        }
    }

    val ratio = sourceSampleRate.toFloat() / NETEASE_MATCH_SAMPLE_RATE
    val available = (pcm.size - start)
    val outCount = minOf(targetCount, (available / ratio).roundToInt())
    if (outCount <= 0) return FloatArray(0)

    val out = FloatArray(outCount)
    for (i in 0 until outCount) {
        val srcPos = i * ratio
        val i0 = srcPos.toInt()
        val frac = srcPos - i0
        val a = pcm[start + i0]
        val b = if (i0 + 1 < available) pcm[start + i0 + 1] else a
        out[i] = a + (b - a) * frac
    }
    return out
}
