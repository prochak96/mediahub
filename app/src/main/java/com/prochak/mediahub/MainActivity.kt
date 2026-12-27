package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout

/** Search: suggestions while typing, recent searches when the box is empty. */
class MainActivity : Activity() {
    private lateinit var input: EditText
    private lateinit var results: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var sequence = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.page(this, "MediaHub")
        input = EditText(this).apply {
            id = 1 // keeps the text when the screen rotates
            hint = "Search movies and shows"
            setHintTextColor(Ui.DIM)
            setTextColor(-1)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine()
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = changed()
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            })
            setOnEditorActionListener { _, _, _ ->
                Settings.addSearch(this@MainActivity, text.toString())
                handler.removeCallbacksAndMessages(null)
                search(text.toString().trim())
                false // lets the keyboard close
            }
        }
        page.addView(input)
        results = Ui.column(this)
        page.addView(results)
        page.addView(Ui.row(this, "Settings", "API keys") { open(SettingsActivity::class.java) })
        page.addView(Ui.row(this, "Open a link", "Paste a stream link to test playback") {
            open(LinkActivity::class.java)
        })
    }

    override fun onResume() {
        super.onResume()
        changed()
    }

    private fun open(screen: Class<*>) = startActivity(Intent(this, screen))

    private fun note(message: String) {
        results.removeAllViews()
        results.addView(Ui.text(this, message, 14f, Ui.DIM))
    }

    private fun changed() {
        handler.removeCallbacksAndMessages(null)
        sequence++
        val query = input.text.toString().trim()
        when {
            Settings.get(this, "tmdb_api_key").isEmpty() -> note("Add your keys in Settings to start.")
            query.isEmpty() -> recent()
            query.length >= 2 -> handler.postDelayed({ search(query) }, 300)
        }
    }

    private fun recent() {
        val list = Settings.recentSearches(this)
        if (list.isEmpty()) return note("")
        note("Recent searches")
        for (query in list) {
            results.addView(Ui.row(this, query) {
                input.setText(query)
                input.setSelection(query.length)
            })
        }
    }

    private fun search(query: String) {
        if (query.isEmpty()) return
        val mine = ++sequence
        Api.load({ Api.search(this, query) }) { reply ->
            if (mine != sequence || isDestroyed) return@load
            val titles = reply.getOrElse { return@load note(it.message ?: "Search failed") }
            if (titles.isEmpty()) return@load note("No matches.")
            results.removeAllViews()
            for (t in titles) {
                val detail = listOf(
                    if (t.tv) "Series" else "Film", t.year,
                    if (t.rating > 0) "★ %.1f".format(t.rating) else "",
                ).filter { it.isNotEmpty() }.joinToString("  •  ")
                results.addView(Ui.row(this, t.name, detail, Ui.poster(this, t.poster)) { choose(t) })
            }
        }
    }

    private fun choose(t: Title) {
        Settings.addSearch(this, t.name)
        val screen = if (t.tv) BrowseActivity::class.java else StreamsActivity::class.java
        startActivity(
            Intent(this, screen).putExtra("id", t.id).putExtra("name", t.name)
                .putExtra("language", t.language),
        )
    }
}
