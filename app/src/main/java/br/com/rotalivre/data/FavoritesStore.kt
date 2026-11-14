package br.com.rotalivre.data

import android.content.Context
import br.com.rotalivre.engine.Geo
import br.com.rotalivre.engine.LatLng
import org.json.JSONArray
import org.json.JSONObject

/**
 * Favoritos salvos só no aparelho (SharedPreferences + JSON do próprio Android, sem dependências).
 * Cada favorito guarda nome, endereço (detalhe) e coordenadas.
 *
 * Migração: o endereço "Casa" da versão anterior (chaves casa_*) vira o favorito "Casa".
 * As chaves antigas só são apagadas depois que a lista nova foi gravada com sucesso.
 */
class FavoritesStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    init {
        migrateLegacyHome()
    }

    fun load(): List<Place> {
        val raw = prefs.getString(KEY_LIST, null) ?: return emptyList()
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val o = array.optJSONObject(i) ?: return@mapNotNull null
                if (!o.has("lat") || !o.has("lng")) return@mapNotNull null
                Place(
                    name = o.optString("name"),
                    detail = o.optString("detail"),
                    location = LatLng(o.getDouble("lat"), o.getDouble("lng")),
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Adiciona no topo. Devolve false se já existe um favorito no mesmo ponto. */
    fun add(place: Place): Boolean {
        val current = load()
        if (current.any { isSamePlace(it, place) }) return false
        return write(listOf(place) + current)
    }

    fun remove(place: Place): Boolean {
        val current = load()
        val updated = current.filterNot { isSamePlace(it, place) && it.name == place.name }
        return updated.size != current.size && write(updated)
    }

    private fun write(places: List<Place>): Boolean {
        val array = JSONArray()
        places.forEach { p ->
            array.put(
                JSONObject()
                    .put("name", p.name)
                    .put("detail", p.detail)
                    .put("lat", p.location.lat)
                    .put("lng", p.location.lng),
            )
        }
        // commit() (síncrono) para saber se gravou; usado também pela migração.
        return prefs.edit().putString(KEY_LIST, array.toString()).commit()
    }

    private fun migrateLegacyHome() {
        if (!prefs.contains(LEGACY_LAT) || !prefs.contains(LEGACY_LNG)) return
        val lat = java.lang.Double.longBitsToDouble(prefs.getLong(LEGACY_LAT, 0L))
        val lng = java.lang.Double.longBitsToDouble(prefs.getLong(LEGACY_LNG, 0L))
        val oldName = prefs.getString(LEGACY_NAME, null).orEmpty()
        val oldDetail = prefs.getString(LEGACY_DETAIL, null).orEmpty()
        val address = listOf(oldName, oldDetail).filter { it.isNotBlank() }.joinToString(", ")
        val home = Place(name = "Casa", detail = address, location = LatLng(lat, lng))
        val current = load()
        val saved = current.any { isSamePlace(it, home) } || write(listOf(home) + current)
        if (saved) {
            prefs.edit().remove(LEGACY_NAME).remove(LEGACY_DETAIL).remove(LEGACY_LAT).remove(LEGACY_LNG).apply()
        }
    }

    private fun isSamePlace(a: Place, b: Place) =
        Geo.haversineMeters(a.location, b.location) <= SAME_PLACE_METERS

    private companion object {
        // Mesmo arquivo usado pelo Casa da versão anterior (HomeStore), para a migração.
        const val PREFS = "rota_livre_favoritos"
        const val KEY_LIST = "favoritos_json"
        const val LEGACY_NAME = "casa_nome"
        const val LEGACY_DETAIL = "casa_detalhe"
        const val LEGACY_LAT = "casa_lat"
        const val LEGACY_LNG = "casa_lng"
        const val SAME_PLACE_METERS = 15.0
    }
}
