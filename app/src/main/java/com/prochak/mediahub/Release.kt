package com.prochak.mediahub

import java.time.LocalDate
import org.json.JSONObject

/**
 * Whether a film or episode has had a digital release. Before then, anything
 * listed is most likely a cam recording or a fake.
 */
object Release {
    private const val NOTICE = "Digital Release Filter"

    /** AIOStreams' own notice among its streams, as the reason it gives; null if there is none. */
    fun notice(streams: List<JSONObject>): String? = streams.firstOrNull {
        NOTICE in it.optString("name") || NOTICE in it.optString("title")
    }?.let { s ->
        s.optString("description").lineSequence().firstOrNull().orEmpty()
            .trimStart('⚠', '\uFE0F', ' ').ifEmpty { "No digital release yet" }
    }

    /** Films older than last year always have one, so they need not wait to be checked. */
    fun recent(year: String, today: LocalDate = LocalDate.now()): Boolean =
        (year.toIntOrNull() ?: today.year) >= today.year - 1

    /**
     * The same rules as the AIOStreams filter, from TMDB's release dates, for when
     * AIOStreams can't say. The reason if a film isn't out digitally, else null.
     */
    fun fromDates(reply: JSONObject, today: LocalDate = LocalDate.now()): String? {
        val dates = mutableListOf<Pair<Int, LocalDate>>()
        val countries = reply.optJSONArray("results") ?: return null
        for (i in 0 until countries.length()) {
            val list = countries.getJSONObject(i).optJSONArray("release_dates") ?: continue
            for (j in 0 until list.length()) {
                val o = list.getJSONObject(j)
                val date = runCatching { LocalDate.parse(o.optString("release_date").take(10)) }.getOrNull() ?: continue
                dates += o.optInt("type") to date
            }
        }
        val first = dates.minOfOrNull { it.second } ?: return null
        if (first.isAfter(today)) return "Not released yet: due $first"
        if (first.isBefore(today.minusDays(365))) return null
        // 4 digital, 5 physical, 6 TV
        val home = dates.filter { it.first in 4..6 }.map { it.second }
        if (home.any { !it.isAfter(today) }) return null
        return home.minOrNull()?.let { "No digital release yet: due $it" } ?: "No digital release yet"
    }
}
