package dev.hermeshome.app.net

import dev.hermeshome.app.core.Hub
import dev.hermeshome.app.core.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import kotlin.math.roundToInt

/** Weather from a Home Assistant entity, otherwise from Open-Meteo for a place the user typed in. */
object Weather {
    data class Now(val temp: Int, val kind: String, val text: String, val high: Int? = null, val low: Int? = null, val rain: Int? = null)

    val now = MutableStateFlow<Now?>(null)
    private var started = false
    private var cached = ""
    private var lat = 0.0
    private var lon = 0.0

    fun start() {
        if (started) return
        started = true
        Hub.scope.launch(Dispatchers.IO) {
            var last = 0L; var place = ""
            while (true) {
                val e = Hub.entities.value[Prefs.haWeather] ?: Hub.entities.value.values.firstOrNull { it.domain == "weather" }
                if (e != null && e.attrs.has("temperature")) {
                    now.value = Now(e.attrs.optDouble("temperature").roundToInt(), haKind(e.state), haText(e.state))
                } else if (Prefs.weatherPlace.isNotBlank() && (System.currentTimeMillis() - last > 30 * 60_000 || place != Prefs.weatherPlace)) {
                    place = Prefs.weatherPlace; last = System.currentTimeMillis()
                    runCatching { fetch(place) }.onFailure { Hub.note("Wetter: ${it.message}"); last -= 25 * 60_000 }
                }
                delay(15_000)
            }
        }
    }

    private fun get(url: okhttp3.HttpUrl) = JSONObject(Net.http.newCall(Request.Builder().url(url).build()).execute().use { it.body!!.string() })

    private fun fetch(place: String) {
        if (cached != place) {
            val r = get("https://geocoding-api.open-meteo.com/v1/search".toHttpUrl().newBuilder().addQueryParameter("name", place).addQueryParameter("count", "1").addQueryParameter("language", "de").build())
            val g = r.getJSONArray("results").getJSONObject(0)
            lat = g.getDouble("latitude"); lon = g.getDouble("longitude"); cached = place
        }
        val f = get("https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder().addQueryParameter("latitude", "%.2f".format(java.util.Locale.US, lat)).addQueryParameter("longitude", "%.2f".format(java.util.Locale.US, lon))
            .addQueryParameter("current", "temperature_2m,weather_code").addQueryParameter("daily", "temperature_2m_max,temperature_2m_min,precipitation_probability_max")
            .addQueryParameter("timezone", "auto").addQueryParameter("forecast_days", "1").build())
        val c = f.getJSONObject("current"); val d = f.getJSONObject("daily")
        val code = c.getInt("weather_code")
        now.value = Now(c.getDouble("temperature_2m").roundToInt(), wmoKind(code), wmoText(code),
            d.getJSONArray("temperature_2m_max").getDouble(0).roundToInt(), d.getJSONArray("temperature_2m_min").getDouble(0).roundToInt(), d.getJSONArray("precipitation_probability_max").optInt(0))
    }

    private fun wmoKind(c: Int) = when (c) { 0, 1 -> "sun"; 2 -> "partly"; 3 -> "cloud"; 45, 48 -> "fog"; in 71..77, 85, 86 -> "snow"; in 95..99 -> "storm"; else -> "rain" }
    private fun wmoText(c: Int) = when (c) { 0 -> "Klar"; 1 -> "Überwiegend klar"; 2 -> "Teils bewölkt"; 3 -> "Bedeckt"; 45, 48 -> "Nebel"; in 51..57 -> "Nieselregen"; in 61..67 -> "Regen"; in 71..77 -> "Schnee"; in 80..82 -> "Schauer"; 85, 86 -> "Schneeschauer"; in 95..99 -> "Gewitter"; else -> "" }
    private fun haKind(s: String) = when (s) { "sunny", "clear-night" -> "sun"; "partlycloudy" -> "partly"; "fog" -> "fog"; "snowy", "snowy-rainy" -> "snow"; "lightning", "lightning-rainy" -> "storm"; "rainy", "pouring", "hail" -> "rain"; else -> "cloud" }
    private fun haText(s: String) = when (s) { "sunny" -> "Sonnig"; "clear-night" -> "Klar"; "partlycloudy" -> "Teils bewölkt"; "cloudy" -> "Bewölkt"; "fog" -> "Nebel"; "rainy" -> "Regen"; "pouring" -> "Starkregen"; "snowy" -> "Schnee"; "snowy-rainy" -> "Schneeregen"; "lightning", "lightning-rainy" -> "Gewitter"; "windy", "windy-variant" -> "Windig"; "hail" -> "Hagel"; else -> "" }
}
