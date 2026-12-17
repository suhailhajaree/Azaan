package app.azaan

import org.json.JSONArray
import org.json.JSONObject

/** A live broadcast. [urls] are the same stream from different servers, tried in turn. */
data class Live(val urls: List<String>, val start: String, val mount: String) {
    val key get() = "$mount|$start"
}

/** Reads Livemasjid's public Icecast status feed and finds a masjid's live mount. */
object LiveStatus {
    private const val STATUS = "https://www.livemasjid.com/api/status-json.xsl"

    /** The whole status feed (all masjids at once); throws when it can't be reached. */
    fun fetch(): String = TimesRepo.get(STATUS, 8000)

    /** Every mount that is broadcasting right now. */
    fun liveMounts(json: String): Set<String> {
        val ice = JSONObject(json).optJSONObject("icestats") ?: return emptySet()
        val src = ice.opt("source") ?: return emptySet()
        val list = if (src is JSONArray) (0 until src.length()).mapNotNull { src.optJSONObject(it) } else listOfNotNull(src as? JSONObject)
        return list.filter { !it.isNull("stream_start") }
            .map { it.optString("listenurl").substringAfterLast('/').substringBeforeLast('.') }.toSet()
    }

    fun find(json: String, mount: String): Live? {
        val ice = JSONObject(json).optJSONObject("icestats") ?: return null
        val src = ice.opt("source") ?: return null
        val list = when (src) {
            is JSONArray -> (0 until src.length()).mapNotNull { src.optJSONObject(it) }
            is JSONObject -> listOf(src)
            else -> emptyList()
        }
        var file: String? = null; var start = ""
        for (s in list) {
            val url = s.optString("listenurl", ""); if (url.isEmpty() || s.isNull("stream_start")) continue
            val f = url.substringAfterLast('/')
            if (f.substringBeforeLast('.') != mount && f != mount) continue
            val mp3 = s.optString("server_type", "").contains("mpeg", true)
            if (file == null || mp3) { file = f; start = s.optString("stream_start", "") }
        }
        file ?: return null
        // Secure relay first, then the origin server, then the plain address Livemasjid publishes for media players.
        return Live(listOf("https://relay.livemasjid.com:8443/$file", "https://livemasjid.com:8443/$file",
            "http://livemasjid.com:8000/$file"), start, mount)
    }
}
