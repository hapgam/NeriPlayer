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
 * File: moe.ouom.neriplayer.platform.netease.api.recognition/NeteaseMatchResampleTest
 * Created: 2026-10-17
 */

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 重采样窗口与响度探针的纯函数测试。 */
class NeteaseMatchResampleTest {

    @Test
    fun `integer ratio decimates by sampling every nth point`() {
        // 16k 源、1 秒窗口 → 8000 输出。线性插值在整比 ratio=2 上取整数位，
        // 等价于 2 倍抽取（这是 A/B 定案保留的行为：社区与官方 demo 的等效路径一致）
        val pcm = FloatArray(16_000) { if (it % 2 == 0) 0.5f else 0.25f }
        val out = resampleToMatchWindow(pcm, 16_000, 1)
        assertEquals(8_000, out.size)
        assertEquals(0.5f, out[0], 1e-6f)
        assertEquals(0.5f, out[7_999], 1e-6f)
    }

    @Test
    fun `window centers on middle when input longer than target`() {
        // 3 秒 8k 源、只取 1 秒：居中窗口应是中段（前段填 0，后段填 0，中段 1）
        val pcm = FloatArray(24_000) { if (it in 8_000 until 16_000) 1f else 0f }
        val out = resampleToMatchWindow(pcm, 8_000, 1)
        assertEquals(8_000, out.size)
        assertTrue("中心窗口应几乎全 1", out.all { it > 0.99f })
    }

    @Test
    fun `same rate passthrough returns intact window`() {
        val pcm = FloatArray(8_000) { it / 8_000f }
        val out = resampleToMatchWindow(pcm, 8_000, 1)
        assertEquals(8_000, out.size)
        assertEquals(pcm[100], out[100], 1e-6f)
    }

    @Test
    fun `non integer ratio produces bounded output`() {
        // 44.1k → 8k 非整比：输出长度不得越界、不得为负
        val pcm = FloatArray(44_100) { 0.1f }
        val out = resampleToMatchWindow(pcm, 44_100, 1)
        assertTrue(out.size in 1..8_000)
        assertEquals(0.1f, out[0], 1e-6f)
    }

    @Test
    fun `loudness stats measure peak and rms`() {
        val pcm = floatArrayOf(0f, 0.5f, -0.5f, 0f)
        val (peak, rms) = pcm.loudnessStats()
        assertEquals(0.5f, peak, 1e-6f)
        assertEquals(0.3535f, rms, 1e-3f)
        assertEquals(0f to 0f, FloatArray(0).loudnessStats())
    }

    @Test
    fun `loudest window picks the loud segment and short input passes through`() {
        // 8 秒 16k 源：前 3 秒轻、后 5 秒响。3 秒窗、半窗步长 → 应完整落在响亮段内
        val sampleRate = 16_000
        val pcm = FloatArray(8 * sampleRate) { if (it >= 3 * sampleRate) 0.3f else 0.001f }
        val win = selectLoudestWindow(pcm, sampleRate, windowSeconds = 3)
        assertEquals(3 * sampleRate, win.pcm.size)
        assertTrue("窗口应几乎全为响亮段", win.pcm.all { it > 0.2f })
        assertTrue(win.startSample >= 2 * sampleRate)

        // 不足一窗：原样返回
        val short = FloatArray(sampleRate)
        val passthrough = selectLoudestWindow(short, sampleRate, windowSeconds = 3)
        assertEquals(short.size, passthrough.pcm.size)
        assertEquals(0, passthrough.startSample)
    }
}
