package com.prochak.mediahub

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/** Keys can be typed one by one, or filled by pasting the whole mediahub.conf. */
class SettingsActivity : Activity() {
    private val fields = HashMap<String, EditText>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.page(this, "Settings")
        val width = if (Ui.wide(this)) Ui.dp(this, 640) else -1
        fun add(view: android.view.View, top: Int) = page.addView(view, LinearLayout.LayoutParams(width, -2).apply {
            topMargin = Ui.dp(this@SettingsActivity, top)
        })
        fun heading(text: String) = add(Ui.text(this, text, 17f, Ui.ACCENT, bold = true), 24)

        heading("Playback")
        val options = mapOf(
            "skipsegments" to "Skip buttons",
            "autoskip" to "Skip intro and recap automatically",
            "autonext" to "Play the next episode automatically",
            "subtitles" to "Download subtitles when a file has none",
            "releasefilter" to "Hide links until there is a digital release",
        )
        for ((key, label) in options) {
            val row = Ui.line(this)
            row.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14))
            row.background = Ui.states(Ui.shape(this, Ui.SURFACE_2, 12, -1), Ui.shape(this, Ui.SURFACE, 12))
            row.addView(Ui.text(this, label, 15f), LinearLayout.LayoutParams(0, -2, 1f))
            val state: TextView = Ui.chip(this, "")
            fun draw() {
                val on = Settings.on(this, key)
                state.text = if (on) "On" else "Off"
                state.setTextColor(if (on) Ui.INK else Ui.DIM)
                state.background = Ui.shape(this, if (on) Ui.ACCENT else Ui.SURFACE_2, 6)
            }
            draw()
            row.addView(state)
            row.isFocusable = true
            row.isClickable = true
            row.setOnClickListener {
                Settings.set(this, key, if (Settings.on(this, key)) "no" else "yes")
                draw()
            }
            add(row, 8)
        }

        heading("Search")
        run {
            val key = "ai_search"
            val row = Ui.line(this)
            row.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14))
            row.background = Ui.states(Ui.shape(this, Ui.SURFACE_2, 12, -1), Ui.shape(this, Ui.SURFACE, 12))
            row.addView(Ui.text(this, "AI-powered plot and semantic search", 15f), LinearLayout.LayoutParams(0, -2, 1f))
            val state = Ui.chip(this, "")
            fun draw() {
                val enabled = Settings.on(this, key)
                state.text = if (enabled) "On" else "Off"
                state.setTextColor(if (enabled) Ui.INK else Ui.DIM)
                state.background = Ui.shape(this, if (enabled) Ui.ACCENT else Ui.SURFACE_2, 6)
            }
            draw()
            row.addView(state)
            row.isFocusable = true
            row.isClickable = true
            row.setOnClickListener {
                Settings.set(this, key, if (Settings.on(this, key)) "no" else "yes")
                draw()
            }
            add(row, 8)
        }
        add(Ui.text(this, "When off, search uses normal title matching only. When on, the configured Worker adds plot, theme and cast discovery.", 13f, Ui.DIM), 8)

        heading("AI search")
        add(Ui.text(this, "Optional Cloudflare Worker URL. The Worker keeps Groq/OpenRouter keys off the device.", 13f, Ui.DIM), 8)
        val aiEndpoint = Ui.field(this, "https://your-worker.workers.dev", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        aiEndpoint.setText(Settings.get(this, "llm_endpoint"))
        add(aiEndpoint, 6)

        heading("Accounts and keys")
        val labels = mapOf(
            "tmdb_api_key" to "TMDB API key or read access token",
            "torbox_key" to "TorBox API key",
            "aiostreams" to "AIOStreams manifest URL",
            "mdblist_api_key" to "MDBList key (Rotten Tomatoes scores)",
            "omdb_api_key" to "OMDb key (IMDb episode ratings)",
            "theintrodb_api_key" to "TheIntroDB key (optional)",
            "opensubtitles_api_key" to "OpenSubtitles API key (subtitle downloads)",
            "opensubtitles_username" to "OpenSubtitles username (optional, more downloads)",
            "opensubtitles_password" to "OpenSubtitles password (optional)",
            "llm_access_token" to "AI search Worker access token (optional; must match Worker APP_TOKEN)",
        )
        for (key in Settings.keys) {
            add(Ui.text(this, labels.getValue(key), 13f, Ui.DIM), 12)
            // masked, so keys aren't readable from across the room or in screenshots
            val box = Ui.field(this, "Not set", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            box.setText(Settings.get(this, key))
            fields[key] = box
            add(box, 6)
        }
        add(Ui.text(this, "Or paste the contents of mediahub.conf", 13f, Ui.DIM), 16)
        val conf = Ui.field(this, "Paste here", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply { maxLines = 4; isSaveEnabled = false }
        add(conf, 6)
        val save = Ui.pill(this, "Save", primary = true) {
            val pasted = Streams.parseConf(conf.text.toString())
            for (key in Settings.keys) {
                Settings.set(this, key, pasted[key] ?: fields.getValue(key).text.toString())
            }
            Settings.set(this, "llm_endpoint", pasted["llm_endpoint"] ?: aiEndpoint.text.toString())
            for (key in listOf("skipsegments", "autonext", "subtitles", "subtitle_languages", "releasefilter")) pasted[key]?.let { Settings.set(this, key, it) }
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
            finish()
        }
        page.addView(save, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(this@SettingsActivity, 18) })
    }
}
