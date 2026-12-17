package app.azaan

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Today's Hijri date and the important days of the coming year. */
class CalendarUi(private val root: View, private val onChanged: () -> Unit) {
    private val ctx = root.context
    private val dp = ctx.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private fun c(id: Int) = ctx.getColor(id)
    private val prefs = Prefs(ctx)
    private var binding = false
    private val adjust = Seg(root.findViewById(R.id.calAdjust), listOf("-1" to "−1 day", "0" to "As set", "1" to "+1 day")) {
        prefs.hijriUser = it.toLong(); onChanged(); show()
    }

    init {
        root.findViewById<Switch>(R.id.calRemind).setOnCheckedChangeListener { _, on -> if (!binding) { prefs.calendarRemind = on; onChanged() } }
        root.findViewById<Switch>(R.id.calRamadan).setOnCheckedChangeListener { _, on -> if (!binding) { prefs.ramadanAlerts = on; onChanged() } }
    }

    fun show(today: LocalDate = LocalDate.now(ZONE), adj: Long = Hijri.adjust(ctx)) {
        binding = true
        root.findViewById<Switch>(R.id.calRemind).isChecked = prefs.calendarRemind
        root.findViewById<Switch>(R.id.calRamadan).isChecked = prefs.ramadanAlerts
        binding = false
        adjust.select(prefs.hijriUser.coerceIn(-1, 1).toString())
        val h = Hijri.date(today, adj)
        root.findViewById<TextView>(R.id.calToday).text = Hijri.text(h)
        val ram = Hijri.ramadanDay(today, adj)
        root.findViewById<TextView>(R.id.calTodaySub).text = today.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.ENGLISH)) +
            (ram?.let { " · Day $it of Ramadaan" } ?: "")
        val list: LinearLayout = root.findViewById(R.id.calList)
        list.removeAllViews()
        Islamic.upcoming(today, adj).forEachIndexed { i, u ->
            if (i > 0) list.addView(View(ctx).apply {
                setBackgroundColor(c(R.color.stroke)); layoutParams = LinearLayout.LayoutParams(-1, px(1))
            })
            list.addView(row(u, today))
        }
    }

    private fun row(u: Upcoming, today: LocalDate): View = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(0, px(12), 0, px(12))
        val days = ChronoUnit.DAYS.between(today, u.shown)
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            addView(TextView(ctx).apply { text = u.e.name; textSize = 16f; typeface = MEDIUM; setTextColor(c(R.color.ink)) })
            val g = u.shown.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH))
            addView(TextView(ctx).apply {
                text = "${if (u.e.night) "Evening of $g" else g} · ${u.e.day} ${Hijri.MONTHS[u.e.month - 1]}"
                textSize = 13f; setTextColor(c(R.color.muted)); setPadding(0, px(2), 0, 0)
            })
            addView(TextView(ctx).apply { text = u.e.note; textSize = 13f; setTextColor(c(R.color.faint)); setPadding(0, px(2), 0, 0) })
        })
        addView(TextView(ctx).apply {
            text = when (days) { 0L -> "Today"; 1L -> "Tomorrow"; else -> "in $days days" }
            textSize = 13f; typeface = MEDIUM
            setTextColor(c(if (days <= 1) R.color.gold else R.color.muted))
            setPadding(px(10), 0, 0, 0)
        })
    }
}
