package app.azaan

import android.content.res.ColorStateList
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Every Livemasjid stream, searchable, with the user's ★ favourites on top. One masjid is selected at a time.
 * - first start (firstRun): tap one, then Continue;
 * - change masjid / choose a backup: one tap and it's done.
 * The star on each row adds or removes a favourite.
 */
class PickerUi(
    private val root: View,
    private val onBack: () -> Unit,
    private val onChosen: (DirEntry) -> Unit,
    private val stars: () -> Set<String>,
    private val onStar: (String, Boolean) -> Unit,
    private val onNearMe: () -> Unit = {},
) {
    private var here: Pair<Double, Double>? = null   // "Near me" is on when set
    private val RADIUS_KM = 15.0
    private val ctx = root.context
    private val dp = ctx.resources.displayMetrics.density
    private fun c(id: Int) = ctx.getColor(id)
    private fun px(v: Int) = (v * dp).toInt()
    private fun <T : View> v(id: Int): T = root.findViewById(id)
    private val search: EditText = v(R.id.search)
    private val count: TextView = v(R.id.pickerCount)
    private val done: TextView = v(R.id.pickerDone)
    private var type: String? = null
    private var firstRun = false
    private var selected: DirEntry? = null
    private val io = Executors.newSingleThreadExecutor()

    /** A list row: a section heading or a stream. */
    private sealed class Item {
        data class Head(val text: String) : Item()
        data class Row(val e: DirEntry, val fav: Boolean) : Item()
    }
    private var items: List<Item> = emptyList()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(i: Int) = if (items[i] is Item.Head) 0 else 1
        override fun isEnabled(i: Int) = items[i] is Item.Row
        override fun getView(i: Int, convert: View?, parent: ViewGroup): View = when (val it = items[i]) {
            is Item.Head -> ((convert as? TextView) ?: TextView(ctx).apply {
                textSize = 12f; letterSpacing = 0.08f; typeface = MEDIUM; setTextColor(c(R.color.gold))
                setPadding(0, px(18), 0, px(6))
            }).apply { text = it.text }
            is Item.Row -> bindRow((convert as? LinearLayout) ?: newRow(), it)
        }
    }

    init {
        Seg(v(R.id.segType), listOf("" to "All", "Masjid" to "Masjids", "Aalim" to "Ulema", "Institution" to "Other")) {
            type = it.ifBlank { null }; filter()
        }.select("")
        v<View>(R.id.nearMe).setOnClickListener { if (here != null) setHere(null) else onNearMe() }
        v<View>(R.id.pickerBack).setOnClickListener { onBack() }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = filter()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        v<ListView>(R.id.results).apply {
            adapter = this@PickerUi.adapter
            setOnItemClickListener { _, _, i, _ ->
                val e = (items[i] as? Item.Row)?.e ?: return@setOnItemClickListener
                if (firstRun) { selected = e; this@PickerUi.adapter.notifyDataSetChanged(); updateDone() }
                else onChosen(e)   // one tap changes it
            }
        }
        done.setOnClickListener { selected?.let(onChosen) }
    }

    private fun bindRow(row: LinearLayout, item: Item.Row): View {
        val e = item.e
        val picked = e.mount == selected?.mount
        val texts = row.getChildAt(0) as LinearLayout
        (texts.getChildAt(0) as TextView).apply {
            text = tidy(e.name); setTextColor(c(if (picked) R.color.gold else R.color.ink))
        }
        val dist = here?.let { (la, lo) -> e.km(la, lo) }?.let { if (it < 10) "%.1f km · ".format(it) else "%.0f km · ".format(it) } ?: ""
        (texts.getChildAt(1) as TextView).text =
            (if (picked) "Selected · " else "") + dist + e.location.ifBlank { typeLabel(e.type) }
        (row.getChildAt(1) as TextView).visibility = if (e.mount in Bus.liveMounts) View.VISIBLE else View.GONE
        (row.getChildAt(2) as ImageView).apply {
            val can = e.lat != null || e.location.isNotBlank()
            visibility = if (can) View.VISIBLE else View.GONE
            contentDescription = "Directions to ${tidy(e.name)}"
            setOnClickListener { directions(e) }
        }
        (row.getChildAt(3) as ImageView).apply {
            setImageResource(if (item.fav) R.drawable.ic_star else R.drawable.ic_star_outline)
            imageTintList = ColorStateList.valueOf(c(if (item.fav) R.color.gold else R.color.faint))
            contentDescription = if (item.fav) "Remove ${tidy(e.name)} from favourites" else "Add ${tidy(e.name)} to favourites"
            setOnClickListener { onStar(e.mount, !item.fav); filter() }
        }
        row.contentDescription = tidy(e.name) + if (picked) ", selected" else ""
        return row
    }

    /** Opens Google Maps (or any maps app) with directions to the masjid. */
    private fun directions(e: DirEntry) {
        val dest = if (e.lat != null && e.lng != null) "${e.lat},${e.lng}" else e.location
        val uri = android.net.Uri.parse("https://www.google.com/maps/dir/?api=1&destination=" + android.net.Uri.encode(dest) + "&travelmode=driving")
        runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun updateDone() {
        val e = selected
        done.text = if (e == null) "Choose a masjid" else "Continue with " + Masjids.shortName(tidy(e.name).substringBefore(','))
        done.alpha = if (e == null) 0.45f else 1f
    }

    /** "Masjid Noor, Stanger, Kzn, RSA" → "Masjid Noor, Stanger" */
    private fun tidy(n: String): String {
        val parts = n.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return (parts.take(1) + parts.drop(1).filter { it.length > 3 }).joinToString(", ").ifBlank { n }
    }

    private fun typeLabel(t: String) = when (t) { "Aalim" -> "Ulema"; "Institution" -> "Institution"; else -> "Masjid" }

    private fun newRow() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(64); setPadding(0, px(6), 0, px(6))
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(ctx).apply { textSize = 16f; setTextColor(c(R.color.ink)) })
            addView(TextView(ctx).apply {
                textSize = 13f; setTextColor(c(R.color.muted)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
        })
        addView(TextView(ctx).apply {
            text = "● Live"; textSize = 13f; typeface = MEDIUM; setTextColor(c(R.color.live)); setPadding(px(10), 0, 0, 0)
        })
        addView(ImageView(ctx).apply {   // directions
            layoutParams = LinearLayout.LayoutParams(px(44), px(48)).apply { marginStart = px(4) }
            setPadding(px(10), px(12), px(10), px(12))
            setBackgroundResource(R.drawable.bg_round)
            setImageResource(R.drawable.ic_directions)
            imageTintList = ColorStateList.valueOf(c(R.color.muted))
        })
        addView(ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(px(48), px(48))
            setPadding(px(12), px(12), px(12), px(12))
            setBackgroundResource(R.drawable.bg_round)
        })
    }

    /**
     * Opens the list. [current] is shown as selected; [firstRun] needs a Continue press, otherwise a tap chooses.
     */
    fun open(current: DirEntry?, firstRun: Boolean, title: String, hint: String) {
        this.firstRun = firstRun; selected = current
        v<TextView>(R.id.pickerTitle).text = title
        v<View>(R.id.pickerBack).visibility = if (firstRun) View.GONE else View.VISIBLE
        v<TextView>(R.id.pickerHint).apply { visibility = View.VISIBLE; text = hint }
        done.visibility = if (firstRun) View.VISIBLE else View.GONE
        updateDone()
        search.setText("")
        filter()
        v<ListView>(R.id.results).setSelection(0)
        // Find out what's live right now, so the list can show it.
        io.execute {
            runCatching { LiveStatus.liveMounts(LiveStatus.fetch()) }.onSuccess { m ->
                Bus.liveMounts = m; root.post { filter() }
            }
        }
    }

    /** Turns "Near me" on with the phone's position, or off with null. */
    fun setHere(p: Pair<Double, Double>?) {
        here = p
        v<TextView>(R.id.nearMe).apply {
            text = if (p == null) "📍  Near me" else "📍  Within ${RADIUS_KM.toInt()} km  ✕"
            setTextColor(c(if (p == null) R.color.gold else R.color.goldInk))
            setBackgroundResource(if (p == null) R.drawable.bg_chip else R.drawable.bg_pill)
        }
        filter()
    }

    private fun filter() {
        val all = Directory.all(ctx)
        val q = search.text.toString()
        val stars = stars()
        val h = here
        val order = if (h != null) compareBy<DirEntry> { it.km(h.first, h.second) ?: 1e9 }
            else compareByDescending<DirEntry> { it.mount in Bus.liveMounts }.thenBy { it.name.lowercase() }
        val near: (DirEntry) -> Boolean = { e -> h == null || (e.km(h.first, h.second) ?: 1e9) <= RADIUS_KM }
        val favs = Directory.search(all, q, null).filter { it.mount in stars && near(it) }.sortedWith(order)
        val rest = Directory.search(all, q, type).filter { it.mount !in stars && near(it) }.sortedWith(order)
        items = buildList {
            if (favs.isNotEmpty()) {
                add(Item.Head("★  FAVOURITES"))
                favs.forEach { add(Item.Row(it, true)) }
                add(Item.Head(if (h != null) "NEAR YOU" else when (type) { "Masjid" -> "ALL MASJIDS"; "Aalim" -> "ALL ULEMA"; "Institution" -> "ALL OTHERS"; else -> "ALL" }))
            }
            rest.forEach { add(Item.Row(it, false)) }
        }
        val live = (favs + rest).count { it.mount in Bus.liveMounts }
        count.text = (if (h != null && favs.isEmpty() && rest.isEmpty()) "Nothing within ${RADIUS_KM.toInt()} km. " else "") + "${favs.size + rest.size} found" + (if (live > 0) " · $live live now" else "") +
            if (favs.isEmpty() && q.isBlank()) " · tap ☆ to add a favourite" else ""
        adapter.notifyDataSetChanged()
    }
}
