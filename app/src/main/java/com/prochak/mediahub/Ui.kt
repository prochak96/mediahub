package com.prochak.mediahub

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.net.URL

/** Small view helpers: rows that work with a TV remote and by touch. */
object Ui {
    private const val BG = 0xFF0F1117.toInt()
    private const val CARD = 0xFF1D212A.toInt()
    private const val FOCUS = 0xFF00668A.toInt()
    const val DIM = 0xFFA8B0BA.toInt()

    fun dp(context: Context, v: Int) = (v * context.resources.displayMetrics.density).toInt()

    fun column(context: Context) = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    /** A scrolling page with a heading; add rows to the returned column. */
    fun page(activity: Activity, heading: String): LinearLayout {
        val root = column(activity)
        val side = dp(activity, if (activity.resources.configuration.screenWidthDp > 600) 48 else 16)
        root.setPadding(side, dp(activity, 24), side, dp(activity, 24))
        root.addView(text(activity, heading, 26f))
        activity.setContentView(ScrollView(activity).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            fitsSystemWindows = true
            addView(root)
        })
        return root
    }

    fun text(context: Context, value: String, size: Float, colour: Int = Color.WHITE) =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(colour)
        }

    private fun shape(context: Context, colour: Int) = GradientDrawable().apply {
        setColor(colour)
        cornerRadius = dp(context, 10).toFloat()
    }

    fun row(context: Context, title: String, detail: String = "", image: View? = null,
            enabled: Boolean = true, onClick: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), shape(context, FOCUS))
                addState(intArrayOf(android.R.attr.state_pressed), shape(context, FOCUS))
                addState(intArrayOf(), shape(context, CARD))
            }
            isFocusable = enabled
            isClickable = enabled
            alpha = if (enabled) 1f else 0.45f
            if (enabled) setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 8) }
        }
        if (image != null) {
            row.addView(image, LinearLayout.LayoutParams(dp(context, 46), dp(context, 69)).apply {
                marginEnd = dp(context, 14)
            })
        }
        val words = column(context)
        words.addView(text(context, title, 17f))
        if (detail.isNotEmpty()) words.addView(text(context, detail, 13f, DIM))
        row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        return row
    }

    private val posters = LruCache<String, Bitmap>(120)

    fun poster(context: Context, path: String?): ImageView {
        val view = ImageView(context).apply {
            setBackgroundColor(Color.DKGRAY)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        if (path == null) return view
        posters.get(path)?.let { view.setImageBitmap(it); return view }
        Api.load({
            URL("https://image.tmdb.org/t/p/w154$path").openStream().use { BitmapFactory.decodeStream(it) }
        }) { result ->
            result.getOrNull()?.let {
                posters.put(path, it)
                view.setImageBitmap(it)
            }
        }
        return view
    }
}
