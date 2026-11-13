package br.com.rotalivre.data

import br.com.rotalivre.engine.LatLng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Place(val name: String, val detail: String, val location: LatLng)

/**
 * Busca de endereço pela Mapbox Geocoding API v6 (uso temporário, resultado não é armazenado).
 * Tudo Mapbox: os termos do Google proíbem usar Places/Geocoding do Google sobre mapa de terceiros.
 */
class GeocodingClient(private val accessToken: String) {

    suspend fun search(query: String, near: LatLng?): List<Place> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query, "UTF-8")
        val proximity = near?.let { "&proximity=${it.lng},${it.lat}" } ?: ""
        // Caixa aproximada da Grande São Paulo, para não sugerir endereços de outros estados.
        val bbox = "&bbox=-47.20,-24.10,-46.10,-23.20"
        val url = URL(
            "https://api.mapbox.com/search/geocode/v6/forward?q=$q&country=br&language=pt" +
                "&limit=6&autocomplete=true$proximity$bbox&access_token=$accessToken",
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("Busca de endereço falhou (HTTP $code)")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val features = JSONObject(body).optJSONArray("features") ?: return@withContext emptyList()
            (0 until features.length()).mapNotNull { i ->
                val f = features.getJSONObject(i)
                val coords = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return@mapNotNull null
                val props = f.optJSONObject("properties")
                val name = props?.optString("name").orEmpty()
                val detail = props?.optString("place_formatted").orEmpty()
                Place(
                    name = name.ifBlank { props?.optString("full_address").orEmpty() },
                    detail = detail,
                    location = LatLng(coords.getDouble(1), coords.getDouble(0)),
                )
            }
        } finally {
            conn.disconnect()
        }
    }
}
