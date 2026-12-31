package com.prochak.mediahub

import org.json.JSONObject

/** More Like This in another language: what to ask TMDB and how to order the answers. */
object Similar {
    private const val ANIMATION = 16

    /** Discover queries (path to bonus score) for titles like this one, made in `code`. */
    fun queries(kind: String, info: JSONObject, code: String): List<Pair<String, Int>> {
        val all = ids(info, "genres")
        val animated = ANIMATION in all
        val genres = all - ANIMATION
        val k = info.optJSONObject("keywords")
        val array = k?.optJSONArray("keywords") ?: k?.optJSONArray("results")
        val keywords = (0 until minOf(array?.length() ?: 0, 15)).map { array!!.getJSONObject(it).getInt("id") }

        var base = "/discover/$kind?with_original_language=$code" +
            "&sort_by=popularity.desc&include_adult=false&vote_count.gte=5"
        // animation is matched with animation, and kept out otherwise
        if (!animated) base += "&without_genres=$ANIMATION"
        // TMDB can't mix AND and OR: animation alone, or any of the others
        val any = when {
            animated -> "&with_genres=$ANIMATION"
            genres.isNotEmpty() -> "&with_genres=" + genres.joinToString("%7C")
            else -> ""
        }
        val list = mutableListOf(base + any to 0)
        if (genres.size >= 2) {
            val both = (if (animated) listOf(ANIMATION) else emptyList()) + genres.take(2)
            list += base + "&with_genres=" + both.joinToString("%2C") to 2
        }
        if (keywords.isNotEmpty()) list += base + any + "&with_keywords=" + keywords.joinToString("%7C") to 4
        return list
    }

    fun genreIds(info: JSONObject): Set<Int> = ids(info, "genres").toSet()

    private fun ids(o: JSONObject, key: String): List<Int> {
        val a = o.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).map { a.getJSONObject(it).getInt("id") }
    }

    /** Best matches first: query bonus plus shared genres, popularity breaking ties. */
    fun rank(replies: List<Pair<Int, List<JSONObject>>>, wanted: Set<Int>, self: Int): List<JSONObject> {
        class Found(val item: JSONObject, var score: Double)
        val found = LinkedHashMap<Int, Found>()
        for ((bonus, items) in replies) for (m in items) {
            val id = m.getInt("id")
            if (id == self) continue
            val genres = m.optJSONArray("genre_ids")
            val shared = (0 until (genres?.length() ?: 0)).count { genres!!.getInt(it) in wanted }
            val score = bonus + shared * 1.5
            val f = found[id]
            if (f == null) found[id] = Found(m, score) else if (score > f.score) f.score = score
        }
        return found.values
            .sortedWith(compareByDescending<Found> { it.score }.thenByDescending { it.item.optDouble("popularity", 0.0) })
            .take(40).map { it.item }
    }
}
