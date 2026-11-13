package br.com.rotalivre.data

import android.content.Context
import br.com.rotalivre.engine.Fair
import br.com.rotalivre.engine.FairCalendar
import br.com.rotalivre.engine.LatLng
import org.json.JSONArray
import java.util.Locale

/**
 * Carrega a base georreferenciada de feiras (`assets/feiras.json`, a mesma da versão web,
 * 975 registros com name, address, day, lat, lng). Normalização portada de `fairsSource.ts`.
 */
object FairRepository {
    @Volatile
    private var cache: List<Fair>? = null

    fun load(context: Context): List<Fair> {
        cache?.let { return it }
        val text = context.assets.open("feiras.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val array = JSONArray(text)
        val fairs = (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            val lat = o.optDouble("lat", Double.NaN)
            val lng = o.optDouble("lng", Double.NaN)
            Fair(
                id = "feira-$i",
                name = titleCase(o.optString("name").ifBlank { "Feira livre" }),
                address = titleCase(o.optString("address").ifBlank { "Endereço não informado" }),
                weekday = FairCalendar.parseWeekday(o.opt("day")),
                location = if (lat.isNaN() || lng.isNaN()) null else LatLng(lat, lng),
            )
        }
        cache = fairs
        return fairs
    }

    private fun titleCase(value: String): String =
        value.lowercase(Locale("pt", "BR")).split(Regex("\\s+")).joinToString(" ") { word ->
            if (word.length <= 2) word else word.replaceFirstChar { it.titlecase(Locale("pt", "BR")) }
        }
}
