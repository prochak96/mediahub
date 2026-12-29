package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast

/** Plays a link typed or pasted by hand. */
class LinkActivity : Activity() {
    private lateinit var input: EditText
    private lateinit var recent: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.page(this, "Open a link", "Play a stream address directly")
        input = Ui.field(this, "Paste a stream link", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        input.imeOptions = EditorInfo.IME_ACTION_GO
        input.setSingleLine()
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_GO) play(input.text.toString())
            action == EditorInfo.IME_ACTION_GO
        }
        page.addView(input, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(this@LinkActivity, 18) })
        page.addView(Ui.pill(this, "▶  Play", primary = true) { play(input.text.toString()) },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(this@LinkActivity, 14) })
        recent = Ui.column(this)
        page.addView(recent)
    }

    override fun onResume() {
        super.onResume()
        recent.removeAllViews()
        for (link in RecentLinks.all(this)) {
            // only the file name: links can contain account keys
            val button = Ui.pill(this, Uri.parse(link).lastPathSegment?.takeLast(80) ?: "Link") { play(link) }
            recent.addView(button, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(this@LinkActivity, 10) })
        }
    }

    private fun play(text: String) {
        val link = text.trim()
        if (!link.startsWith("http://") && !link.startsWith("https://")) {
            Toast.makeText(this, "Enter a link starting with http or https", Toast.LENGTH_LONG).show()
            return
        }
        startActivity(Intent(this, PlayerActivity::class.java).setData(Uri.parse(link)))
    }
}
