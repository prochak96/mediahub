package com.prochak.mediahub

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test

class XRayTest {
    @Test fun castKeepsTheFirstMentionAndJoinsRoles() {
        val episode = JSONArray("""[{"id":1,"name":"A","character":"Guest part"}]""")
        val season = JSONArray("""[{"id":1,"name":"A","character":"Other"},
            {"id":2,"name":"B","roles":[{"character":"One"},{"character":"Two"}]}]""")
        val cast = XRay.cast(episode, null, season)
        assertEquals(listOf("Guest part", "One, Two"), cast.map { it.character })
    }

    @Test fun factsComeFromTheMakingOfSections() {
        val article = "Lead text that is long enough to count but sits in no section at all, so skipped." +
            "\n\n== Plot ==\nThe pilot sets out across the bay to find the missing ferry before dawn breaks." +
            "\n\n== Production ==\nThe harbour scenes were filmed over six weeks in a working fishing port. " +
            "It was cold throughout the whole of the shoot, according to several of the cast." +
            "\n\n=== Sets ===\nThe crew built the ferry deck on a disused slipway near the town centre.\n"
        assertEquals(
            listOf(
                "The harbour scenes were filmed over six weeks in a working fishing port.",
                "The crew built the ferry deck on a disused slipway near the town centre.",
            ),
            XRay.facts(article),
        )
    }
}
