package com.prochak.mediahub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Someone in the film or episode. */
data class Person(val id: Int, val name: String, val character: String, val photo: String?)

/** Cast and facts for what is playing. No face scanning: it lists everyone credited. */
data class XRayInfo(
    val heading: String, val subheading: String, val overview: String, val facts: List<String>,
    val cast: List<Person>, val rating: Double, val date: String, val episodeName: String,
)

data class Bio(val name: String, val born: String, val text: String, val photo: String?, val known: List<Pair<Title, String>>)

data class Trivia(val facts: List<String>, val source: String?)

object XRay {
    private fun objects(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }

    private fun text(o: JSONObject, key: String) = if (o.isNull(key)) "" else o.optString(key)

    /** Everyone in the lists, first mention only, so put the most specific list first. */
    fun cast(vararg lists: JSONArray?): List<Person> = lists.flatMap { objects(it) }
        .distinctBy { it.getInt("id") }
        .map { p ->
            val character = text(p, "character").ifEmpty {
                objects(p.optJSONArray("roles")).map { text(it, "character") }.filter { it.isNotEmpty() }.joinToString(", ")
            }
            Person(p.getInt("id"), text(p, "name"), character, text(p, "profile_path").ifEmpty { null })
        }
        .take(40)

    private fun jobs(crew: JSONArray?): List<String> = listOf("Director", "Writer", "Screenplay", "Original Music Composer")
        .mapNotNull { job ->
            val names = objects(crew).filter { text(it, "job") == job }.map { text(it, "name") }.distinct().take(3)
            if (names.isEmpty()) null else "${if (job == "Original Music Composer") "Music" else job}: ${names.joinToString(", ")}"
        }

    private fun names(o: JSONObject, key: String) = objects(o.optJSONArray(key)).joinToString(", ") { text(it, "name") }

    private fun fact(label: String, value: String) = if (value.isEmpty()) null else "$label: $value"

    private fun money(o: JSONObject, key: String) =
        if (o.optLong(key) > 0) "$" + "%,d".format(java.util.Locale.US, o.optLong(key)) else ""

    fun load(context: Context, tv: Boolean, title: Int, season: Int, episode: Int): XRayInfo {
        val id = Api.tmdbId(tv, title)
        if (!tv) {
            val m = Api.tmdb(context, "/movie/$id?append_to_response=credits")
            val credits = m.optJSONObject("credits")
            val date = text(m, "release_date")
            val facts = listOfNotNull(
                fact("Released", date),
                fact("Runtime", m.optInt("runtime").takeIf { it > 0 }?.let { "$it min" } ?: ""),
                fact("Genres", names(m, "genres")),
            ) + jobs(credits?.optJSONArray("crew")) + listOfNotNull(
                fact("Tagline", text(m, "tagline")),
                fact("Budget", money(m, "budget")),
                fact("Box office", money(m, "revenue")),
            )
            return XRayInfo(
                text(m, "title"), date.take(4), text(m, "overview"), facts,
                cast(credits?.optJSONArray("cast")), m.optDouble("vote_average", 0.0), date, "",
            )
        }
        val show = Api.tmdb(context, "/tv/$id")
        val base = "/tv/$id/season/$season"
        val ep = Api.tmdb(context, "$base/episode/$episode")
        val here = Api.tmdb(context, "$base/episode/$episode/credits")
        val whole = Api.tmdb(context, "$base/credits")
        val date = text(ep, "air_date")
        val name = text(ep, "name")
        val facts = listOfNotNull(
            fact("Aired", date), fact("Genres", names(show, "genres")), fact("Network", names(show, "networks")),
        ) + jobs(ep.optJSONArray("crew"))
        return XRayInfo(
            text(show, "name"), "S$season E$episode  ·  $name", text(ep, "overview"), facts,
            cast(here.optJSONArray("cast"), here.optJSONArray("guest_stars"), whole.optJSONArray("cast")),
            ep.optDouble("vote_average", 0.0), date, name,
        )
    }

    fun bio(context: Context, id: Int): Bio {
        val p = Api.tmdb(context, "/person/$id?append_to_response=combined_credits")
        val known = objects(p.optJSONObject("combined_credits")?.optJSONArray("cast"))
            .filter { text(it, "media_type") == "movie" || text(it, "media_type") == "tv" }
            .sortedByDescending { it.optInt("vote_count") }
            .distinctBy { text(it, "media_type") + it.getInt("id") }
            .take(8)
            .map { Api.title(it, text(it, "media_type")) to text(it, "character") }
        val born = listOf(text(p, "birthday"), text(p, "place_of_birth")).filter { it.isNotEmpty() }.joinToString("  ·  ")
        val bio = text(p, "biography")
        return Bio(
            text(p, "name"), born, if (bio.length > 600) bio.take(600).substringBeforeLast(' ') + "…" else bio,
            text(p, "profile_path").ifEmpty { null }, known,
        )
    }

    private val heading = Regex("\n(={2,}) *(.+?) *\\1\n")
    private val wanted = Regex("production|filming|casting|development|writing|effects|music|design|legacy", RegexOption.IGNORE_CASE)
    private val sentenceEnd = Regex("(?<=[.!?][\"”])\\s+|(?<=[a-z0-9)][.!?])\\s+(?=[A-Z])")
    private val pronoun = Regex("^(He|She|It|They|This|These)\\b")

    /** Sentences from the sections of a Wikipedia article about how it was made. */
    fun facts(article: String, limit: Int = 15): List<String> {
        val headings = heading.findAll(article).toList()
        val found = mutableListOf<String>()
        var keep = false
        headings.forEachIndexed { i, h ->
            val (level, name) = h.destructured
            val end = headings.getOrNull(i + 1)?.range?.first ?: article.length
            if (level == "==") keep = wanted.containsMatchIn(name)
            if (keep || wanted.containsMatchIn(name)) {
                val body = article.substring(minOf(h.range.last + 1, end), end).replace("\n", " ")
                found += body.split(sentenceEnd).map { it.trim() }
                    .filter { it.length in 60..300 && !pronoun.containsMatchIn(it) }
            }
        }
        if (found.size <= limit) return found
        // spread the picks across the sections
        val step = found.size / limit
        return found.filterIndexed { i, _ -> i % step == 0 }.take(limit)
    }

    private fun letters(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** The article whose name is exactly `title`, mentioning `mention` if given. */
    private fun article(query: String, title: String, mention: String?): Trivia? {
        fun wiki(params: String) = Api.get("https://en.wikipedia.org/w/api.php?format=json&formatversion=2&$params", timeout = 15_000)
        val hits = wiki("action=query&list=search&srlimit=5&srsearch=" + Api.encode(query))
            .optJSONObject("query")?.optJSONArray("search")
        for (hit in objects(hits)) {
            val name = text(hit, "title")
            if (letters(name.replace(Regex(" \\(.*\\)$"), "")) != letters(title)) continue
            val page = wiki("action=query&prop=extracts&explaintext=1&titles=" + Api.encode(name))
                .optJSONObject("query")?.optJSONArray("pages")?.optJSONObject(0) ?: continue
            val body = text(page, "extract")
            if (mention != null && !body.contains(mention, ignoreCase = true)) continue
            val found = facts(body)
            if (found.isNotEmpty()) return Trivia(found, name)
        }
        return null
    }

    /** About the episode if it has its own article, otherwise about the show or film. */
    fun trivia(info: XRayInfo, tv: Boolean): Trivia {
        val name = info.heading
        val found = if (!tv) {
            article("$name ${info.date.take(4)} film", name, null)
        } else {
            info.episodeName.takeIf { it.isNotEmpty() }?.let { article("\"$it\" $name", it, name) }
                ?: article("$name TV series", name, null)
        }
        return found ?: Trivia(emptyList(), null)
    }
}
