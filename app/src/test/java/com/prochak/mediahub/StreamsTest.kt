package com.prochak.mediahub

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamsTest {
    private val tv = Screen(hdr = true, dolbyVision = true)

    private fun stream(file: String, name: String = "[TB+] Torrentio") = JSONObject()
        .put("url", "https://example.test/$file").put("name", name)

    @Test fun readsQuality() {
        val q = Streams.quality("Film.2020.2160p.UHD.DV.HDR10+.mkv", "Film")
        assertEquals("4K · DV · HDR10+", q.label)
        assertTrue(q.usable)
        assertFalse(Streams.quality("Film.2020.HDCAM.mkv", "Film").usable)
        assertTrue(Streams.quality("Cam.2018.1080p.WEB.mkv", "Cam").usable)
        assertTrue(Streams.quality("Show.S01E01.1080p.ts", "Show").usable)
    }

    @Test fun highestResolutionFirstWhateverTheLanguage() {
        val list = Streams.collect(
            listOf(
                stream("Film.2020.480p.ENG.mkv"), stream("Film.2020.720p.ENG.mkv"),
                stream("Film.2020.2160p.FRENCH.mkv"), stream("Film.2020.1080p.ENG.mkv"),
            ),
            "en", "Film", Screen(hdr = false, dolbyVision = false),
        )
        assertEquals(listOf(2160, 1080, 720, 480), list.map { it.res })
    }

    @Test fun originalLanguageFirstWithinAResolution() {
        val list = Streams.collect(
            listOf(stream("Film.2020.1080p.ITA.mkv"), stream("Film.2020.1080p.ENG.mkv")), "en", "Film", tv,
        )
        assertTrue(list.first().file.contains("ENG"))
    }

    @Test fun keepsOnlyCachedAndTenPerResolution() {
        val many = (1..15).map { stream("Film.2020.1080p.$it.mkv") }
        val uncached = stream("Film.2020.2160p.mkv", "[TB download] Torrentio")
        val list = Streams.collect(many + uncached, "en", "Film", tv)
        assertEquals(10, list.size)
    }

    @Test fun readsAioSearchResults() {
        val results = JSONArray().put(
            JSONObject().put("url", "https://example.test/x").put("filename", "Film.2020.1080p.mkv")
                .put("size", 2147483648.0).put("cached", true),
        )
        val list = Streams.collect(Streams.fromAioSearch(results), "en", "Film", tv)
        assertEquals("2.0 GB", list.single().size)
    }

    @Test fun parsesAioManifest() {
        val base = Streams.aioBase(" stremio://host.test/stremio/uuid/pa%3Dss/manifest.json ")
        assertEquals(Triple("https://host.test", "uuid", "pa=ss"), Streams.aioLogin(base))
        assertNull(Streams.aioLogin("https://host.test"))
    }

    @Test fun usesTheChosenEpisode() {
        assertEquals("tt1:3:5", Streams.streamId("tt1", 3, 5))
        assertEquals("tt1", Streams.streamId("tt1", null, null))
    }

    @Test fun readsConf() {
        val conf = Streams.parseConf("# note\ntorbox_key=abc\naiostreams=\nkey_up_next=N\n")
        assertEquals("abc", conf["torbox_key"])
        assertNull(conf["aiostreams"])
    }
}
