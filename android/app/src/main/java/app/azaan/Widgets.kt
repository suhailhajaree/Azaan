package app.azaan

import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

/** A segmented control drawn into an empty LinearLayout. */
class Seg(box: LinearLayout, private val items: List<Pair<String, String>>, size: Float = 14f, pick: (String) -> Unit) {
    private val ctx = box.context
    private val views: List<TextView> = items.map { (key, label) ->
        TextView(ctx).apply {
            text = label
            textSize = size
            gravity = Gravity.CENTER
            minHeight = (44 * ctx.resources.displayMetrics.density).toInt()
            typeface = MEDIUM
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            isClickable = true
            setOnClickListener { if (!isSelected) { select(key); pick(key) } }
        }
    }
    init { views.forEach(box::addView) }
    fun select(key: String) {
        views.forEachIndexed { i, t ->
            val on = items[i].first == key
            t.isSelected = on
            t.setTextColor(ctx.getColor(if (on) R.color.goldInk else R.color.muted))
            if (on) t.setBackgroundResource(R.drawable.bg_pill) else t.background = null
        }
    }
}

object Copy {
    fun summary(s: Settings): String = when (s.mode) {
        Mode.ADHAAN -> {
            val on = s.enabled.count { it.value }
            "Adhaan only · $on of 5 salaah on"
        }
        Mode.ALL -> "Everything the masjid broadcasts"
        Mode.OFF -> "Auto-play off · tap to change"
    }
}
