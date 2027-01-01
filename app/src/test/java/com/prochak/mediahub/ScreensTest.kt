package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.FrameLayout
import java.io.File
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val TV = "w960dp-h540dp-land-television-xhdpi"
private const val PHONE = "w411dp-h891dp-port-xhdpi"

/** Draws each screen with made-up titles, to app/build/screenshots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ScreensTest {
    private val names = listOf("The Long Night", "Harbour Lights", "Second Orbit", "Paper Kingdom",
        "Northbound", "The Quiet Year", "Glass Harvest", "Last Signal", "Summer of Foxes", "Iron Coast")

    private fun results(tv: Boolean) = names.mapIndexed { i, n ->
        """{"id":${i + 1},"media_type":"${if (tv) "tv" else "movie"}","${if (tv) "name" else "title"}":"$n",
        "${if (tv) "first_air_date" else "release_date"}":"20${12 + i}-03-01","vote_average":${6.1 + i * 0.3},
        "poster_path":"/p$i.jpg","backdrop_path":"/b$i.jpg","original_language":"en",
        "overview":"When the last ferry fails to return, a harbour pilot has one night to find out what the town has been keeping from her, and who is prepared to pay to keep it that way."}"""
    }.joinToString(",", "[", "]")

    private val people = """[{"id":1,"name":"Ada Moreno","character":"Nell Ashby","profile_path":"/c1.jpg"},
        {"id":2,"name":"Jonas Reed","character":"Harbourmaster Cole","profile_path":"/c2.jpg"},
        {"id":3,"name":"Mei Tan","character":"Dr. Lin","profile_path":"/c3.jpg"},
        {"id":4,"name":"Sam Okafor","character":"Ferry captain","profile_path":"/c4.jpg"}]"""

    private val article = "Intro.\\n\\n== Production ==\\nThe harbour scenes were filmed over six weeks in a working fishing port. The crew built the ferry deck on a disused slipway near the town."

    private fun reply(url: String): String? = when {
        "wikipedia" in url && "list=search" in url -> """{"query":{"search":[{"title":"Harbour Lights (film)"}]}}"""
        "wikipedia" in url -> """{"query":{"pages":[{"extract":"$article"}]}}"""
        "/person/" in url -> """{"name":"Ada Moreno","birthday":"1990-04-02","place_of_birth":"Lisbon, Portugal",
            "biography":"Ada Moreno is an actor known for quiet, watchful roles on stage and screen.","profile_path":"/c1.jpg",
            "combined_credits":{"cast":[{"id":7,"media_type":"movie","title":"Northbound","release_date":"2018-01-01","character":"Rae","vote_count":900}]}}"""
        "/movie/" in url && "credits" in url -> """{"id":2,"title":"Harbour Lights","release_date":"2019-03-01","runtime":128,
            "vote_average":7.9,"overview":"A harbour town keeps a secret.","genres":[{"name":"Drama"},{"name":"Mystery"}],
            "credits":{"cast":$people,"crew":[{"job":"Director","name":"Iris Vale"}]}}"""
        "torrentio" in url && many -> """{"streams":[${(1..14).joinToString(",") {
            """{"url":"https://x.test/$it.mkv","name":"[TB+] Torrentio 1080p","title":"Harbour.Lights.2019.1080p.$it.mkv 💾 $it GB"}"""
        }}]}"""
        "torrentio" in url -> """{"streams":[
            {"url":"https://x.test/a.mkv","name":"[TB+] Torrentio 4k DV HDR","title":"Harbour.Lights.2019.2160p.DV.HDR10+.WEB-DL-GRP.mkv 💾 22.4 GB"},
            {"url":"https://x.test/b.mkv","name":"[TB+] Torrentio 4k","title":"Harbour.Lights.2019.2160p.HDR.BluRay.ITA.ENG-OTHER.mkv 💾 18.1 GB"},
            {"url":"https://x.test/c.mkv","name":"[TB+] Torrentio 1080p","title":"Harbour.Lights.2019.1080p.WEB-DL-GRP.mkv 💾 4.2 GB"}]}"""
        "api.torbox.app" in url -> """{"success":true,"data":[{"id":5,"name":"Harbour Lights","download_present":true,"files":[
            {"id":1,"short_name":"Harbour.Lights.2019.2160p.HDR.BluRay-OWN.mkv","size":19000000000},
            {"id":2,"short_name":"Harbour.Lights.2019.1080p.WEB-DL-OWN.mkv","size":4000000000}]}]}"""
        "aio" in url && early -> """{"streams":[{"name":"📅 Digital Release Filter",
            "description":"⚠️ \"Harbour Lights\" no digital release yet (45d since theatrical)"}]}"""
        "aio" in url -> """{"streams":[]}"""
        "mdblist" in url -> """{"ratings":[{"source":"imdb","value":8.3},{"source":"tomatoes","value":91}]}"""
        "omdbapi" in url -> """{"Response":"True","Episodes":[{"Episode":"1","imdbRating":"8.8"},{"Episode":"2","imdbRating":"9.1"}]}"""
        "themoviedb" in url && blocked -> throw java.io.IOException("Network error (UnknownHostException)")
        "cinemeta" in url && "/catalog/" in url -> """{"metas":[${(1..8).joinToString(",") {
            """{"id":"tt000000$it","name":"${if (it == 1) "Harbour Lights" else "Catalogue $it"}","releaseInfo":"2019",
            "poster":"https://images.test/$it.jpg","imdbRating":"7.$it"}"""
        }}]}"""
        "cinemeta" in url && blocked -> """{"meta":{"id":"tt0000001","name":"Harbour Lights","releaseInfo":"2019–","imdbRating":"8.0",
            "runtime":"48 min","genres":["Drama"],"cast":["Ada Moreno"],"description":"A harbour town keeps a secret.",
            "videos":[${(1..6).joinToString(",") {
                """{"season":1,"episode":$it,"name":"${names[it]}","released":"2021-0$it-01T00:00:00.000Z","rating":"8.$it",
                "thumbnail":"https://images.test/s$it.jpg","overview":"A message arrives from the mainland."}"""
            }}]}}"""
        "cinemeta" in url -> """{"meta":{"imdbRating":"8.0","videos":[]}}"""
        "theintrodb" in url -> "{}"
        "external_ids" in url -> """{"imdb_id":"tt1"}"""
        "/season/" in url -> """{"episodes":[${(1..6).joinToString(",") {
            """{"episode_number":$it,"name":"${names[it]}","air_date":"2021-0$it-01","vote_average":7.4,"runtime":48,
            "still_path":"/s$it.jpg","overview":"A message arrives from the mainland and the crew must choose who to trust."}"""
        }}]}"""
        "credits" in url -> """{"id":1,"name":"Harbour Lights","title":"Harbour Lights","runtime":128,"episode_run_time":[48],
            "genres":[{"name":"Drama"},{"name":"Mystery"}],"credits":{"cast":[{"name":"Ada Moreno"},{"name":"Jonas Reed"},{"name":"Mei Tan"}]}}"""
        Regex("/tv/\\d+\\?").containsMatchIn(url) -> """{"seasons":[{"season_number":1,"name":"Season 1","episode_count":6},{"season_number":2,"name":"Season 2","episode_count":6}]}"""
        "/tv" in url -> """{"results":${results(true)}}"""
        else -> """{"results":${results(false)}}"""
    }

    private fun picture(key: String): Bitmap {
        val wide = key.startsWith("w1280") || key.startsWith("w500")
        val bitmap = Bitmap.createBitmap(if (wide) 640 else 200, if (wide) 360 else 300, Bitmap.Config.ARGB_8888)
        val hue = (key.hashCode() and 0xffff) % 360f
        val paint = Paint()
        paint.shader = LinearGradient(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(),
            Color.HSVToColor(floatArrayOf(hue, 0.55f, 0.75f)), Color.HSVToColor(floatArrayOf((hue + 60) % 360, 0.6f, 0.25f)),
            Shader.TileMode.CLAMP)
        Canvas(bitmap).drawPaint(paint)
        return bitmap
    }

    @Before fun setUp() {
        Api.reset()
        Api.fake = ::reply
        Ui.fakeImage = ::picture
        val app = RuntimeEnvironment.getApplication()
        Settings.set(app, "tmdb_api_key", "0123456789012345678901234567890x")
        Settings.set(app, "torbox_key", "k")
        Settings.set(app, "aiostreams", "https://aio.test/manifest.json")
        Settings.set(app, "mdblist_api_key", "k")
        val title = Title(2, true, "Harbour Lights", "2019", 7.9, "/p1.jpg", "en", "/b1.jpg", "A harbour town keeps a secret.")
        Library.save(app, Watched(title, 1, 2, "Second Orbit", 900_000, 2_800_000))
        Library.save(app, Watched(title.copy(id = 4, tv = false, name = "Paper Kingdom", backdrop = "/b4.jpg"), -1, -1, "", 3_000_000, 7_000_000))
    }

    private fun settle() {
        repeat(40) {
            Thread.sleep(50)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
        }
    }

    private fun save(activity: Activity, name: String) {
        val view = activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val folder = File("build/screenshots").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun shoot(screen: Class<out Activity>, name: String, intent: Intent.() -> Unit = {},
                      then: (Activity) -> Unit = {}) {
        for ((device, qualifiers) in listOf("tv" to TV, "phone" to PHONE)) {
            RuntimeEnvironment.setQualifiers(qualifiers)
            val start = Intent(RuntimeEnvironment.getApplication(), screen).apply(intent)
            val controller = Robolectric.buildActivity(screen, start).setup()
            settle()
            then(controller.get())
            settle()
            save(controller.get(), "$name-$device")
            controller.pause().stop().destroy()
        }
    }

    private val film = Title(2, false, "Harbour Lights", "2019", 7.9, "/p1.jpg", "en", "/b1.jpg",
        "When the last ferry fails to return, a harbour pilot has one night to find out what the town has been keeping from her.")

    private var blocked = false

    @Test fun homeWithoutTmdb() {
        blocked = true
        shoot(MainActivity::class.java, "8-home-no-tmdb")
    }

    @Test fun searchWithoutTmdb() {
        blocked = true
        shoot(MainActivity::class.java, "8-search-no-tmdb", then = {
            it.findViewById<android.widget.EditText>(1).setText("harbour")
        })
    }

    @Test fun tvSearchIsSelectableWithoutTmdbOrHomeRows() {
        RuntimeEnvironment.setQualifiers(TV)
        Settings.set(RuntimeEnvironment.getApplication(), "tmdb_api_key", "")
        val original = Api.fake
        Api.fake = { url ->
            if ("cinemeta" in url && "/catalog/" in url && "search=" !in url)
                throw java.io.IOException("Catalogue blocked")
            original?.invoke(url)
        }
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val input = activity.findViewById<android.widget.EditText>(1)
            org.junit.Assert.assertTrue(input.isEnabled && input.isFocusable)
            org.junit.Assert.assertTrue(input.requestFocus())
            input.setText("harbour")
            settle()
            org.junit.Assert.assertTrue(input.hasFocus())
            fun visibleText(v: View): Boolean {
                if (v.visibility != View.VISIBLE) return false
                if (v is android.widget.TextView && v.text.toString() == "Catalogue 2") return true
                return v is ViewGroup && (0 until v.childCount).any { visibleText(v.getChildAt(it)) }
            }
            org.junit.Assert.assertTrue(visibleText(activity.window.decorView))
        } finally {
            controller.pause().stop().destroy()
            Api.fake = original
        }
    }

    @Test fun showWithoutTmdb() {
        blocked = true
        shoot(DetailsActivity::class.java, "8-show-no-tmdb", { putTitle(film.copy(id = -1, tv = true)) })
    }

    @Test fun home() = shoot(MainActivity::class.java, "1-home")

    /** Rows scrolled part of the way must not cover what is above them. */
    @Test fun homeScrolled() = shoot(MainActivity::class.java, "1-home-scrolled", then = ::scroll)

    @Test fun streamsScrolled() {
        many = true
        shoot(StreamsActivity::class.java, "5-streams-scrolled", { putTitle(film) }, ::scroll)
    }

    private var many = false

    private fun scroll(activity: Activity) {
        fun find(view: View): ScrollView? = view as? ScrollView
            ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) } }
        find(activity.window.decorView)!!.scrollBy(0, (260 * activity.resources.displayMetrics.density).toInt())
    }

    @Test fun search() = shoot(MainActivity::class.java, "2-search", then = {
        it.findViewById<android.widget.EditText>(1).setText("har")
    })

    /** The box stays put, and recent searches appear under it. */
    @Test fun searchBox() {
        Settings.addSearch(RuntimeEnvironment.getApplication(), "harbour")
        shoot(MainActivity::class.java, "2-search-recent", then = {
            it.findViewById<android.widget.EditText>(1).apply { isFocusableInTouchMode = true; requestFocus() }
        })
    }

    @Test fun pastedStreamLinkUsesTheMainSearchField() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            val link = "https://media.test/video.mkv?token=private"
            val input = activity.findViewById<android.widget.EditText>(1)
            input.setText(link)
            input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
            val launched = shadowOf(activity).nextStartedActivity
            org.junit.Assert.assertEquals(PlayerActivity::class.java.name, launched.component?.className)
            org.junit.Assert.assertEquals(link, launched.dataString)
            org.junit.Assert.assertTrue(RecentLinks.all(activity).contains(link))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test fun notOutYet() {
        early = true
        shoot(StreamsActivity::class.java, "5-streams-not-out", { putTitle(film.copy(year = "2026")) })
    }

    private var early = false

    @Test fun libraryTab() = shoot(StreamsActivity::class.java, "5-streams-library", { putTitle(film) }, { activity ->
        fun find(view: View): android.widget.TextView? =
            (view as? android.widget.TextView)?.takeIf { it.text.startsWith("TorBox library") || it.text.startsWith("Library") }
                ?: (view as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
        find(activity.window.decorView)!!.performClick()
    })

    @Test fun filmDetails() = shoot(DetailsActivity::class.java, "3-film", { putTitle(film) })

    @Test fun showDetails() = shoot(DetailsActivity::class.java, "4-show", { putTitle(film.copy(tv = true)) })

    @Test fun streams() = shoot(StreamsActivity::class.java, "5-streams", { putTitle(film) })

    @Test fun settings() = shoot(SettingsActivity::class.java, "6-settings")

    @Test fun similar() = shoot(SimilarActivity::class.java, "7-similar", { putTitle(film) })

    @Test fun xray() {
        for ((device, qualifiers) in listOf("tv" to TV, "phone" to PHONE)) {
            RuntimeEnvironment.setQualifiers(qualifiers)
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            val activity = controller.get()
            val panel = XRayPanel(activity) {}
            activity.setContentView(FrameLayout(activity).apply {
                setBackgroundColor(0xFF2A3040.toInt())
                val width = if (device == "phone") -1 else (380 * resources.displayMetrics.density).toInt()
                addView(panel, FrameLayout.LayoutParams(width, -1, android.view.Gravity.END))
            })
            panel.open(false, 2, -1, -1)
            settle()
            save(activity, "10-xray-cast-$device")
            panel.show(1)
            settle()
            save(activity, "11-xray-trivia-$device")
            panel.show(2)
            settle()
            save(activity, "12-xray-info-$device")
            controller.pause().stop().destroy()
        }
    }

    /** The panel open over the player: the controls must fit in what is left. */
    @Test fun xrayDocked() {
        for ((device, qualifiers) in listOf("tv" to TV, "phone" to "w891dp-h411dp-land-xhdpi", "upright" to PHONE)) {
            RuntimeEnvironment.setQualifiers(qualifiers)
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            val activity = controller.get()
            val root = FrameLayout(activity).apply { setBackgroundColor(Color.BLACK) }
            val stage = FrameLayout(activity).apply { setBackgroundColor(0xFF2A3040.toInt()) }
            val controls = PlayerControls(activity, nothing)
            val panel = XRayPanel(activity) {}
            stage.addView(controls)
            root.addView(stage)
            root.addView(panel)
            activity.setContentView(root)
            panel.open(false, 2, -1, -1)
            val size = activity.resources.displayMetrics
            panel.dock(stage, size.widthPixels, size.heightPixels)
            controls.names("Harbour Lights", "2019", episode = false, known = true)
            controls.show()
            controls.update(900_000, 2_800_000, 1_200_000, isPlaying = true, buffering = false, segments = emptyList())
            settle()
            save(activity, "14-xray-docked-$device")
            controller.pause().stop().destroy()
        }
    }

    @Test fun nextEpisodeCard() {
        for ((device, qualifiers) in listOf("tv" to TV, "phone" to "w891dp-h411dp-land-xhdpi")) {
            RuntimeEnvironment.setQualifiers(qualifiers)
            val start = Intent(RuntimeEnvironment.getApplication(), Activity::class.java)
                .putTitle(film.copy(tv = true)).putExtra("season", 1).putExtra("episode", 2)
                .setData(android.net.Uri.parse("https://x.test/a.mkv"))
            val controller = Robolectric.buildActivity(Activity::class.java, start).setup()
            val activity = controller.get()
            val root = FrameLayout(activity).apply { setBackgroundColor(0xFF2A3040.toInt()) }
            val view = androidx.media3.ui.PlayerView(activity).apply { useController = false }
            val controls = PlayerControls(activity, nothing)
            root.addView(controls)
            activity.setContentView(root)
            val extras = PlayerExtras(activity, view, root, controls, {}) {}
            extras.nextNow()
            settle()
            save(activity, "13-next-episode-$device")
            controller.pause().stop().destroy()
        }
    }

    private val nothing = object : PlayerActions {
        override fun playPause() = Unit
        override fun seekTo(position: Long) = Unit
        override fun seekBy(amount: Long) = Unit
        override fun audio() = Unit
        override fun subtitles() = Unit
        override fun speed() = Unit
        override fun picture() = Unit
        override fun nextEpisode() = Unit
        override fun similar() = Unit
        override fun xray() = Unit
        override fun info() = Unit
        override fun back() = Unit
        override fun fullscreen() = Unit
        override fun visibility(visible: Boolean) = Unit
    }

    @Test fun playerControls() {
        for ((device, qualifiers) in listOf("tv" to TV, "phone" to "w891dp-h411dp-land-xhdpi")) {
            RuntimeEnvironment.setQualifiers(qualifiers)
            val controller = Robolectric.buildActivity(Activity::class.java).setup()
            val activity = controller.get()
            val controls = PlayerControls(activity, nothing)
            activity.setContentView(FrameLayout(activity).apply {
                setBackgroundColor(0xFF2A3040.toInt())
                addView(controls)
            })
            controls.names("Harbour Lights", "S01E02 · Second Orbit", episode = true, known = true)
            controls.show()
            controls.update(900_000, 2_800_000, 1_200_000, isPlaying = true, buffering = false,
                segments = listOf(Segment("intro", 60_000, 150_000), Segment("credits", 2_650_000, null)))
            settle()
            save(activity, "8-player-$device")
            controls.choose("Subtitles", listOf("Off", "English", "English · SDH", "French"), 1) {}
            shadowOf(Looper.getMainLooper()).idle()
            save(activity, "9-player-list-$device")
        }
    }
}
