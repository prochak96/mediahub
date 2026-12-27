package com.prochak.mediahub

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** A show's seasons, or one season's episodes. Back returns one level. */
class BrowseActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val show = intent.getIntExtra("id", 0)
        val name = intent.getStringExtra("name") ?: ""
        val season = intent.getIntExtra("season", -1)
        val heading = when (season) {
            -1 -> name
            0 -> "$name  ›  Specials"
            else -> "$name  ›  Season $season"
        }
        val page = Ui.page(this, heading)
        val note = Ui.text(this, "Loading…", 14f, Ui.DIM)
        page.addView(note)

        if (season == -1) {
            Api.load({ Api.seasons(this, show) }) { reply ->
                val list = reply.getOrElse { note.text = it.message; return@load }
                note.text = if (list.isEmpty()) "No seasons listed." else ""
                for (s in list) {
                    page.addView(Ui.row(this, s.name, "${s.episodes} episodes") {
                        startActivity(Intent(intent).putExtra("season", s.number))
                    })
                }
                page.getChildAt(2)?.requestFocus()
            }
        } else {
            Api.load({ Api.episodes(this, show, season) }) { reply ->
                val list = reply.getOrElse { note.text = it.message; return@load }
                note.text = if (list.isEmpty()) "No episodes listed." else ""
                for (e in list) {
                    val aired = if (e.available) e.aired else "Not aired yet  ${e.aired}".trim()
                    page.addView(Ui.row(this, "${e.number}.  ${e.name}", aired, enabled = e.available) {
                        startActivity(
                            Intent(intent).setClass(this, StreamsActivity::class.java)
                                .putExtra("episode", e.number).putExtra("episodeName", e.name),
                        )
                    })
                }
                page.getChildAt(2)?.requestFocus()
            }
        }
    }
}
