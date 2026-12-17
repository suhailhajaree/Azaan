package app.azaan

import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.util.concurrent.Executors

/** Search every Livemasjid stream and add one to "My masjids". */
class PickerUi(private val root: View, private val onPick: (DirEntry) -> Unit, private val onBack: () -> Unit) {
    private val ctx = root.context
    private val dp = ctx.resources.displayMetrics.density
    private fun c(id: Int) = ctx.getColor(id)
    private fun px(v: Int) = (v * dp).toInt()
    private val search: EditText = root.findViewById(R.id.search)
    private val count: TextView = root.findViewById(R.id.pickerCount)
    private var type: String? = "Masjid"
    private var shown: List<DirEntry> = emptyList()
    private var saved: Set<String> = emptySet()
    private val io = Executors.newSingleThreadExecutor()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val row = (convert as? LinearLayout) ?: newRow()
            val e = shown[i]
            val name = row.getChildAt(0) as LinearLayout
            (name.getChildAt(0) as TextView).text = tidy(e.name)
            (name.getChildAt(1) as TextView).text = e.location.ifBlank { typeLabel(e.type) }
            (row.getChildAt(1) as TextView).apply {
                when {
                    e.mount in saved -> { text = "Saved"; setTextColor(c(R.color.muted)); visibility = View.VISIBLE }
                    e.mount in Bus.liveMounts -> { text = "● Live"; setTextColor(c(R.color.live)); visibility = View.VISIBLE }
                    else -> visibility = View.GONE
                }
            }
            return row
        }
    }

    init {
        Seg(root.findViewById(R.id.segType), listOf("Masjid" to "Masjids", "Aalim" to "Ulema", "Institution" to "Other")) {
            type = it; filter()
        }.select("Masjid")
        root.findViewById<View>(R.id.pickerBack).setOnClickListener { onBack() }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = filter()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        root.findViewById<ListView>(R.id.results).apply {
            adapter = this@PickerUi.adapter
            setOnItemClickListener { _, _, i, _ -> onPick(shown[i]) }
        }
    }

    /** "Masjid Noor, Stanger, Kzn, RSA" → "Masjid Noor, Stanger" */
    private fun tidy(n: String) = n.split(',').map { it.trim() }.filter { it.length > 3 || it.isNotEmpty() && it == n.split(',').first().trim() }
        .joinToString(", ").ifBlank { n }

    private fun typeLabel(t: String) = when (t) { "Aalim" -> "Ulema"; "Institution" -> "Institution"; else -> "Masjid" }

    private fun newRow() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(64); setPadding(0, px(8), 0, px(8))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(ctx).apply { textSize = 16f; setTextColor(c(R.color.ink)) })
            addView(TextView(ctx).apply {
                textSize = 13f; setTextColor(c(R.color.muted)); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
        })
        addView(TextView(ctx).apply { textSize = 13f; typeface = MEDIUM; setPadding(px(10), 0, 0, 0) })
    }

    /** Show the picker; [saved] are the mounts already in My masjids. */
    fun open(saved: Set<String>) {
        this.saved = saved
        search.setText("")
        filter()
        // Find out what's live right now, so the list can show it.
        io.execute {
            runCatching { LiveStatus.liveMounts(LiveStatus.fetch()) }.onSuccess { m ->
                Bus.liveMounts = m; root.post { filter() }
            }
        }
    }

    private fun filter() {
        val all = Directory.all(ctx)
        shown = Directory.search(all, search.text.toString(), type)
            .sortedWith(compareByDescending<DirEntry> { it.mount in Bus.liveMounts }.thenBy { it.name.lowercase() })
        val live = shown.count { it.mount in Bus.liveMounts }
        count.text = "${shown.size} found" + if (live > 0) " · $live live now" else ""
        adapter.notifyDataSetChanged()
    }
}
