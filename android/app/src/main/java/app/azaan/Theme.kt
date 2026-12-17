package app.azaan

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.util.TypedValue

/** The six looks. Colours live in res/values/themes.xml as theme attributes (pmBg, pmGold, ...). */
object Themes {
    class Look(val key: String, val name: String, val style: Int, val light: Boolean,
               val bg: Int, val card: Int, val accent: Int, val ink: Int)

    val ALL = listOf(
        Look("emerald", "Emerald Night", R.style.Theme_Azaan, false, 0xFF0A1411.toInt(), 0xFF182A24.toInt(), 0xFFE0B64F.toInt(), 0xFFF1F4F2.toInt()),
        Look("onyx", "Onyx & Gold", R.style.Theme_PM_Onyx, false, 0xFF000000.toInt(), 0xFF18181B.toInt(), 0xFFD8B46A.toInt(), 0xFFF5F3EE.toInt()),
        Look("dusk", "Fajr Dusk", R.style.Theme_PM_Dusk, false, 0xFF120E1C.toInt(), 0xFF2A1B3B.toInt(), 0xFFF2A97E.toInt(), 0xFFF6F1F7.toInt()),
        Look("ivory", "Ivory", R.style.Theme_PM_Ivory, true, 0xFFF7F6F2.toInt(), 0xFFFFFFFF.toInt(), 0xFF17704B.toInt(), 0xFF14221B.toInt()),
        Look("sandstone", "Sandstone", R.style.Theme_PM_Sandstone, true, 0xFFF4EDE2.toInt(), 0xFFFCF8F2.toInt(), 0xFFB4612C.toInt(), 0xFF33241A.toInt()),
        Look("iznik", "Iznik", R.style.Theme_PM_Iznik, true, 0xFFF4F6F8.toInt(), 0xFFFFFFFF.toInt(), 0xFF1E4FA8.toInt(), 0xFF0F1E3A.toInt()),
    )

    fun byKey(k: String) = ALL.firstOrNull { it.key == k } ?: ALL[0]

    fun phoneDark(ctx: Context) =
        ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** The look in use now: the chosen one, or with Automatic the day or night one to match the phone. */
    fun current(ctx: Context): Look {
        val p = Prefs(ctx)
        return byKey(if (!p.themeAuto) p.theme else if (phoneDark(ctx)) p.themeNight else p.themeDay)
    }

    fun apply(a: Activity) = a.setTheme(current(a).style)
}

private val ATTR = mapOf(
    R.color.bg to R.attr.pmBg, R.color.surface to R.attr.pmSurface, R.color.surface2 to R.attr.pmSurface2,
    R.color.stroke to R.attr.pmStroke, R.color.ink to R.attr.pmInk, R.color.muted to R.attr.pmMuted,
    R.color.faint to R.attr.pmFaint, R.color.gold to R.attr.pmGold, R.color.goldInk to R.attr.pmGoldInk,
    R.color.goldSoft to R.attr.pmGoldSoft, R.color.live to R.attr.pmLive, R.color.warn to R.attr.pmWarn,
    R.color.danger to R.attr.pmDanger)

/** A palette colour from the current theme (R.color ids name the slots); falls back to the default palette. */
fun Context.col(id: Int): Int {
    val attr = ATTR[id] ?: return getColor(id)
    val tv = TypedValue()
    return if (theme.resolveAttribute(attr, tv, true) && tv.type in TypedValue.TYPE_FIRST_COLOR_INT..TypedValue.TYPE_LAST_COLOR_INT) tv.data
        else getColor(id)
}
