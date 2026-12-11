package br.com.rotalivre.data

import br.com.rotalivre.engine.LatLng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Mapbox Search Box API: busca de estabelecimentos por nome (POI), que a Geocoding v6 não oferece.
 *
 * Fluxo oficial: /suggest enquanto a pessoa digita (sem coordenadas) e /retrieve do item escolhido
 * (com coordenadas e pontos de acesso), com o mesmo session_token ([SearchSessionTokens]).
 * Mesmo token público já usado pelo app. Resultado de uso temporário: não é armazenado.
 */
class SearchBoxClient(
    private val accessToken: String,
    private val tokens: SearchSessionTokens = SearchSessionTokens(),
) {

    suspend fun suggest(query: String, near: LatLng?): List<SearchItem.Poi> = withContext(Dispatchers.IO) {
        val session = tokens.forSuggest(System.currentTimeMillis())
        val q = URLEncoder.encode(query, "UTF-8")
        val proximity = near?.let { "&proximity=${it.lng},${it.lat}" } ?: ""
        val url = "$BASE/suggest?q=$q&language=pt&country=BR&types=poi&limit=$LIMIT" +
            "&bbox=${PlaceSearchLogic.BBOX}$proximity&session_token=$session&access_token=$accessToken"
        val json = get(url)
        val suggestions = json.optJSONArray("suggestions") ?: return@withContext emptyList()
        (0 until suggestions.length()).mapNotNull { i ->
            val s = suggestions.optJSONObject(i) ?: return@mapNotNull null
            val id = s.optString("mapbox_id")
            val name = s.optString("name")
            if (id.isBlank() || name.isBlank()) return@mapNotNull null
            val address = s.optString("full_address").ifBlank {
                listOf(s.optString("address"), s.optString("place_formatted")).filter { it.isNotBlank() }.joinToString(", ")
            }
            SearchItem.Poi(
                mapboxId = id,
                name = name,
                address = address,
                distanceMeters = if (s.has("distance")) s.optDouble("distance").takeIf { !it.isNaN() } else null,
            )
        }
    }

    /** Coordenadas e pontos de acesso do estabelecimento escolhido. Encerra a sessão. */
    suspend fun retrieve(item: SearchItem.Poi): RetrievedPoi = withContext(Dispatchers.IO) {
        val session = tokens.forRetrieve()
        val id = URLEncoder.encode(item.mapboxId, "UTF-8")
        val json = get("$BASE/retrieve/$id?language=pt&session_token=$session&access_token=$accessToken")
        val feature = json.optJSONArray("features")?.optJSONObject(0)
            ?: throw IllegalStateException("Local sem dados na resposta")
        val props = feature.optJSONObject("properties")
        val coords = props?.optJSONObject("coordinates")
        val geometry = feature.optJSONObject("geometry")?.optJSONArray("coordinates")
        val location = when {
            coords != null && coords.has("latitude") && coords.has("longitude") ->
                LatLng(coords.getDouble("latitude"), coords.getDouble("longitude"))
            geometry != null && geometry.length() >= 2 -> LatLng(geometry.getDouble(1), geometry.getDouble(0))
            else -> throw IllegalStateException("Local sem coordenadas")
        }
        val routable = coords?.optJSONArray("routable_points")
        val points = if (routable == null) emptyList() else (0 until routable.length()).mapNotNull { i ->
            val p = routable.optJSONObject(i) ?: return@mapNotNull null
            if (!p.has("latitude") || !p.has("longitude")) return@mapNotNull null
            RoutablePoint(p.optString("name"), LatLng(p.getDouble("latitude"), p.getDouble("longitude")))
        }
        RetrievedPoi(
            name = props?.optString("name").orEmpty().ifBlank { item.name },
            address = props?.optString("full_address").orEmpty().ifBlank { item.address },
            location = location,
            routablePoints = points,
        )
    }

    /** A pessoa escolheu um endereço (outra fonte) ou limpou a busca: a próxima digitação abre outra sessão. */
    fun endSession() = tokens.end()

    private fun get(address: String): JSONObject {
        val conn = (URL(address).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
        }
        try {
            val code = conn.responseCode
            // Mensagem sem a URL: ela contém o token.
            if (code !in 200..299) throw IllegalStateException("Busca de estabelecimentos falhou (HTTP $code)")
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    private companion object {
        const val BASE = "https://api.mapbox.com/search/searchbox/v1"
        const val LIMIT = 6
    }
}
