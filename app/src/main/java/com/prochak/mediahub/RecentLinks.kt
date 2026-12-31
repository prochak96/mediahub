package com.prochak.mediahub

import android.content.Context

/** The last five links played, newest first. Kept on the device only. */
object RecentLinks {
    private const val MAX = 5

    private fun prefs(context: Context) = context.getSharedPreferences("recent", Context.MODE_PRIVATE)

    fun all(context: Context): List<String> =
        prefs(context).getString("links", "")!!.split('\n').filter { it.isNotEmpty() }

    fun add(context: Context, link: String) {
        val links = (listOf(link) + all(context).filter { it != link }).take(MAX)
        prefs(context).edit().putString("links", links.joinToString("\n")).apply()
    }
}
