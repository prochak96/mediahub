package com.prochak.mediahub

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import android.widget.Toast

/** Keys can be typed one by one, or filled by pasting the whole mediahub.conf. */
class SettingsActivity : Activity() {
    private val fields = HashMap<String, EditText>()

    private fun field(hint: String, type: Int) = EditText(this).apply {
        this.hint = hint
        setHintTextColor(Ui.DIM)
        setTextColor(-1)
        inputType = type
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = Ui.page(this, "Settings")
        val labels = mapOf(
            "tmdb_api_key" to "TMDB API key or read access token",
            "torbox_key" to "TorBox API key",
            "aiostreams" to "AIOStreams manifest URL",
        )
        for (key in Settings.keys) {
            page.addView(Ui.text(this, labels.getValue(key), 14f, Ui.DIM))
            // masked, so keys aren't readable from across the room or in screenshots
            val box = field("", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            box.setText(Settings.get(this, key))
            fields[key] = box
            page.addView(box)
        }
        page.addView(Ui.text(this, "Or paste the contents of mediahub.conf", 14f, Ui.DIM))
        val conf = field("", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS).apply { maxLines = 4; isSaveEnabled = false }
        page.addView(conf)
        page.addView(Ui.row(this, "Save") {
            val pasted = Streams.parseConf(conf.text.toString())
            for (key in Settings.keys) {
                Settings.set(this, key, pasted[key] ?: fields.getValue(key).text.toString())
            }
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
            finish()
        })
    }
}
