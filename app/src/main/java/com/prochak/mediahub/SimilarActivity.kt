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
        page.addView(Ui.space(this, Ui.pill(this, "← Back to top list") {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }, top = 12))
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

    private fun note(message: String) = list.addView(Ui.space(this, Ui.text(this, message, 14f, Ui.DIM), top = 16))

    private fun show() {
        val mine = ++request
        list.removeAllViews()
        if (picking && code == null) {
            note("Choose a language")
            val across = if (Ui.wide(this)) 5 else 2
            for (group in Streams.languages.chunked(across)) {
                val row = Ui.line(this)
                for (l in group) {
                    val button = Ui.pill(this, l.name) { code = l.code; show() }
                    row.addView(button, LinearLayout.LayoutParams(0, -2, 1f).apply {
                        marginEnd = Ui.dp(this@SimilarActivity, 12)
                    })
                }
                repeat(across - group.size) { row.addView(android.view.View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(this@SimilarActivity, 12) })
            }
            (list.getChildAt(1) as LinearLayout).getChildAt(0).requestFocus()
            return
        }
        val id = intent.getIntExtra("id", 0)
        val tv = intent.getBooleanExtra("tv", false)
        val chosen = code
        val language = Streams.languages.firstOrNull { it.code == chosen }?.name
        val first = Ui.pill(this, language?.let { "Language: $it" } ?: "See by language", selected = chosen != null) {
            code = null
            picking = true
            show()
        }
        list.addView(first, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(this@SimilarActivity, 14) })
        first.requestFocus()
        val results = Ui.column(this)
        list.addView(results)
        results.addView(Ui.space(this, Ui.text(this, "Loading…", 14f, Ui.DIM), top = 16))
        Api.load({
            if (chosen == null) Api.recommendations(this, tv, id) to false
            else try {
                Api.similarIn(this, tv, id, chosen) to false
            } catch (e: java.io.IOException) {
                // Cinemeta can offer genre recommendations, not a reliable language filter.
                Api.recommendations(this, tv, id) to true
            }
        }) { reply ->
            if (mine != request || isDestroyed) return@load
            results.removeAllViews()
            val (titles, fallback) = reply.getOrElse { note(it.message ?: "Request failed"); return@load }
            if (fallback) {
                first.text = "Choose language"
                list.addView(Ui.space(this, Ui.text(this,
                    "Language filtering needs TMDB. Showing general recommendations.", 14f, Ui.DIM), top = 12),
                    list.indexOfChild(results))
            }
            if (titles.isEmpty()) note(if (fallback) "No recommendations found." else
                language?.let { "No similar $it titles found." } ?: "No recommendations found.")
            else Ui.grid(this, results, titles) { Ui.open(this, it) }
        }
    }
}
