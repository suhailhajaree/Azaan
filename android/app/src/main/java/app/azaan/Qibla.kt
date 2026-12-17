package app.azaan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Direction and distance to the Ka'bah. */
object QiblaMath {
    private const val KAABA_LAT = 21.4225
    private const val KAABA_LNG = 39.8262

    /** Degrees from true north, 0..360. */
    fun bearing(lat: Double, lng: Double): Double {
        val p1 = Math.toRadians(lat); val p2 = Math.toRadians(KAABA_LAT)
        val dl = Math.toRadians(KAABA_LNG - lng)
        val b = Math.toDegrees(atan2(sin(dl) * cos(p2), cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)))
        return (b + 360) % 360
    }

    fun km(lat: Double, lng: Double): Double {
        val dp = Math.toRadians(KAABA_LAT - lat); val dl = Math.toRadians(KAABA_LNG - lng)
        val a = sin(dp / 2).let { it * it } + cos(Math.toRadians(lat)) * cos(Math.toRadians(KAABA_LAT)) * sin(dl / 2).let { it * it }
        return 6371 * 2 * atan2(sqrt(a), sqrt(1 - a))
    }

    fun compass(deg: Double): String = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[(((deg + 22.5) % 360) / 45).toInt()]
}

/** The compass dial: turns with the phone; the Ka'bah marker sits at the qibla direction. */
class QiblaView(ctx: Context, attrs: AttributeSet?) : View(ctx, attrs) {
    var heading = 0f        // where the top of the phone points, degrees from true north
        set(v) { field = v; invalidate() }
    var qibla: Float? = null
        set(v) { field = v; invalidate() }
    var facing = false
        set(v) { field = v; invalidate() }
    private val dp = resources.displayMetrics.density
    private val gold = ctx.col(R.color.gold); private val live = ctx.col(R.color.live)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = MEDIUM }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = min(width, height) / 2f - 22 * dp
        if (r <= 0) return
        val accent = if (facing) live else gold
        // Face
        fill.color = context.col(R.color.surface); c.drawCircle(cx, cy, r, fill)
        ring.strokeWidth = 2 * dp; ring.color = if (facing) live else context.col(R.color.stroke); c.drawCircle(cx, cy, r, ring)
        // Fixed pointer at the top: the way you're facing
        fill.color = accent
        path.reset(); path.moveTo(cx, cy - r - 16 * dp); path.lineTo(cx - 10 * dp, cy - r + 2 * dp); path.lineTo(cx + 10 * dp, cy - r + 2 * dp); path.close()
        c.drawPath(path, fill)

        c.save(); c.rotate(-heading, cx, cy)
        for (d in 0 until 360 step 5) {
            val major = d % 90 == 0; val mid = d % 30 == 0
            tick.color = context.col(if (major) R.color.ink else R.color.faint)
            tick.strokeWidth = (if (major) 3f else if (mid) 2f else 1.2f) * dp
            val len = (if (major) 16 else if (mid) 11 else 6) * dp
            val a = Math.toRadians(d.toDouble())
            c.drawLine(cx + (r - 6 * dp) * sin(a).toFloat(), cy - (r - 6 * dp) * cos(a).toFloat(),
                cx + (r - 6 * dp - len) * sin(a).toFloat(), cy - (r - 6 * dp - len) * cos(a).toFloat(), tick)
        }
        text.textSize = 18 * dp
        listOf("N" to 0, "E" to 90, "S" to 180, "W" to 270).forEach { (s, d) ->
            val a = Math.toRadians(d.toDouble()); val rr = r - 42 * dp
            text.color = context.col(if (s == "N") R.color.danger else R.color.muted)
            c.save(); c.rotate(d.toFloat(), cx + rr * sin(a).toFloat(), cy - rr * cos(a).toFloat())
            c.drawText(s, cx + rr * sin(a).toFloat(), cy - rr * cos(a).toFloat() + 6 * dp, text); c.restore()
        }
        qibla?.let { q ->
            val a = Math.toRadians(q.toDouble())
            // Line from the centre to the Ka'bah marker
            tick.color = accent; tick.strokeWidth = 4 * dp
            val rr = r - 92 * dp
            c.drawLine(cx, cy, cx + rr * sin(a).toFloat(), cy - rr * cos(a).toFloat(), tick)
            // The Ka'bah: a small black cube with a gold band, upright toward the centre
            val kx = cx + (rr + 18 * dp) * sin(a).toFloat(); val ky = cy - (rr + 18 * dp) * cos(a).toFloat()
            c.save(); c.rotate(q, kx, ky)
            fill.color = 0xFF000000.toInt(); c.drawRoundRect(kx - 15 * dp, ky - 15 * dp, kx + 15 * dp, ky + 15 * dp, 3 * dp, 3 * dp, fill)
            fill.color = accent; c.drawRect(kx - 15 * dp, ky - 8 * dp, kx + 15 * dp, ky - 4 * dp, fill)
            ring.strokeWidth = 1.5f * dp; ring.color = accent
            c.drawRoundRect(kx - 15 * dp, ky - 15 * dp, kx + 15 * dp, ky + 15 * dp, 3 * dp, 3 * dp, ring)
            c.restore()
        }
        c.restore()
        fill.color = accent; c.drawCircle(cx, cy, 7 * dp, fill)
    }
}

/** Drives the Qibla page from the phone's compass. */
class QiblaUi(private val root: View) : SensorEventListener {
    private val ctx = root.context
    private val dial: QiblaView = root.findViewById(R.id.qiblaDial)
    private val state: TextView = root.findViewById(R.id.qiblaState)
    private val hint: TextView = root.findViewById(R.id.qiblaHint)
    private val info: TextView = root.findViewById(R.id.qiblaInfo)
    private val sm = ctx.getSystemService(SensorManager::class.java)
    private val rot = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private var declination = 0f
    private var qibla: Double? = null
    private var smooth: Float? = null
    private var wasFacing = false
    private var lowAccuracy = false
    private val m = FloatArray(9); private val o = FloatArray(3)

    /** [here] is the user's position, or the masjid's when location isn't allowed ([placeName] says whose). */
    fun start(here: Pair<Double, Double>, placeName: String?) {
        val (lat, lng) = here
        val q = QiblaMath.bearing(lat, lng); qibla = q; dial.qibla = q.toFloat()
        declination = GeomagneticField(lat.toFloat(), lng.toFloat(), 0f, System.currentTimeMillis()).declination
        val km = QiblaMath.km(lat, lng).roundToInt()
        info.text = "Qibla is ${q.roundToInt()}° ${QiblaMath.compass(q)} · Makkah ${"%,d".format(km)} km away" +
            (placeName?.let { "\nUsing $it's location. Allow location for your exact spot." } ?: "") +
            "\nBeta: phone compasses can be off. Check it against a direction you know, and calibrate if needed."
        if (rot == null) {
            state.text = "${q.roundToInt()}° from north"
            hint.text = "This phone has no compass. Face ${QiblaMath.compass(q)}, ${q.roundToInt()}° clockwise from north."
            return
        }
        hint.text = "Hold your phone flat and turn until the Ka'bah is at the top."
        state.text = "Finding direction…"
        sm.registerListener(this, rot, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() { sm.unregisterListener(this); smooth = null; wasFacing = false }

    override fun onSensorChanged(e: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(m, e.values)
        SensorManager.getOrientation(m, o)
        val raw = ((Math.toDegrees(o[0].toDouble()).toFloat() + declination) + 360) % 360
        // Smooth the needle without spinning the long way round at north.
        val s = smooth?.let { prev -> var d = raw - prev; if (d > 180) d -= 360; if (d < -180) d += 360; (prev + d * 0.2f + 360) % 360 } ?: raw
        smooth = s; dial.heading = s
        val q = qibla ?: return
        var off = (q - s).toFloat(); if (off > 180) off -= 360; if (off < -180) off += 360
        val facing = abs(off) <= 4
        dial.facing = facing
        state.text = when {
            facing -> "You're facing qibla"
            off > 0 -> "Turn right ${abs(off).roundToInt()}°"
            else -> "Turn left ${abs(off).roundToInt()}°"
        }
        state.setTextColor(ctx.col(if (facing) R.color.live else R.color.ink))
        if (facing && !wasFacing) buzz()
        wasFacing = facing
        hint.text = if (lowAccuracy) "Compass needs calibrating: move your phone in a figure 8, away from metal and speakers."
            else "Hold your phone flat and turn until the Ka'bah is at the top."
    }

    override fun onAccuracyChanged(s: Sensor, accuracy: Int) {
        lowAccuracy = accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW
    }

    private fun buzz() {
        runCatching {
            val v = ctx.getSystemService(Vibrator::class.java)
            if (Build.VERSION.SDK_INT >= 29) v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            else v.vibrate(VibrationEffect.createOneShot(30, 120))
        }
    }
}
