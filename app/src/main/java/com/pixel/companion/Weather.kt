package com.pixel.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.roundToInt

data class DayForecast(val date: String, val code: Int, val max: Int, val min: Int, val rain: Int)

data class WeatherData(
    val place: String, val temp: Int, val feels: Int, val humidity: Int, val wind: Int, val code: Int,
    val rainToday: Int, val days: List<DayForecast>, val celsius: Boolean, val fetchedAt: Long
) {
    val unit get() = if (celsius) "°C" else "°F"
    val windUnit get() = if (celsius) "km/h" else "mph"
    val condition get() = WeatherService.describe(code)
    val isPrecip get() = WeatherService.isPrecip(code)

    fun headline() = "$temp$unit  $condition"
    fun details() = "Rain $rainToday%  ·  Wind $wind $windUnit  ·  Humidity $humidity%"

    fun spoken(): String {
        val d = days.firstOrNull()
        val hi = if (d != null) " Today's high is ${d.max} and the low is ${d.min}." else ""
        return "It's $temp degrees and ${condition.lowercase()} in $place, feels like $feels. " +
            "Humidity is $humidity percent, wind $wind $windUnit, and there's a $rainToday percent chance of rain today.$hi"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("place", place).put("temperature", temp).put("feels_like", feels).put("unit", if (celsius) "celsius" else "fahrenheit")
        .put("condition", condition).put("humidity_percent", humidity).put("wind", "$wind $windUnit")
        .put("rain_chance_today_percent", rainToday)
        .put("forecast", JSONArray().also { a -> days.forEach { a.put(JSONObject().put("date", it.date).put("condition", WeatherService.describe(it.code))
            .put("high", it.max).put("low", it.min).put("rain_chance_percent", it.rain)) } })
        .put("age_minutes", ((System.currentTimeMillis() - fetchedAt) / 60000).toInt())
}

data class Geo(val name: String, val lat: Double, val lon: Double, val country: String)

class WeatherService(private val ctx: Context, private val prefs: Prefs) {
    @Volatile var last: WeatherData? = loadCache()

    private fun loadCache(): WeatherData? = try {
        val s = prefs.weatherCache
        if (s.isEmpty()) null else {
            val o = JSONObject(s)
            parse(o.getJSONObject("raw"), o.getString("place"), o.getBoolean("celsius"), o.getLong("at"))
        }
    } catch (e: Exception) { null }

    /** Fetches the configured location and caches it for offline display. */
    fun refresh(): WeatherData {
        val raw = fetchRaw(prefs.lat.toDouble(), prefs.lon.toDouble(), prefs.celsius)
        val now = System.currentTimeMillis()
        val w = parse(raw, prefs.city, prefs.celsius, now)
        prefs.weatherCache = JSONObject().put("raw", raw).put("place", prefs.city).put("celsius", prefs.celsius).put("at", now).toString()
        last = w
        return w
    }

    /** One-off lookup for another place ("weather in Tokyo"). Not cached. */
    fun forPlace(name: String): WeatherData {
        val g = geocode(name) ?: throw java.io.IOException("Couldn't find a place called $name")
        return parse(fetchRaw(g.lat, g.lon, prefs.celsius), g.name, prefs.celsius, System.currentTimeMillis())
    }

    fun geocode(name: String): Geo? {
        val j = Http.getJson("https://geocoding-api.open-meteo.com/v1/search?name=${Http.enc(name)}&count=1&language=en&format=json")
        val r = j.optJSONArray("results")?.optJSONObject(0) ?: return null
        return Geo(r.optString("name", name), r.getDouble("latitude"), r.getDouble("longitude"), r.optString("country", ""))
    }

    private fun fetchRaw(lat: Double, lon: Double, celsius: Boolean): JSONObject {
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
            "&timezone=auto&forecast_days=5&temperature_unit=${if (celsius) "celsius" else "fahrenheit"}" +
            "&wind_speed_unit=${if (celsius) "kmh" else "mph"}"
        return Http.getJson(url)
    }

    private fun parse(j: JSONObject, place: String, celsius: Boolean, at: Long): WeatherData {
        val c = j.getJSONObject("current")
        val d = j.getJSONObject("daily")
        val times = d.getJSONArray("time")
        val days = (0 until times.length()).map { i ->
            DayForecast(times.getString(i), d.getJSONArray("weather_code").optInt(i, 0),
                d.getJSONArray("temperature_2m_max").optDouble(i, 0.0).roundToInt(),
                d.getJSONArray("temperature_2m_min").optDouble(i, 0.0).roundToInt(),
                d.getJSONArray("precipitation_probability_max").optInt(i, 0))
        }
        return WeatherData(place, c.getDouble("temperature_2m").roundToInt(), c.optDouble("apparent_temperature", c.getDouble("temperature_2m")).roundToInt(),
            c.optInt("relative_humidity_2m", 0), c.optDouble("wind_speed_10m", 0.0).roundToInt(), c.optInt("weather_code", 0),
            days.firstOrNull()?.rain ?: 0, days, celsius, at)
    }

    companion object {
        fun describe(code: Int): String = when (code) {
            0 -> "Clear"; 1 -> "Mostly clear"; 2 -> "Partly cloudy"; 3 -> "Overcast"
            45, 48 -> "Foggy"
            51, 53, 55 -> "Drizzle"; 56, 57 -> "Freezing drizzle"
            61 -> "Light rain"; 63 -> "Rain"; 65 -> "Heavy rain"; 66, 67 -> "Freezing rain"
            71 -> "Light snow"; 73 -> "Snow"; 75 -> "Heavy snow"; 77 -> "Snow grains"
            80, 81 -> "Rain showers"; 82 -> "Violent showers"; 85, 86 -> "Snow showers"
            95 -> "Thunderstorm"; 96, 99 -> "Thunderstorm with hail"
            else -> "Unknown"
        }
        fun isPrecip(code: Int) = code in 51..67 || code in 71..77 || code in 80..86 || code >= 95
        fun dayName(date: String): String = try {
            SimpleDateFormat("EEE", Locale.getDefault()).format(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date)!!)
        } catch (e: Exception) { date }
    }
}
