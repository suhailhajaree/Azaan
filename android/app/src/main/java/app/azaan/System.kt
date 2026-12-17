package app.azaan

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import org.json.JSONObject
import java.util.concurrent.Executors

/** Phone connection, for the indicator on the dashboard. */
object Net {
    data class Status(val online: Boolean, val label: String, val bars: Int) // bars 0..3

    fun status(ctx: Context): Status {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return Status(false, "Offline", 0)
        val online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                @Suppress("DEPRECATION")
                val rssi = runCatching { ctx.applicationContext.getSystemService(WifiManager::class.java).connectionInfo.rssi }.getOrDefault(-70)
                val bars = when { rssi >= -60 -> 3; rssi >= -72 -> 2; else -> 1 }
                Status(online, "Wi-Fi", bars)
            }
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Status(online, "Mobile data", 3)
            else -> Status(online, if (online) "Online" else "Offline", if (online) 3 else 0)
        }
    }
}

/** The few things Android must allow so the adhaan always plays. */
object Setup {
    data class Step(val key: String, val title: String, val help: String, val done: Boolean, val action: String)

    private val isSamsung = Build.MANUFACTURER.equals("samsung", true)

    fun steps(ctx: Context, prefs: Prefs): List<Step> {
        val s = mutableListOf<Step>()
        val notif = (Build.VERSION.SDK_INT < 33 ||
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            ctx.getSystemService(android.app.NotificationManager::class.java).areNotificationsEnabled()
        s += Step("notif", "Notifications", "Shows that Pocket Masjid is waiting or playing, with a Stop button.", notif, "Allow")
        val battery = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
        s += Step("battery", "Run in the background", "Choose Allow so Android doesn't stop Pocket Masjid to save battery.", battery, "Allow")
        if (Build.VERSION.SDK_INT >= 31 && !ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms())
            s += Step("alarm", "Alarms on time", "Lets Pocket Masjid wake up just before each adhaan.", false, "Allow")
        if (isSamsung) {
            // Unrestricted on Samsung = not battery-optimised and not background-restricted; both are read from the phone.
            val restricted = Build.VERSION.SDK_INT >= 28 &&
                ctx.getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted
            val ok = battery && !restricted
            s += Step("samsung", "Samsung: battery Unrestricted",
                "Opens Pocket Masjid's app info. Tap Battery → Unrestricted, then come back. The tick appears by itself.",
                ok, "Open")
        }
        return s
    }

    fun remaining(ctx: Context, prefs: Prefs) = steps(ctx, prefs).count { !it.done }

    fun run(a: Activity, key: String) {
        when (key) {
            "notif" -> if (Build.VERSION.SDK_INT >= 33) a.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            "battery" -> open(a, Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${a.packageName}")),
                Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            "alarm" -> if (Build.VERSION.SDK_INT >= 31) open(a, Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${a.packageName}")))
            "samsung" -> open(a,
                Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${a.packageName}")))
        }
    }

    private fun open(a: Activity, vararg intents: Intent) {
        for (i in intents) if (runCatching { a.startActivity(i) }.isSuccess) return
    }
}

/** Checks the GitHub repo once a day for a newer APK. */
object Updates {
    private const val URL = "https://raw.githubusercontent.com/suhailhajaree/Azaan/main/version.json"
    private val io = Executors.newSingleThreadExecutor()

    fun installed(ctx: Context): Long = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    fun available(ctx: Context, prefs: Prefs) = prefs.latestCode > installed(ctx) && prefs.latestUrl.isNotBlank()

    fun check(ctx: Context) {
        val prefs = Prefs(ctx)
        if (System.currentTimeMillis() - prefs.updateCheckedAt < 24 * 3600_000L) return
        prefs.updateCheckedAt = System.currentTimeMillis()
        io.execute {
            runCatching {
                val o = JSONObject(TimesRepo.get(URL))
                prefs.latestCode = o.getInt("versionCode"); prefs.latestName = o.optString("versionName")
                prefs.latestUrl = o.optString("url"); Bus.notifyAll()
            }
        }
    }
}
