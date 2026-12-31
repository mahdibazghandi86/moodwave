package com.moodwave.player.audio.lyrics

import com.moodwave.player.model.LyricsDoc
import com.moodwave.player.model.LyricsSource
import com.moodwave.player.model.Track
import com.moodwave.player.model.detectLanguage
import com.moodwave.player.model.parseLyricsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class LrcLibResult(
    val doc: LyricsDoc? = null,
    val instrumental: Boolean = false,
    val message: String = ""
) {
    val ok: Boolean get() = doc != null
}

/**
 * Free LRCLIB lookup. Only runs when the user taps "Search online".
 * Sends title, artist, album and duration (never the audio file).
 */
class LrcLibClient(
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    suspend fun lookup(track: Track): LrcLibResult = withContext(Dispatchers.IO) {
        var connection: HttpURLConnection? = null
        try {
            val url = buildUrl(track)
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Moodwave/1.5.0 (https://github.com/mahdibazghandi86/moodwave)")
                setRequestProperty("Accept", "application/json")
            }
            val code = connection.responseCode
            if (code == 404) return@withContext LrcLibResult(message = "No lyrics found on LRCLIB")
            if (code !in 200..299) return@withContext LrcLibResult(message = "LRCLIB error ($code)")
            val body = connection.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
                val sb = StringBuilder()
                val buf = CharArray(4096)
                while (sb.length < 1_000_000) {
                    val n = reader.read(buf)
                    if (n < 0) break
                    sb.append(buf, 0, n)
                }
                sb.toString()
            }
            parseLrcLibResponse(body, nowMs())
        } catch (_: IOException) {
            LrcLibResult(message = "Could not reach LRCLIB")
        } catch (_: Throwable) {
            LrcLibResult(message = "Could not reach LRCLIB")
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun buildUrl(track: Track): String {
        fun enc(value: String): String = URLEncoder.encode(value.trim(), "UTF-8")
        val durationSec = (track.durationMs / 1000L).coerceAtLeast(0L)
        return "https://lrclib.net/api/get?artist_name=${enc(track.artist)}" +
            "&track_name=${enc(track.title)}" +
            "&album_name=${enc(track.album)}" +
            "&duration=$durationSec"
    }
}

/** Pure parser for one LRCLIB /api/get response. */
fun parseLrcLibResponse(body: String, nowMs: Long = System.currentTimeMillis()): LrcLibResult {
    val json = try {
        JSONObject(body)
    } catch (_: Throwable) {
        return LrcLibResult(message = "Bad response from LRCLIB")
    }
    val instrumental = json.optBoolean("instrumental", false)
    if (instrumental) {
        return LrcLibResult(
            doc = LyricsDoc(
                lines = listOf(com.moodwave.player.model.LyricLine(text = "Instrumental")),
                synced = false,
                source = LyricsSource.LRCLIB,
                language = "",
                updatedAtMs = nowMs
            ),
            instrumental = true
        )
    }
    val syncedRaw = if (json.isNull("syncedLyrics")) "" else json.optString("syncedLyrics", "")
    if (syncedRaw.isNotBlank()) {
        val parsed = parseLyricsText(syncedRaw)
        if (!parsed.isEmpty) {
            val synced = parsed.synced
            val lines = parsed.lines
            return LrcLibResult(
                doc = LyricsDoc(
                    lines = lines,
                    synced = synced,
                    source = LyricsSource.LRCLIB,
                    language = detectLanguage(lines),
                    updatedAtMs = nowMs
                )
            )
        }
    }
    val plainRaw = if (json.isNull("plainLyrics")) "" else json.optString("plainLyrics", "")
    if (plainRaw.isNotBlank()) {
        val parsed = parseLyricsText(plainRaw)
        if (!parsed.isEmpty) {
            val lines = parsed.lines
            return LrcLibResult(
                doc = LyricsDoc(
                    lines = lines,
                    synced = false,
                    source = LyricsSource.LRCLIB,
                    language = detectLanguage(lines),
                    updatedAtMs = nowMs
                )
            )
        }
    }
    return LrcLibResult(message = "No lyrics found on LRCLIB")
}
