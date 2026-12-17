package app.azaan

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.View
import android.widget.ImageView
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

var MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
var BOLD: Typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)

/** Plus Jakarta Sans for text built in code, to match the layouts. */
object Fonts {
    fun init(ctx: android.content.Context) {
        runCatching {
            MEDIUM = ctx.resources.getFont(R.font.jakarta_semibold)
            BOLD = ctx.resources.getFont(R.font.jakarta_extrabold)
        }
    }
}

/** A segmented control drawn into an empty LinearLayout. */
class Seg(box: LinearLayout, private val items: List<Pair<String, String>>, size: Float = 14f, pick: (String) -> Unit) {
    private val dp = box.context.resources.displayMetrics.density
    private val ctx = box.context
    private val views: List<TextView> = items.map { (key, label) ->
        TextView(ctx).apply {
            text = label
            textSize = size
            gravity = Gravity.CENTER
            minHeight = (44 * dp).toInt()
            setSingleLine(); ellipsize = android.text.TextUtils.TruncateAt.END
            // Fills the width when the labels fit; otherwise each keeps its size and the row scrolls sideways.
            setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), 0)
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
            t.setTextColor(ctx.col(if (on) R.color.goldInk else R.color.muted))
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

/** Bottom tab bar: Dashboard / Settings. */
class Tabs(private val app: View, private val onChange: (Int) -> Unit) {
    private val pages = listOf(app.findViewById<View>(R.id.root), app.findViewById(R.id.rroot), app.findViewById(R.id.sroot))
    private val tabs = listOf(R.id.tabHome, R.id.tabRec, R.id.tabSettings)
    private val icons = listOf(R.id.tabHomeIcon, R.id.tabRecIcon, R.id.tabSettingsIcon)
    private val texts = listOf(R.id.tabHomeText, R.id.tabRecText, R.id.tabSettingsText)
    var current = 0
        private set

    init { tabs.forEachIndexed { i, id -> app.findViewById<View>(id).setOnClickListener { select(i) } } }

    fun select(i: Int) {
        current = i
        val ctx = app.context
        pages.forEachIndexed { j, p -> p.visibility = if (j == i) View.VISIBLE else View.GONE }
        for (j in tabs.indices) {
            val col = ctx.col(if (j == i) R.color.gold else R.color.muted)
            app.findViewById<ImageView>(icons[j]).imageTintList = ColorStateList.valueOf(col)
            app.findViewById<TextView>(texts[j]).setTextColor(col)
            app.findViewById<View>(tabs[j]).isSelected = j == i
        }
        onChange(i)
    }
}

/** The setup checklist, shown on the welcome page and in Settings. */
object SetupList {
    fun render(box: LinearLayout, steps: List<Setup.Step>, onStep: (String) -> Unit, onSamsungDone: () -> Unit) {
        val ctx = box.context
        val dp = ctx.resources.displayMetrics.density
        fun c(id: Int) = ctx.col(id)
        fun px(v: Int) = (v * dp).toInt()
        box.removeAllViews()
        steps.forEachIndexed { i, st ->
            if (i > 0) box.addView(View(ctx).apply {
                setBackgroundColor(c(R.color.stroke))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(1))
            })
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(14), 0, px(14)) }
            row.addView(ImageView(ctx).apply {
                setImageResource(if (st.done) R.drawable.ic_check else R.drawable.ic_todo)
                imageTintList = ColorStateList.valueOf(c(if (st.done) R.color.live else R.color.warn))
                layoutParams = LinearLayout.LayoutParams(px(22), px(22)).apply { topMargin = px(1) }
            })
            val texts = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(12) }
            }
            texts.addView(TextView(ctx).apply { text = st.title; textSize = 16f; setTextColor(c(R.color.ink)) })
            texts.addView(TextView(ctx).apply {
                text = if (st.done) "Done" else st.help
                textSize = 13f; setTextColor(c(R.color.muted)); setLineSpacing(0f, 1.15f); setPadding(0, px(3), 0, 0)
            })
            row.addView(texts)
            fun button(label: String, filled: Boolean, click: () -> Unit) = TextView(ctx).apply {
                text = label; textSize = 14f; typeface = MEDIUM; gravity = Gravity.CENTER
                setTextColor(c(if (filled) R.color.goldInk else R.color.gold))
                setBackgroundResource(if (filled) R.drawable.bg_pill else R.drawable.bg_chip)
                setPadding(px(16), 0, px(16), 0)
                minWidth = px(76)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, px(40)).apply { marginStart = px(10) }
                setOnClickListener { click() }
            }
            if (!st.done) {
                val btns = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                btns.addView(button(st.action, true) { onStep(st.key) })
                row.addView(btns)
            }
            box.addView(row)
        }
    }
}
