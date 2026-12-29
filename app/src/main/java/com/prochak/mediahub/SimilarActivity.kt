package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout

/**
 * More Like This. "See by language" shows the language list, then that language's
 * titles; Back goes titles -> language list -> the usual list -> out.
 */
class SimilarActivity : Activity() {
    private var picking = false
    private var code: String? = null
    private lateinit var list: LinearLayout
    private var request = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        picking = savedInstanceState?.getBoolean("picking") ?: false
        code = savedInstanceState?.getString("code")
        val page = Ui.page(this, "More like " + (intent.getStringExtra("name") ?: "this"))
        list = Ui.column(this)
        page.addView(list)
        show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("picking", picking)
        outState.putString("code", code)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            code != null -> { code = null; picking = true }
            picking -> picking = false
            else -> {
                @Suppress("DEPRECATION")
                return super.onBackPressed()
            }
        }
        show()
    }

    private fun note(message: String) = list.addView(Ui.text(this, message, 14f, Ui.DIM))

    private fun show() {
        val mine = ++request
        list.removeAllViews()
        if (picking && code == null) {
            for (l in Streams.languages) {
                list.addView(Ui.row(this, l.name) { code = l.code; show() })
            }
            list.getChildAt(0).requestFocus()
            return
        }
        val id = intent.getIntExtra("id", 0)
        val tv = intent.getBooleanExtra("tv", false)
        val chosen = code
        val language = Streams.languages.firstOrNull { it.code == chosen }?.name
        val first = Ui.row(this, "See by language", language?.let { "Showing $it" } ?: "") {
            code = null
            picking = true
            show()
        }
        list.addView(first)
        first.requestFocus()
        note("Loading…")
        Api.load({
            if (chosen == null) Api.recommendations(this, tv, id) else Api.similarIn(this, tv, id, chosen)
        }) { reply ->
            if (mine != request || isDestroyed) return@load
            list.removeViewAt(1)
            val titles = reply.getOrElse { note(it.message ?: "Request failed"); return@load }
            if (titles.isEmpty()) note(language?.let { "No similar $it titles found." } ?: "No recommendations found.")
            for (t in titles) list.addView(Ui.titleRow(this, t) { Ui.open(this, t) })
            list.getChildAt(1)?.requestFocus()
        }
    }
}
