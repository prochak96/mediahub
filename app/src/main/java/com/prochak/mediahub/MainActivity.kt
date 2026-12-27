package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Stage 1 home screen: enter a stream link, or pick a recent one. */
class MainActivity : Activity() {
    private lateinit var input: EditText
    private lateinit var recent: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (32 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply { text = "MediaHub playback test"; textSize = 28f })
        input = EditText(this).apply {
            hint = "Paste a stream link"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            imeOptions = EditorInfo.IME_ACTION_GO
            setSingleLine()
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_GO) play(text.toString())
                action == EditorInfo.IME_ACTION_GO
            }
        }
        root.addView(input)
        root.addView(Button(this).apply {
            text = "Play"
            setOnClickListener { play(input.text.toString()) }
        })
        recent = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(recent)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        recent.removeAllViews()
        for (link in RecentLinks.all(this)) {
            recent.addView(Button(this).apply {
                // only the file name: links can contain account keys
                text = Uri.parse(link).lastPathSegment?.takeLast(80) ?: "Link"
                isAllCaps = false
                setOnClickListener { play(link) }
            })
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
