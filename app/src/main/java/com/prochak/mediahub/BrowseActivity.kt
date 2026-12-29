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
        // the show's own ratings, not the season's or an episode's
        val scores = Ui.text(this, "", 15f)
        page.addView(scores)
        val rating = intent.getDoubleExtra("rating", 0.0)
        Ratings.title(this, true, show) { scores.text = it.label(rating) }
        val note = Ui.text(this, "Loading…", 14f, Ui.DIM)
        page.addView(note)

        if (season == -1) {
            Api.load({ Api.seasons(this, show) }) { reply ->
                val list = reply.getOrElse { note.text = it.message; return@load }
                note.text = if (list.isEmpty()) "No seasons listed." else ""
                page.addView(Ui.row(this, "More like this") {
                    startActivity(Intent(intent).setClass(this, SimilarActivity::class.java).putExtra("tv", true))
                })
                for (s in list) {
                    page.addView(Ui.row(this, s.name, "${s.episodes} episodes") {
                        startActivity(Intent(intent).putExtra("season", s.number))
                    })
                }
                page.getChildAt(4)?.requestFocus()
            }
        } else {
            Api.load({ Api.episodes(this, show, season) }) { reply ->
                val list = reply.getOrElse { note.text = it.message; return@load }
                note.text = if (list.isEmpty()) "No episodes listed." else ""
                val rows = HashMap<Int, android.view.View>()
                for (e in list) {
                    val aired = if (e.available) e.aired else "Not aired yet  ${e.aired}".trim()
                    val row = Ui.row(this, "${e.number}.  ${e.name}", aired, enabled = e.available) {
                        startActivity(
                            Intent(intent).setClass(this, StreamsActivity::class.java)
                                .putExtra("episode", e.number).putExtra("episodeName", e.name)
                                .putExtra("episodeRating", e.rating),
                        )
                    }
                    rows[e.number] = row
                    page.addView(row)
                }
                page.getChildAt(3)?.requestFocus()
                Ratings.season(this, show, season) { found ->
                    for (e in list.filter { it.available }) {
                        val label = Scores.rating(found[e.number], e.rating) ?: continue
                        Ui.detail(rows.getValue(e.number), "${e.aired}  •  $label")
                    }
                }
            }
        }
    }
}
