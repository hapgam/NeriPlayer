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
 * File: moe.ouom.neriplayer.platform.netease.api.recognition/NeteaseAudioMatchClient
 * Created: 2026-10-16
 */

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import moe.ouom.neriplayer.common.logging.NPLogger
import moe.ouom.neriplayer.data.model.netease.crypto.CryptoMode
import moe.ouom.neriplayer.platform.netease.api.client.NeteaseClient
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.security.SecureRandom
import java.util.Locale

private const val LOG_TAG = "NERI-NeteaseAudioMatch"

/** 网易云识曲接口（逆向接口，匿名可用，明文 GET query，不走 weapi/eapi 加密）。 */
private const val AUDIO_MATCH_URL = "https://interface.music.163.com/api/music/audio/match"

/** 指纹算法标识。社区实现一致使用 shazam_v2。 */
const val NETEASE_AUDIO_MATCH_ALGORITHM = "shazam_v2"

private const val AUDIO_MATCH_MIN_DURATION = 1.0
private const val AUDIO_MATCH_MAX_DURATION = 15.0

/**
 * 单条识曲结果。
 *
 * @param startTime 命中片段在原曲中的起始偏移。该字段单位随接口版本变化（秒/毫秒），
 *   这里保留服务端原值不换算，仅用于展示与日志。
 */
data class NeteaseMatchedSong(
    val songId: Long,
    val name: String,
    val artists: String,
    val album: String,
    val startTime: Double,
)

/**
 * 听歌识曲匹配客户端：提交 [NeteaseAudioFingerprinter] 产出的 base64 指纹，
 * 解析返回的歌曲列表。
 *
 * 该接口不加密、不要求登录 cookie，因此直接复用 [NeteaseClient.request] 的
 * [CryptoMode.API]（明文）通道，顺带继承它的 UA / Referer / CookieJar / 代理与
 * HTTP/1.1 兜底，无需另起 OkHttpClient。
 */
class NeteaseAudioMatchClient(
    private val client: NeteaseClient,
) {

    @Throws(IOException::class)
    suspend fun match(
        fingerprintBase64: String,
        durationSeconds: Double,
    ): List<NeteaseMatchedSong> {
        require(fingerprintBase64.isNotBlank()) { "fingerprintBase64 must not be blank" }
        val duration = durationSeconds
            .coerceIn(AUDIO_MATCH_MIN_DURATION, AUDIO_MATCH_MAX_DURATION)
            .let { "%.3f".format(Locale.US, it) }

        val params = mapOf<String, Any>(
            "sessionId" to newAudioMatchSessionId(),
            "algorithmCode" to NETEASE_AUDIO_MATCH_ALGORITHM,
            "duration" to duration,
            "rawdata" to fingerprintBase64,
            "times" to "1",
            "decrypt" to "1",
        )

        val raw = withContext(Dispatchers.IO) {
            client.request(
                url = AUDIO_MATCH_URL,
                params = params,
                mode = CryptoMode.API,
                method = "GET",
                usePersistedCookies = false,
                retryHttp1OnStreamReset = true,
            )
        }
        val songs = parseNeteaseAudioMatchResult(raw)
        NPLogger.d(LOG_TAG, "match done: duration=$duration, parsed=${songs.size}")
        if (songs.isEmpty()) {
            NPLogger.w(LOG_TAG, "match empty result, raw head=${raw.take(300)}")
        }
        return songs
    }
}

/**
 * 解析识曲返回体。非官方接口的 `decrypt=1` 返回字段历史上有多形态，这里做多键兜底：
 * `data.result[]` / 根级 `result[]`；每项里 `song` / `songInfo` / 自身；
 * 歌名 `name` / `title`；歌手 `artists`(数组) / `artist`(数组或字符串)；专辑对象或字符串。
 */
internal fun parseNeteaseAudioMatchResult(raw: String): List<NeteaseMatchedSong> {
    val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
    val code = root.optInt("code", -1)
    if (code != -1 && code != 200) {
        NPLogger.w(LOG_TAG, "match returned code=$code, msg=${root.optString("msg")}")
    }

    val results: JSONArray = root.optJSONObject("data")?.optJSONArray("result")
        ?: root.optJSONArray("result")
        ?: return emptyList()

    val songs = ArrayList<NeteaseMatchedSong>(results.length())
    val seenSongIds = HashSet<Long>()
    for (i in 0 until results.length()) {
        val entry = results.optJSONObject(i) ?: continue
        val song = entry.optJSONObject("song")
            ?: entry.optJSONObject("songInfo")
            ?: entry
        val songId = song.optLong("id", 0L).takeIf { it > 0L }
            ?: song.optLong("songId", 0L).takeIf { it > 0L }
            ?: continue
        if (!seenSongIds.add(songId)) continue

        val name = song.optString("name", "").ifBlank { song.optString("title", "") }
        val startTime = entry.optDouble("startTime", song.optDouble("startTime", 0.0))

        songs.add(
            NeteaseMatchedSong(
                songId = songId,
                name = name,
                artists = song.artistsToString(),
                album = song.albumToString(),
                startTime = if (startTime.isNaN() || startTime.isInfinite()) 0.0 else startTime,
            )
        )
    }
    return songs
}

private fun JSONObject.artistsToString(): String {
    val fromArray: (String) -> String? = { key ->
        optJSONArray(key)?.let { arr ->
            val names = ArrayList<String>(arr.length())
            for (j in 0 until arr.length()) {
                val item = arr.optJSONObject(j)
                val value = item?.optString("name").orEmpty().ifBlank { arr.optString(j) }
                if (value.isNotBlank()) names.add(value)
            }
            names.joinToString(" / ").takeIf { it.isNotEmpty() }
        }
    }
    return fromArray("artists")
        ?: fromArray("artist")
        ?: optString("artists", "").ifBlank { optString("artist", "") }
}

private fun JSONObject.albumToString(): String {
    optJSONObject("album")?.let { return it.optString("name", "") }
    return optString("albumName", "").ifBlank { optString("album", "") }
}

/** 每次识别换一个 sessionId（随机更贴近真实客户端）。 */
private fun newAudioMatchSessionId(): String {
    val bytes = ByteArray(16)
    SecureRandom().nextBytes(bytes)
    val hex = "0123456789abcdef"
    return buildString(bytes.size * 2) {
        bytes.forEach { byte ->
            val value = byte.toInt() and 0xff
            append(hex[value ushr 4])
            append(hex[value and 0x0f])
        }
    }
}
