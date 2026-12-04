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
 * File: moe.ouom.neriplayer.platform.netease.api.recognition/NeteaseSongRecognizer
 * Created: 2026-10-16
 */

import android.content.Context
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import java.io.IOException

private const val LOG_TAG = "NERI-NeteaseRecognizer"

/**
 * 听歌识曲编排器：取音 → 指纹 → 匹配。
 *
 * 两个入口对应两个声源：
 * - [recognizeFromMicrophone]：麦克风收环境声（含外放的别的 App 的声音）。
 *   这是唯一"对任何音源都有效"的路径，也是网易官方识曲的做法。
 * - [recognizeFromCapture]：接收上层 AudioPlaybackCapture 采到的 PCM 直接识别。
 *   注意系统限制：只能采到显式声明 allowAudioPlaybackCapture=true 的 App，
 *   且采不到本 App 自己的声音——是否可用完全取决于目标 App，UI 文案不得承诺"识别任何外放"。
 *
 * 结果只含 songId 与元信息；播放链接仍由上层既有的 getSongDetail 链路补齐。
 * 麦克风路径需调用方已持有 RECORD_AUDIO 权限。
 */
class NeteaseSongRecognizer(
    context: Context,
    client: NeteaseClient,
) {

    private val fingerprinter = NeteaseAudioFingerprinter(context.applicationContext)
    private val matchClient = NeteaseAudioMatchClient(client)
    private val micSource = NeteaseMicAudioSource(durationSeconds = MIC_LISTEN_SECONDS)

    /**
     * 麦克风识曲：录 [MIC_LISTEN_SECONDS] 秒，滑窗挑选能量最大的
     * [NETEASE_MATCH_DURATION_SECONDS] 秒送识别。
     *
     * 固定取开头 3 秒时，命中与否取决于歌曲恰好在播前奏还是副歌——用户表现为
     * "偶尔才成一次"。多录几秒再挑最响的窗口，等于把赌运气换成挑副歌，是命中率
     * 最便宜的一刀；上报 duration 仍是 3，与指纹实际长度严格一致（A/B 已证明
     * 拉长窗口本身无收益）。
     */
    @Throws(IOException::class)
    suspend fun recognizeFromMicrophone(): List<NeteaseMatchedSong> {
        val recording = micSource.record()
        val window = selectLoudestWindow(
            pcm = recording.pcm,
            sampleRate = recording.sampleRate,
            windowSeconds = NETEASE_MATCH_DURATION_SECONDS,
        )
        val fingerprint = fingerprinter.generateFromPcm(
            pcm = window.pcm,
            sourceSampleRate = window.sampleRate,
            targetSeconds = NETEASE_MATCH_DURATION_SECONDS,
        )
        NPLogger.d(
            LOG_TAG,
            "mic fingerprint ready, len=${fingerprint.length} " +
                "window=${window.startSample}/${recording.pcm.size}",
        )
        return matchClient.match(
            fingerprintBase64 = fingerprint,
            durationSeconds = NETEASE_MATCH_DURATION_SECONDS.toDouble(),
        )
    }

    /**
     * 外放内录识曲：任意采样率的单声道 Float32 PCM。
     *
     * @param durationSeconds 内部截取的时间窗秒数，同时作为上报给接口的 duration。
     */
    @Throws(IOException::class)
    suspend fun recognizeFromCapture(
        pcm: FloatArray,
        sampleRate: Int,
        durationSeconds: Int = NETEASE_MATCH_DURATION_SECONDS,
    ): List<NeteaseMatchedSong> {
        val fingerprint = fingerprinter.generateFromPcm(pcm, sampleRate, durationSeconds)
        NPLogger.d(LOG_TAG, "capture fingerprint ready, len=${fingerprint.length}")
        return matchClient.match(
            fingerprintBase64 = fingerprint,
            durationSeconds = durationSeconds.toDouble(),
        )
    }
}

/** 麦克风一次识曲的总录音秒数；内部再滑窗挑最响的 3 秒。 */
const val MIC_LISTEN_SECONDS = 9

data class LoudWindow(
    val pcm: FloatArray,
    val sampleRate: Int,
    val startSample: Int,
)

/**
 * 滑窗挑选 RMS 最大的 [windowSeconds] 秒。
 *
 * 步长取半个窗口，保证副歌/高潮段不会被窗口边界劈开；RMS 而非峰值：峰值易被
 * 单个咔哒噪声骗到。录音不足一个窗口时原样返回。
 */
internal fun selectLoudestWindow(
    pcm: FloatArray,
    sampleRate: Int,
    windowSeconds: Int,
): LoudWindow {
    val win = windowSeconds * sampleRate
    if (pcm.size <= win) return LoudWindow(pcm, sampleRate, 0)

    val hop = win / 2
    var bestStart = 0
    var bestScore = -1.0
    var start = 0
    while (start + win <= pcm.size) {
        var sumSq = 0.0
        for (i in start until start + win) {
            val v = pcm[i]
            sumSq += v.toDouble() * v
        }
        val score = sumSq / win
        if (score > bestScore) {
            bestScore = score
            bestStart = start
        }
        start += hop
    }
    return LoudWindow(pcm.copyOfRange(bestStart, (bestStart + win).coerceAtMost(pcm.size)), sampleRate, bestStart)
}
