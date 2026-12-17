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
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Every Livemasjid stream, searchable. Two uses:
 * - add one masjid to "My masjids" ([open]), tap to add;
 * - first start ([openSetup]): tick up to [MAX_FAVS] and press Continue.
 */
class PickerUi(
    private val root: View,
    private val onPick: (DirEntry) -> Unit,
    private val onBack: () -> Unit,
    private val onSetupDone: (List<DirEntry>) -> Unit = {},
) {
    private val ctx = root.context
    private val dp = ctx.resources.displayMetrics.density
    private fun c(id: Int) = ctx.getColor(id)
    private fun px(v: Int) = (v * dp).toInt()
    private fun <T : View> v(id: Int): T = root.findViewById(id)
    private val search: EditText = v(R.id.search)
    private val count: TextView = v(R.id.pickerCount)
    private val done: TextView = v(R.id.pickerDone)
    private var type: String? = "Masjid"
    private var shown: List<DirEntry> = emptyList()
    private var saved: Set<String> = emptySet()
    private var pinned: Set<String> = emptySet()   // listed first (chosen before the list opened)
    private var setup = false
    private val chosen = LinkedHashMap<String, DirEntry>()
    private val io = Executors.newSingleThreadExecutor()

    private val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val row = (convert as? LinearLayout) ?: newRow()
            val e = shown[i]
            val texts = row.getChildAt(0) as LinearLayout
            val picked = setup && e.mount in chosen
            (texts.getChildAt(0) as TextView).apply {
                text = tidy(e.name); setTextColor(c(if (picked) R.color.gold else R.color.ink))
            }
            (texts.getChildAt(1) as TextView).text = e.location.ifBlank { typeLabel(e.type) }
            (row.getChildAt(1) as TextView).apply {
                when {
                    !setup && e.mount in saved -> { text = "Saved"; setTextColor(c(R.color.muted)); visibility = View.VISIBLE }
                    e.mount in Bus.liveMounts -> { text = "● Live"; setTextColor(c(R.color.live)); visibility = View.VISIBLE }
                    else -> visibility = View.GONE
                }
            }
            (row.getChildAt(2) as ImageView).apply {
                visibility = if (setup) View.VISIBLE else View.GONE
                setImageResource(if (picked) R.drawable.ic_check else R.drawable.ic_todo)
                imageTintList = ColorStateList.valueOf(c(if (picked) R.color.gold else R.color.faint))
            }
            row.contentDescription = tidy(e.name) + if (picked) ", selected" else ""
            return row
        }
    }

    init {
        Seg(v(R.id.segType), listOf("Masjid" to "Masjids", "Aalim" to "Ulema", "Institution" to "Other")) {
            type = it; filter()
        }.select("Masjid")
        v<View>(R.id.pickerBack).setOnClickListener { onBack() }
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = filter()
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        v<ListView>(R.id.results).apply {
            adapter = this@PickerUi.adapter
            setOnItemClickListener { _, _, i, _ -> if (setup) toggle(shown[i]) else onPick(shown[i]) }
        }
        done.setOnClickListener { if (chosen.isNotEmpty()) onSetupDone(chosen.values.toList()) }
    }

    private fun toggle(e: DirEntry) {
        if (chosen.remove(e.mount) == null) {
            if (chosen.size >= MAX_FAVS) {
                Toast.makeText(ctx, "You can choose up to $MAX_FAVS. Untick one first.", Toast.LENGTH_SHORT).show(); return
            }
            chosen[e.mount] = e
        }
        adapter.notifyDataSetChanged(); updateDone()
    }

    private fun updateDone() {
        val n = chosen.size
        done.text = when (n) { 0 -> "Choose at least one"; 1 -> "Continue with 1 masjid"; else -> "Continue with $n masjids" }
        done.alpha = if (n == 0) 0.45f else 1f
    }

    /** "Masjid Noor, Stanger, Kzn, RSA" → "Masjid Noor, Stanger" */
    private fun tidy(n: String): String {
        val parts = n.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return (parts.take(1) + parts.drop(1).filter { it.length > 3 }).joinToString(", ").ifBlank { n }
    }

    private fun typeLabel(t: String) = when (t) { "Aalim" -> "Ulema"; "Institution" -> "Institution"; else -> "Masjid" }

    private fun newRow() = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(64); setPadding(0, px(8), 0, px(8))
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(ctx).apply { textSize = 16f; setTextColor(c(R.color.ink)) })
            addView(TextView(ctx).apply {
                textSize = 13f; setTextColor(c(R.color.muted)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            })
        })
        addView(TextView(ctx).apply { textSize = 13f; typeface = MEDIUM; setPadding(px(10), 0, 0, 0) })
        addView(ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(px(24), px(24)).apply { marginStart = px(12) }
        })
    }

    private fun mode(setup: Boolean) {
        this.setup = setup
        v<TextView>(R.id.pickerTitle).text = if (setup) "Choose your masjids" else "Add a masjid"
        v<View>(R.id.pickerBack).visibility = if (setup) View.GONE else View.VISIBLE
        v<TextView>(R.id.pickerHint).apply {
            visibility = if (setup) View.VISIBLE else View.GONE
            text = "Assalamu alaikum! Step 1 of 2 · Tick the masjids you want to hear, up to $MAX_FAVS. You can change them later."
        }
        done.visibility = if (setup) View.VISIBLE else View.GONE
        search.setText("")
        refreshLive()
    }

    /** Add one masjid; [saved] are the mounts already in My masjids. */
    fun open(saved: Set<String>) {
        this.saved = saved; pinned = emptySet()
        mode(false)
    }

    /** First start: choose up to four; [already] are ticked to begin with. */
    fun openSetup(already: List<DirEntry>) {
        chosen.clear(); already.take(MAX_FAVS).forEach { chosen[it.mount] = it }
        pinned = chosen.keys.toSet()
        mode(true); updateDone()
    }

    /** Find out what's live right now, so the list can show it. */
    private fun refreshLive() {
        filter()
        io.execute {
            runCatching { LiveStatus.liveMounts(LiveStatus.fetch()) }.onSuccess { m ->
                Bus.liveMounts = m; root.post { filter() }
            }
        }
    }

    private fun filter() {
        val all = Directory.all(ctx)
        shown = Directory.search(all, search.text.toString(), type).sortedWith(
            compareByDescending<DirEntry> { it.mount in pinned }
                .thenByDescending { it.mount in Bus.liveMounts }
                .thenBy { it.name.lowercase() })
        val live = shown.count { it.mount in Bus.liveMounts }
        count.text = "${shown.size} found" + if (live > 0) " · $live live now" else ""
        adapter.notifyDataSetChanged()
    }
}
