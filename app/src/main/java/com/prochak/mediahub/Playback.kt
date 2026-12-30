package com.prochak.mediahub

import org.json.JSONObject

/** Skip segments and next-episode choices, ported from mediahub.lua. No Android code here. */
data class Segment(val kind: String, val start: Long, val end: Long?) {
    val button: String get() = "Skip " + kind.replaceFirstChar { it.uppercase() }

    fun contains(position: Long): Boolean = position >= start && (end == null || position < end - 250)
}

object Playback {
    private val kinds = listOf("intro", "recap", "credits", "preview")

    /** Times in milliseconds; a missing end means "to the end of the file". */
    fun segments(reply: JSONObject): List<Segment> = kinds.flatMap { kind ->
        val list = reply.optJSONArray(kind)
        (0 until (list?.length() ?: 0)).mapNotNull { i ->
            val o = list!!.optJSONObject(i) ?: return@mapNotNull null
            val start = if (o.isNull("start_ms")) null else o.optLong("start_ms")
            val end = if (o.isNull("end_ms")) 0L else o.optLong("end_ms")
            when {
                end > 0 -> Segment(kind, start ?: 0, end)
                start != null && start > 0 -> Segment(kind, start, null)
                else -> null
            }
        }
    }.sortedBy { it.start }

    const val COUNTDOWN = 10_000L

    /** When the "Up next" card appears: at the credits, or 10 seconds before the end. */
    fun upNextAt(duration: Long, segments: List<Segment>): Long {
        val credits = segments.firstOrNull { it.kind == "credits" && it.start > duration / 2 }
        return minOf(credits?.start ?: Long.MAX_VALUE, duration - COUNTDOWN)
    }

    private fun group(file: String): String? =
        Regex("-([A-Za-z0-9]+)(\\[[^\\]]*\\])?\\.(mkv|mp4|avi|webm)$", RegexOption.IGNORE_CASE)
            .find(file)?.groupValues?.get(1)

    private fun hash(url: String): String? = Regex("/([0-9a-fA-F]{40})(/|$)").find(url)?.groupValues?.get(1)

    private fun resolution(file: String): String? = Regex("2160p|1080p|720p").find(file)?.value

    /**
     * The next episode's stream closest to the one playing: same torrent, then same
     * release group, then same resolution. `streams` is already best first.
     */
    fun closest(streams: List<Stream>, url: String, file: String): Stream? {
        val hash = hash(url)
        val group = group(file)
        val res = resolution(file)
        // a TorBox library link names its torrent instead
        val torrent = Regex("torrent_id=\\d+&").find(url)?.value
        return streams.maxByOrNull { s ->
            (if (hash != null && s.url.contains(hash, true)) 100 else 0) +
                (if (torrent != null && torrent in s.url) 100 else 0) +
                (if (group != null && s.file.contains("-$group")) 10 else 0) +
                (if (res != null && s.file.contains(res)) 5 else 0)
        }
    }
}
