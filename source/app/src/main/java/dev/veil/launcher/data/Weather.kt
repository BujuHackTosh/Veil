package dev.veil.launcher.data

import android.content.Context
import dev.veil.launcher.BuildConfig
import org.json.JSONObject
import java.net.URLEncoder
import kotlin.math.roundToInt

/**
 * Current weather from Open-Meteo: free, no account, no API key. The location is either a city picked on
 * the TV (saved in app storage) or the default city from keys.properties. No device location or IP
 * geolocation is used.
 */
class Weather(context: Context) {
    enum class Kind { CLEAR, PARTLY, CLOUDY, FOG, DRIZZLE, RAIN, SNOW, THUNDER }
    data class Now(val celsius: Double, val kind: Kind, val isDay: Boolean, val fahrenheit: Boolean = false) {
        /** "21°" in the chosen unit. */
        val degrees: String get() = "${(if (fahrenheit) celsius * 9 / 5 + 32 else celsius).roundToInt()}°"
    }
    /** [country] is the ISO country code ("NO", "US"), or "" if unknown. */
    data class Place(val name: String, val region: String, val lat: Double, val lon: Double, val country: String = "")

    private val prefs = context.getSharedPreferences("weather", Context.MODE_PRIVATE)
    private val defaultCity = BuildConfig.WEATHER_CITY.trim()

    /**
     * °F or °C: chosen in the Veil menu; until then, what the weather location's country uses (not the TV's
     * language: a TV set to US English far from the US still wants °C). No location or unknown country: °C.
     */
    var fahrenheit: Boolean
        get() = if (prefs.contains("fahrenheit")) prefs.getBoolean("fahrenheit", false)
            else prefs.getString(if (hasOverride) "override_cc" else "cc", null) in FAHRENHEIT_REGIONS
        set(value) { prefs.edit().putBoolean("fahrenheit", value).apply() }

    val hasOverride: Boolean get() = prefs.contains("override_name")
    val enabled: Boolean get() = hasOverride || defaultCity.isNotEmpty()
    val defaultName: String get() = defaultCity

    /** Name of the place the weather is for. */
    val placeName: String?
        get() = prefs.getString("override_name", null) ?: defaultCity.takeIf { it.isNotEmpty() }

    fun setOverride(place: Place) {
        prefs.edit().putString("override_name", place.name)
            .putFloat("override_lat", place.lat.toFloat()).putFloat("override_lon", place.lon.toFloat())
            .putString("override_cc", place.country).apply()
    }

    fun clearOverride() {
        prefs.edit().remove("override_name").remove("override_lat").remove("override_lon").remove("override_cc").apply()
    }

    fun current(): Now? {
        if (!enabled) return null
        val (lat, lon) = location() ?: return null
        val (code, text) = runCatching {
            Http.call(
                "GET",
                "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                    "&current=temperature_2m,weather_code,is_day&temperature_unit=celsius",
            )
        }.getOrNull() ?: return null
        if (code != 200) return null
        val c = JSONObject(text).obj("current") ?: return null
        return Now(
            celsius = c.optDouble("temperature_2m"),
            kind = kindOf(c.optInt("weather_code")),
            isDay = c.optInt("is_day", 1) == 1,
            fahrenheit = fahrenheit,
        )
    }

    private fun location(): Pair<Double, Double>? {
        if (hasOverride) {
            val lat = prefs.getFloat("override_lat", 0f).toDouble()
            val lon = prefs.getFloat("override_lon", 0f).toDouble()
            // Places picked before Veil kept the country: look it up once (the same name, nearest match).
            if (!prefs.contains("override_cc")) {
                search(prefs.getString("override_name", "") ?: "", 10)
                    .minByOrNull { (it.lat - lat) * (it.lat - lat) + (it.lon - lon) * (it.lon - lon) }
                    ?.let { prefs.edit().putString("override_cc", it.country).apply() }
            }
            return lat to lon
        }
        // Default city → coordinates + country, cached so the lookup only happens once per city.
        if (prefs.getString("city", null) == defaultCity && prefs.contains("cc")) {
            return prefs.getFloat("lat", 0f).toDouble() to prefs.getFloat("lon", 0f).toDouble()
        }
        val p = search(defaultCity, 1).firstOrNull() ?: return null
        prefs.edit().putString("city", defaultCity).putFloat("lat", p.lat.toFloat()).putFloat("lon", p.lon.toFloat())
            .putString("cc", p.country).apply()
        return p.lat to p.lon
    }

    companion object {
        /** Countries that use °F day to day. */
        private val FAHRENHEIT_REGIONS = setOf("US", "LR", "BS", "BZ", "KY", "PW", "FM", "MH", "PR", "GU", "VI", "AS", "MP")

        /** City search via Open-Meteo's geocoding API. */
        fun search(query: String, count: Int = 6): List<Place> {
            if (query.isBlank()) return emptyList()
            val q = URLEncoder.encode(query.trim(), "UTF-8")
            val (code, text) = runCatching {
                Http.call("GET", "https://geocoding-api.open-meteo.com/v1/search?name=$q&count=$count&language=en&format=json")
            }.getOrNull() ?: return emptyList()
            if (code != 200) return emptyList()
            val arr = JSONObject(text).optJSONArray("results") ?: return emptyList()
            return (0 until arr.length()).map { i ->
                val r = arr.getJSONObject(i)
                Place(
                    name = r.str("name") ?: "?",
                    region = listOfNotNull(r.str("admin1"), r.str("country")).distinct().joinToString(", "),
                    lat = r.optDouble("latitude"),
                    lon = r.optDouble("longitude"),
                    country = r.str("country_code")?.uppercase() ?: "",
                )
            }
        }

        /** WMO weather interpretation codes. */
        private fun kindOf(code: Int) = when (code) {
            0 -> Kind.CLEAR
            1, 2 -> Kind.PARTLY
            3 -> Kind.CLOUDY
            45, 48 -> Kind.FOG
            in 51..57 -> Kind.DRIZZLE
            in 61..67, in 80..82 -> Kind.RAIN
            in 71..77, 85, 86 -> Kind.SNOW
            in 95..99 -> Kind.THUNDER
            else -> Kind.CLOUDY
        }
    }
}
