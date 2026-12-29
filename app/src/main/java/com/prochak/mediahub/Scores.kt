package com.prochak.mediahub

import org.json.JSONObject

/** Rating replies and labels. Scores are out of 10, Rotten Tomatoes a percentage. */
data class Scores(val imdb: Double? = null, val rt: Int? = null) {
    /** IMDb (or TMDB's score when there is none), then Rotten Tomatoes. */
    fun label(tmdb: Double): String = listOfNotNull(
        rating(imdb, tmdb),
        rt?.let { "RT $it%" },
    ).joinToString("   ")

    companion object {
        fun rating(imdb: Double?, tmdb: Double): String? = when {
            imdb != null -> "IMDb ★ %.1f".format(imdb)
            tmdb > 0 -> "TMDB ★ %.1f".format(tmdb)
            else -> null
        }

        private fun positive(o: JSONObject, key: String): Double? =
            o.optString(key).toDoubleOrNull()?.takeIf { it > 0 }

        fun fromMdblist(reply: JSONObject): Scores {
            var scores = Scores()
            val list = reply.optJSONArray("ratings") ?: return scores
            for (i in 0 until list.length()) {
                val r = list.getJSONObject(i)
                val value = r.optString("value").toDoubleOrNull() ?: continue
                when (r.optString("source")) {
                    "imdb" -> if (value > 0) scores = scores.copy(imdb = value)
                    "tomatoes" -> scores = scores.copy(rt = value.toInt())
                }
            }
            return scores
        }

        fun fromCinemeta(reply: JSONObject): Double? =
            reply.optJSONObject("meta")?.let { positive(it, "imdbRating") }

        /** Episode number to rating for one season, from Cinemeta's list of a whole show. */
        fun cinemetaEpisodes(reply: JSONObject, season: Int): Map<Int, Double> {
            val videos = reply.optJSONObject("meta")?.optJSONArray("videos") ?: return emptyMap()
            val found = HashMap<Int, Double>()
            for (i in 0 until videos.length()) {
                val v = videos.getJSONObject(i)
                if (v.optInt("season", -1) != season) continue
                val number = v.optInt("episode", v.optInt("number", -1))
                if (number >= 0) positive(v, "rating")?.let { found[number] = it }
            }
            return found
        }

        /** Episode number to rating, from one OMDb season reply. */
        fun omdbEpisodes(reply: JSONObject): Map<Int, Double> {
            val list = reply.optJSONArray("Episodes") ?: return emptyMap()
            val found = HashMap<Int, Double>()
            for (i in 0 until list.length()) {
                val e = list.getJSONObject(i)
                val number = e.optString("Episode").toIntOrNull() ?: continue
                positive(e, "imdbRating")?.let { found[number] = it }
            }
            return found
        }
    }
}
