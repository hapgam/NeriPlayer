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
 * File: moe.ouom.neriplayer.platform.netease.api.recognition/NeteaseAudioMatchParseTest
 * Created: 2026-10-17
 */

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 识曲返回体解析的形态兼容测试。字段形态取自社区实现的真实样本；
 * `noMatchReason` 空结果这条是主力路径，必须安静返回空表而不是抛。
 */
class NeteaseAudioMatchParseTest {

    @Test
    fun `parses data result songs with artists and album`() {
        val raw = """
            {
              "code": 200,
              "data": {
                "result": [
                  {
                    "song": {
                      "id": 1824020871,
                      "name": "富士山下",
                      "artists": [{ "name": "陈奕迅" }, { "name": "泳儿" }],
                      "album": { "name": "What's Going On" }
                    },
                    "startTime": 12.5
                  },
                  {
                    "song": { "id": 347230, "name": "海阔天空", "artists": [{ "name": "Beyond" }] },
                    "startTime": 0
                  }
                ]
              }
            }
        """.trimIndent()

        val songs = parseNeteaseAudioMatchResult(raw)
        assertEquals(2, songs.size)
        assertEquals(1824020871L, songs[0].songId)
        assertEquals("富士山下", songs[0].name)
        assertEquals("陈奕迅 / 泳儿", songs[0].artists)
        assertEquals("What's Going On", songs[0].album)
        assertEquals(12.5, songs[0].startTime, 0.001)
    }

    @Test
    fun `supports root result and songInfo and title fallbacks`() {
        val raw = """
            {
              "code": 200,
              "result": [
                { "songInfo": { "songId": 42, "title": "T", "artist": "A", "albumName": "AL", "startTime": 3 } }
              ]
            }
        """.trimIndent()

        val songs = parseNeteaseAudioMatchResult(raw)
        assertEquals(1, songs.size)
        assertEquals(42L, songs[0].songId)
        assertEquals("T", songs[0].name)
        assertEquals("A", songs[0].artists)
        assertEquals("AL", songs[0].album)
    }

    @Test
    fun `no match returns empty without throwing`() {
        val raw = """
            {"data":{"type":0,"queryId":"x","result":null,"noMatchReason":10},"code":200,"message":""}
        """.trimIndent()
        assertTrue(parseNeteaseAudioMatchResult(raw).isEmpty())
    }

    @Test
    fun `garbage input yields empty and dedupes by song id`() {
        assertTrue(parseNeteaseAudioMatchResult("not json").isEmpty())
        assertTrue(parseNeteaseAudioMatchResult("""{"code":401}""").isEmpty())

        val dup = """
            {"data":{"result":[
              {"song":{"id":7,"name":"a"}},
              {"song":{"id":7,"name":"a again"}}
            ]}}
        """.trimIndent()
        assertEquals(1, parseNeteaseAudioMatchResult(dup).size)
    }
}
