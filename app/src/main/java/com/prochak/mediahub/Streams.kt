package com.prochak.mediahub

import java.net.URLDecoder
import org.json.JSONArray
import org.json.JSONObject

/** Stream filtering and ranking, ported from mediahub.lua. No Android code here. */
data class Quality(
    val res: Int, val dv: Boolean, val plus: Boolean, val hdr: Boolean, val usable: Boolean,
) {
    val label: String
        get() = listOfNotNull(
            if (res == 2160) "4K" else "${res}p",
            "DV".takeIf { dv },
            if (plus) "HDR10+" else "HDR".takeIf { hdr },
        ).joinToString(" · ")
}

data class Screen(val hdr: Boolean, val dolbyVision: Boolean)

data class Stream(
    val url: String, val file: String, val label: String, val size: String,
    val res: Int, val score: Double,
)

object Streams {
    class Language(val code: String, val name: String, val words: List<String>, val flags: List<String>)

    private fun lang(code: String, name: String, words: String, vararg flags: String) =
        Language(code, name, words.split(' '), flags.toList())

    val languages = listOf(
        lang("en", "English", "eng english", "🇬🇧", "🇺🇸"),
        lang("it", "Italian", "ita italian", "🇮🇹"),
        lang("ru", "Russian", "rus russian", "🇷🇺"),
        lang("fr", "French", "fre fra french vff vfq truefrench", "🇫🇷"),
        lang("es", "Spanish", "spa esp spanish latino castellano", "🇪🇸", "🇲🇽"),
        lang("de", "German", "ger deu german", "🇩🇪"),
        lang("ja", "Japanese", "jpn jap japanese", "🇯🇵"),
        lang("ko", "Korean", "kor korean", "🇰🇷"),
        lang("zh", "Chinese", "chi zho chinese mandarin", "🇨🇳"),
        lang("hi", "Hindi", "hin hindi", "🇮🇳"),
        lang("pt", "Portuguese", "por portuguese dublado", "🇵🇹", "🇧🇷"),
        lang("pl", "Polish", "pol polish", "🇵🇱"),
        lang("uk", "Ukrainian", "ukr ukrainian", "🇺🇦"),
        lang("ta", "Tamil", "tam tamil"),
        lang("te", "Telugu", "tel telugu"),
        lang("ml", "Malayalam", "mal malayalam"),
        lang("kn", "Kannada", "kan kannada"),
        lang("tr", "Turkish", "tur turkish", "🇹🇷"),
        lang("th", "Thai", "tha thai", "🇹🇭"),
    )

    private val badTags = ("cam camrip hdcam ts hdts tsrip telesync tc hdtc telecine scr screener dvdscr " +
        "bdscr webscr predvd workprint hqcam camhd hdcamrip hdtsrip tcrip telesynch pdvd").split(' ')

    /** A whole "word": not touching other ASCII letters or digits. */
    private fun word(text: String, w: String) =
        Regex("(?<![a-z0-9])${Regex.escape(w)}(?![a-z0-9])").containsMatchIn(text)

    fun quality(text: String, title: String): Quality {
        var t = " ${text.lowercase()} "
        t = t.replace(Regex("\\.ts\\s*$"), " ") // the file type, not a "telesync" tag
        // drop the title itself, so a film called "Cam" isn't taken for a cam rip
        val words = Regex("[\\p{L}\\p{N}]+").findAll(title.lowercase()).map { Regex.escape(it.value) }.toList()
        if (words.isNotEmpty()) {
            t = t.replace(Regex("(?<![a-z0-9])" + words.joinToString("[. _\\-:']+") + "(?![a-z0-9])"), " ")
        }
        val res = when {
            word(t, "2160p") || word(t, "4k") || word(t, "uhd") -> 2160
            word(t, "1440p") -> 1440
            word(t, "1080p") || word(t, "fhd") -> 1080
            word(t, "720p") -> 720
            else -> 480
        }
        val plus = t.contains("hdr10+") || t.contains("hdr10plus")
        return Quality(
            res = res,
            dv = word(t, "dv") || word(t, "dovi") || Regex("dolby[ ._-]?vision").containsMatchIn(t),
            plus = plus,
            hdr = plus || word(t, "hdr") || word(t, "hdr10"),
            usable = badTags.none { word(t, it) },
        )
    }

    /** Resolution first (highest to lowest), then language, then dynamic range. */
    fun rank(q: Quality, tier: Int, screen: Screen): Double {
        var score = 0
        if (screen.hdr) {
            score += when {
                q.dv && q.plus -> 900
                q.dv || q.plus -> 800
                q.hdr -> 500
                else -> 0
            }
        } else if (q.hdr || q.dv) {
            score -= 300
        }
        // Dolby Vision with no HDR10 fallback has wrong colours without a DV screen
        if (q.dv && !q.hdr && !screen.dolbyVision) score -= 2000
        return (score + tier * 10000 + q.res * 100).toDouble()
    }

    /** Tier (2 = original language, 1 = includes it or unsure, 0 = other) and a label. */
    fun language(file: String, text: String, tagged: List<String>, original: String): Pair<Int, String> {
        // only look after the year or resolution, so "The French Dispatch" doesn't count
        val name = " ${file.lowercase()} "
        var at = Regex("[. _(\\[](19|20)\\d\\d[. _)\\]]").find(name)?.range?.first
        val res = Regex("2160p|1080p|720p").find(name)?.range?.first
        if (res != null && (at == null || res < at)) at = res
        val tags = (if (at != null) name.substring(at) else "")
            .replace(Regex("[a-z]+[. _-]?subs?(?![a-z])"), " ")
            .replace(Regex("(?<![a-z])subs?(?![a-z]).*"), " ")
        val extra = " ${tagged.joinToString(" ").lowercase()} "

        val found = languages.filter { l ->
            l.words.any { w ->
                val pattern = Regex("(?<![a-z])$w(?![a-z])")
                pattern.containsMatchIn(tags) || pattern.containsMatchIn(extra)
            } || l.flags.any { text.contains(it) } ||
                // a title written in Cyrillic means a Russian release
                (l.code == "ru" && at != null && name.substring(0, at).any { it in '\u0400'..'\u04FF' })
        }
        val multi = (tags + extra + text.lowercase()).contains("multi") || (tags + extra).contains("dual")
        if (found.isEmpty()) {
            if (multi) return 1 to "Multi audio"
            // untagged releases of English films are nearly always English
            return (if (original == "en") 2 else 1) to ""
        }
        val label = found.take(3).joinToString { it.name } + if (multi) " +" else ""
        val tier = when {
            found.any { it.code == original } -> if (found.size == 1 && !multi) 2 else 1
            multi -> 1
            else -> 0
        }
        return tier to label
    }

    private fun sizeText(bytes: Double, text: String): String =
        if (bytes > 0) "%.1f GB".format(bytes / 1073741824)
        else Regex("[\\d.]+\\s*[GM]B").find(text)?.value ?: ""

    private fun strings(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.optString(it) }

    private fun decode(s: String) = try {
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
    } catch (e: IllegalArgumentException) {
        s
    }

    /** Cached, playable streams from a Stremio add-on reply or AIOStreams search, best first. */
    fun collect(streams: List<JSONObject>, original: String, title: String, screen: Screen): List<Stream> {
        val list = streams.mapIndexedNotNull { i, st ->
            val url = st.optString("url")
            if (!url.startsWith("http")) return@mapIndexedNotNull null
            val text = st.optString("name") + " " + st.optString("description", st.optString("title"))
            val data = st.optJSONObject("streamData")
            val cached = if (data != null) {
                data.optJSONObject("service")?.optBoolean("cached") == true
            } else {
                (text.contains("⚡") || text.contains("TB+")) && !text.contains("⏳")
            }
            if (!cached) return@mapIndexedNotNull null
            val hints = st.optJSONObject("behaviorHints")
            val file = hints?.optString("filename")?.takeIf { it.isNotEmpty() }
                ?: decode(url.substringBefore('?').substringAfterLast('/'))
            val q = quality("$text $file", title)
            if (!q.usable) return@mapIndexedNotNull null
            val (tier, spoken) = language(file, text, strings(st.optJSONArray("languages")), original)
            Stream(
                url = url, file = file,
                label = if (spoken.isEmpty()) q.label else "${q.label}  •  $spoken",
                size = sizeText(hints?.optDouble("videoSize", 0.0) ?: 0.0, text),
                res = q.res, score = rank(q, tier, screen) - i / 1000.0,
            )
        }.sortedByDescending { it.score }
        val count = HashMap<Int, Int>()
        return list.filter { count.merge(it.res, 1, Int::plus)!! <= 10 } // ten per resolution
    }

    private val videoTypes = setOf("mkv", "mp4", "avi", "m4v", "ts", "m2ts", "mov", "webm", "wmv")

    private fun plain(s: String) = s.lowercase().replace(Regex("[\\p{P}\\p{S}\\s]"), "")

    /**
     * Files already in the TorBox library that are this film or episode, best first.
     * The file name decides; an episode file named only "S04E07 …" takes the show's
     * name from its torrent.
     */
    fun fromLibrary(
        reply: JSONObject, name: String, year: String, season: Int?, episode: Int?,
        original: String, screen: Screen, key: String,
    ): List<Stream> {
        val want = plain(name)
        fun matches(title: String) = plain(title).let { it == want || it == want + year }
        val torrents = reply.optJSONArray("data") ?: return emptyList()
        val list = mutableListOf<Stream>()
        for (i in 0 until torrents.length()) {
            val t = torrents.getJSONObject(i)
            val files = t.optJSONArray("files") ?: continue
            if (!t.optBoolean("download_present")) continue
            for (j in 0 until files.length()) {
                val f = files.getJSONObject(j)
                val file = f.optString("short_name").ifEmpty { f.optString("name").substringAfterLast('/') }
                if (file.substringAfterLast('.', "").lowercase() !in videoTypes || "sample" in file.lowercase()) continue
                val right = if (season != null) {
                    val m = Regex("^(.*?)[. _-]*(?<![a-z0-9])s(\\d+)[. _-]?e(\\d+)", RegexOption.IGNORE_CASE).find(file)
                    m != null && m.groupValues[2].toInt() == season && m.groupValues[3].toInt() == episode &&
                        matches(
                            m.groupValues[1].ifEmpty {
                                t.optString("name").split(
                                    Regex("[. _(\\[-]+(s\\d+|season[. _]?\\d+|complete)", RegexOption.IGNORE_CASE),
                                )[0]
                            },
                        )
                } else {
                    val m = Regex("^(.*?)[. _\\-(]+" + (if (year.isEmpty()) "\\d{4}" else year)).find(file)
                    m != null && matches(m.groupValues[1])
                }
                if (!right) continue
                val q = quality(file, name)
                if (!q.usable) continue
                val (tier, spoken) = language(file, "", emptyList(), original)
                list += Stream(
                    url = "https://api.torbox.app/v1/api/torrents/requestdl?token=" +
                        java.net.URLEncoder.encode(key, "UTF-8") +
                        "&torrent_id=${t.getLong("id")}&file_id=${f.getLong("id")}&redirect=true",
                    file = file,
                    label = if (spoken.isEmpty()) q.label else "${q.label}  •  $spoken",
                    size = sizeText(f.optDouble("size", 0.0), ""),
                    res = q.res, score = rank(q, tier, screen),
                )
            }
        }
        val count = HashMap<Int, Int>()
        return list.sortedByDescending { it.score }.filter { count.merge(it.res, 1, Int::plus)!! <= 10 }
    }

    /** The AIOStreams search API, in the same shape as add-on streams. */
    fun fromAioSearch(results: JSONArray): List<JSONObject> = (0 until results.length()).map { i ->
        val r = results.getJSONObject(i)
        val parsed = r.optJSONObject("parsedFile") ?: JSONObject()
        val words = listOf(parsed.optString("resolution"), r.optString("name"), r.optString("description")) +
            strings(parsed.optJSONArray("visualTags"))
        JSONObject()
            .put("url", r.optString("url"))
            .put("name", words.joinToString(" "))
            .put("languages", parsed.optJSONArray("languages") ?: JSONArray())
            .put(
                "behaviorHints",
                JSONObject().put("filename", r.optString("filename")).put("videoSize", r.optDouble("size", 0.0)),
            )
            .put("streamData", JSONObject().put("service", JSONObject().put("cached", r.optBoolean("cached"))))
    }

    /** "stremio://host/.../manifest.json" -> "https://host/..." */
    fun aioBase(manifest: String): String = manifest.trim()
        .replace(Regex("^stremio://"), "https://")
        .removeSuffix("/manifest.json").trimEnd('/')

    /** Server, user and password for the search API, when the manifest URL has them. */
    fun aioLogin(base: String): Triple<String, String, String>? {
        val m = Regex("^(https?://.+?)/stremio/([^/]+)/([^/]+)$").find(base) ?: return null
        val (root, user, password) = m.destructured
        return if (user == "u") null else Triple(root, user, decode(password))
    }

    fun streamId(imdb: String, season: Int?, episode: Int?): String =
        if (season == null) imdb else "$imdb:$season:$episode"

    /** key=value lines, as in mediahub.conf; comments and blank values are skipped. */
    fun parseConf(text: String): Map<String, String> = text.lines()
        .map { it.trim() }
        .filter { !it.startsWith("#") && '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
        .filterValues { it.isNotEmpty() }
}
