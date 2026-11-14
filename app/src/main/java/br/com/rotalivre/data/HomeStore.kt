package br.com.rotalivre.data

import android.content.Context
import br.com.rotalivre.engine.LatLng

/**
 * Endereço favorito "Casa", salvo só no aparelho (SharedPreferences, sem dependências).
 * Guarda nome, detalhe e coordenadas de um resultado da busca escolhido pelo usuário.
 */
class HomeStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(): Place? {
        if (!prefs.contains(KEY_LAT) || !prefs.contains(KEY_LNG)) return null
        val lat = java.lang.Double.longBitsToDouble(prefs.getLong(KEY_LAT, 0L))
        val lng = java.lang.Double.longBitsToDouble(prefs.getLong(KEY_LNG, 0L))
        return Place(
            name = prefs.getString(KEY_NAME, null).orEmpty(),
            detail = prefs.getString(KEY_DETAIL, null).orEmpty(),
            location = LatLng(lat, lng),
        )
    }

    fun save(place: Place) {
        prefs.edit()
            .putString(KEY_NAME, place.name)
            .putString(KEY_DETAIL, place.detail)
            .putLong(KEY_LAT, java.lang.Double.doubleToRawLongBits(place.location.lat))
            .putLong(KEY_LNG, java.lang.Double.doubleToRawLongBits(place.location.lng))
            .apply()
    }

    private companion object {
        const val PREFS = "rota_livre_favoritos"
        const val KEY_NAME = "casa_nome"
        const val KEY_DETAIL = "casa_detalhe"
        const val KEY_LAT = "casa_lat"
        const val KEY_LNG = "casa_lng"
    }
}
