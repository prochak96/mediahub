package com.prochak.mediahub

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryStreamsTest {
    private val reply = JSONObject(
        """{"success":true,"data":[
        {"id":1,"name":"Community.S04.1080p.WEB-DL","download_present":true,"files":[
            {"id":10,"short_name":"S04E07 Economics of Marine Biology.mkv","size":1073741824},
            {"id":11,"short_name":"S04E08.mkv"},
            {"id":12,"short_name":"S04E07.srt"}]},
        {"id":2,"name":"pack","download_present":true,"files":[
            {"id":20,"name":"x/Community.S04E07.2160p.mkv"},
            {"id":21,"short_name":"Other.Show.S04E07.mkv"},
            {"id":22,"short_name":"Alien.1979.1080p.mkv"},
            {"id":23,"short_name":"Aliens.1986.1080p.mkv"}]},
        {"id":3,"name":"gone","download_present":false,"files":[{"id":30,"short_name":"Community.S04E07.mkv"}]}]}""",
    )

    private fun find(name: String, year: String, season: Int?, episode: Int?) =
        Streams.fromLibrary(reply, name, year, season, episode, "en", Screen(false, false), "k")

    @Test fun episodeByFileNameOrTorrentName() {
        assertEquals(
            listOf("Community.S04E07.2160p.mkv", "S04E07 Economics of Marine Biology.mkv"),
            find("Community", "2009", 4, 7).map { it.file },
        )
    }

    @Test fun filmByNameAndYear() {
        val found = find("Alien", "1979", null, null)
        assertEquals(listOf("Alien.1979.1080p.mkv"), found.map { it.file })
        assertEquals(
            "https://api.torbox.app/v1/api/torrents/requestdl?token=k&torrent_id=2&file_id=22&redirect=true",
            found[0].url,
        )
    }
}
