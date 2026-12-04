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
 * File: moe.ouom.neriplayer.platform.netease.api.recognition/NeteaseMicAudioSource
 * Created: 2026-10-16
 */

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import java.io.IOException
import kotlin.math.roundToInt

private const val LOG_TAG = "NERI-NeteaseMic"

/**
 * 采集采样率候选顺序。
 *
 * 16k 优先：识曲只要求最终 8kHz，源采样率本身不是瓶颈——真机对照（同一 16k 路径，
 * 播放音量减半后 peak 从 0.0059 跌到 0.0006）证明瓶颈是麦克风信噪比，而非候选率
 * 之间的衰减差异。16k 排在 44.1k/48k 前是因为抽取比小、boxcar 滤波更平滑；8k 垫底
 * 是兼容直接支持 8k 采集的机型（省一道重采样）。任一候选失败自动跳下一个。
 */
private val CANDIDATE_SAMPLE_RATES = intArrayOf(16_000, 44_100, 48_000, 8_000)

/**
 * 录音源候选顺序。
 *
 * UNPROCESSED（API 24+）保留原始频谱，是识曲/声学测量的正确源；MIC 次之。
 * VOICE_RECOGNITION 放最后仅作兜底：它是为"单人语音"调校的采集链，陷波与降噪会
 * 把音乐的高频与泛音当噪声压掉——实测正是识别不出歌的经典原因。
 */
private val CANDIDATE_AUDIO_SOURCES = intArrayOf(
    MediaRecorder.AudioSource.UNPROCESSED,
    MediaRecorder.AudioSource.MIC,
    MediaRecorder.AudioSource.VOICE_RECOGNITION,
)

/** 无进展判定：连续 STALL_BUDGET_MS 没读到任何帧就换下一个候选，杜绝无限转圈。 */
private const val READ_POLL_MS = 50L
private const val STALL_BUDGET_MS = 4_000L

class NeteaseMicRecording(
    val pcm: FloatArray,
    val sampleRate: Int,
)

/**
 * 麦克风识曲录音源：产出单声道 Float32 PCM 与其真实采样率。
 *
 * 关键约束（本机实测踩出来的）：
 * - 用 [AudioRecord.READ_NON_BLOCKING] 轮询而非 READ_BLOCKING——流"开着不出帧"时
 *   后者会永久卡死，表现为按钮转圈、无超时无报错；
 * - 采样率/录音源按候选顺序探测，任一候选超预算即弃用，绝不无限等待；
 * - 所有候选都失败必须抛 [IOException]，让 UI 明确报错；
 * - 显式关闭 AEC / AGC / NS，避免频谱改写拉低命中率。
 *
 * 调用方需已持有 RECORD_AUDIO 权限。
 */
class NeteaseMicAudioSource(
    private val durationSeconds: Int = NETEASE_MATCH_DURATION_SECONDS,
) {

    @SuppressLint("MissingPermission")
    suspend fun record(): NeteaseMicRecording = withContext(Dispatchers.IO) {
        val failures = mutableListOf<String>()
        for (source in CANDIDATE_AUDIO_SOURCES) {
            for (rate in CANDIDATE_SAMPLE_RATES) {
                currentCoroutineContext().ensureActive()
                val attempt = "source=$source rate=$rate"
                try {
                    val pcm = recordOnce(source, rate)
                    val stats = pcm.loudnessStats()
                    NPLogger.d(
                        LOG_TAG,
                        "captured ok: $attempt samples=${pcm.size} " +
                            "peak=${"%.4f".format(stats.first)} rms=${"%.4f".format(stats.second)}",
                    )
                    return@withContext NeteaseMicRecording(pcm, rate)
                } catch (e: IOException) {
                    NPLogger.w(LOG_TAG, "capture failed: $attempt -> ${e.message}")
                    failures += "$attempt: ${e.message}"
                }
            }
        }
        throw IOException("麦克风不可用（已试 ${failures.size} 种组合，最后: ${failures.lastOrNull()}）")
    }

    /**
     * 录音响度探针。
     *
     * 部分机型上某些音频源会"流正常但全零"（静音假流）。识别到近似静音时按失败处理，
     * 换下一个候选源；全部候选都静音则明确报错——把"麦克风没收到声音"与
     * "收到了但曲库匹配不上"这两种完全不同的失败分开，不再混成 noMatch。
     */
    private suspend fun recordOnce(source: Int, sampleRate: Int): FloatArray {
        val minBytes = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBytes <= 0) throw IOException("不支持采样率 $sampleRate")

        val targetSamples = (durationSeconds * sampleRate * 1.15).roundToInt()
        val record = try {
            AudioRecord(
                source,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBytes * 2, targetSamples * Short.SIZE_BYTES),
            )
        } catch (e: IllegalArgumentException) {
            throw IOException("参数不被接受(${e.message})", e)
        } catch (e: SecurityException) {
            throw IOException("缺少麦克风权限", e)
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IOException("初始化失败")
        }

        val effects = listOfNotNull(
            runCatching { AcousticEchoCanceler.create(record.audioSessionId) }.getOrNull(),
            runCatching { AutomaticGainControl.create(record.audioSessionId) }.getOrNull(),
            runCatching { NoiseSuppressor.create(record.audioSessionId) }.getOrNull(),
        )

        val captured: FloatArray = try {
            effects.forEach { runCatching { it.enabled = false } }

            val samples = FloatArray(targetSamples)
            val chunk = ShortArray(maxOf(256, sampleRate / 20))
            var written = 0
            var lastProgressAt = System.currentTimeMillis()

            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IOException("未进入录音状态")
            }
            try {
                while (written < samples.size) {
                    currentCoroutineContext().ensureActive()
                    val read = record.read(
                        chunk,
                        0,
                        minOf(chunk.size, samples.size - written),
                        AudioRecord.READ_NON_BLOCKING,
                    )
                    when {
                        read > 0 -> {
                            for (i in 0 until read) samples[written + i] = chunk[i] / 32768f
                            written += read
                            lastProgressAt = System.currentTimeMillis()
                        }
                        read == 0 || read == AudioRecord.ERROR_INVALID_OPERATION -> {
                            if (System.currentTimeMillis() - lastProgressAt > STALL_BUDGET_MS) {
                                throw IOException("无数据帧（${STALL_BUDGET_MS}ms 无进展）")
                            }
                            delay(READ_POLL_MS)
                        }
                        else -> throw IOException("read 错误码 $read")
                    }
                }
            } finally {
                if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    runCatching { record.stop() }
                }
            }
            // 只保留前 durationSeconds 秒（15% 余量是补偿非阻塞轮询的空转）
            val keep = durationSeconds * sampleRate
            samples.copyOf(minOf(keep, written)).also {
                it.checkAudible("source=$source rate=$sampleRate")
            }
        } finally {
            effects.forEach { runCatching { it.release() } }
            record.release()
        }
        return captured
    }
}

/**
 * 静音判定阈（float 归一化幅值）。
 *
 * 只用于识别"硬件级静音假流"（全零或纯直流抖动），不是识曲可用音量下限——
 * 后者应由服务端裁决。真机实测低音量外放 peak 可低至 0.002~0.006 仍可能命中，
 * 所以阈值压在假流特征（<0.0001 量级）与可用信号之间，宁松勿紧。
 */
private const val SILENT_PEAK_THRESHOLD = 0.00015f

internal fun FloatArray.loudnessStats(): Pair<Float, Float> {
    if (isEmpty()) return 0f to 0f
    var peak = 0f
    var sumSq = 0.0
    for (v in this) {
        val abs = kotlin.math.abs(v)
        if (abs > peak) peak = abs
        sumSq += v.toDouble() * v.toDouble()
    }
    return peak to kotlin.math.sqrt(sumSq / size).toFloat()
}

private fun FloatArray.checkAudible(attempt: String) {
    val (peak, rms) = loudnessStats()
    if (peak < SILENT_PEAK_THRESHOLD) {
        throw IOException("疑似静音假流 peak=${"%.5f".format(peak)} rms=${"%.5f".format(rms)}")
    }
}
