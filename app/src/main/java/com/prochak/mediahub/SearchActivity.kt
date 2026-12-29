package com.prochak.mediahub

import android.app.Activity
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
class SearchActivity : Activity() {
    private lateinit var input: EditText
    private lateinit var results: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var sequence = 0
    private var shown = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.page(this, "Search")
        input = Ui.field(this, "Films and shows", InputType.TYPE_CLASS_TEXT).apply {
            id = 1 // keeps the text when the screen rotates
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setSingleLine()
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) = changed()
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            })
            setOnEditorActionListener { _, _, _ ->
                Settings.addSearch(this@SearchActivity, text.toString())
                handler.removeCallbacksAndMessages(null)
                search(text.toString().trim())
                false // lets the keyboard close
            }
        }
        page.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(this@SearchActivity, 16) })
        results = Ui.column(this)
        page.addView(results)
        input.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        // coming back keeps the results and the remote's place
        if (shown != input.text.toString().trim() || shown.isEmpty()) changed()
    }

    private fun note(message: String) {
        results.removeAllViews()
        results.addView(Ui.space(this, Ui.text(this, message, 14f, Ui.DIM), top = 16))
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
        shown = ""
        val list = Settings.recentSearches(this)
        if (list.isEmpty()) return note("")
        note("Recent searches")
        val row = Ui.strip(this, results)
        row.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10))
        for (query in list) {
            val chip = Ui.pill(this, query) {
                input.setText(query)
                input.setSelection(query.length)
            }
            row.addView(Ui.space(this, chip, end = 10))
        }
    }

    private fun search(query: String) {
        if (query.isEmpty()) return
        val mine = ++sequence
        Api.load({ Api.search(this, query) }) { reply ->
            if (mine != sequence || isDestroyed) return@load
            val titles = reply.getOrElse { return@load note(it.message ?: "Search failed") }
            shown = query
            if (titles.isEmpty()) return@load note("No matches.")
            Ui.grid(this, results, titles) {
                Settings.addSearch(this, it.name)
                Ui.open(this, it)
            }
        }
    }
}
