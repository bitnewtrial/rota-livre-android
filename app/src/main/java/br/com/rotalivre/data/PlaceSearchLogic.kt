package br.com.rotalivre.data

import br.com.rotalivre.engine.Geo
import br.com.rotalivre.engine.LatLng
import java.util.Locale
import java.util.UUID

/**
 * Lógica da busca de destinos (Kotlin puro, testável na JVM).
 *
 * Duas fontes Mapbox:
 * - Geocoding v6: ruas e endereços com número (busca de antes, sem mudança). Já traz coordenadas.
 * - Search Box: estabelecimentos (POI). Fluxo /suggest (sem coordenadas) + /retrieve (coordenadas),
 *   na mesma sessão (session_token). Cobrança por sessão.
 *
 * Termos da Mapbox: dados da Search Box são de uso temporário; não podem ser guardados
 * (Favoritos) sem contrato. O Brasil não está na lista de geografias oficialmente suportadas
 * pela Search Box: a cobertura em São Paulo existe, mas não é garantida.
 */
sealed class SearchItem {
    abstract val name: String
    abstract val detail: String

    /** Endereço da Geocoding v6: pronto para usar. */
    data class Address(val place: Place) : SearchItem() {
        override val name get() = place.name
        override val detail get() = place.detail
    }

    /** Estabelecimento da Search Box: precisa do /retrieve para ter coordenadas. */
    data class Poi(
        val mapboxId: String,
        override val name: String,
        /** Endereço do estabelecimento, como veio da API. */
        val address: String,
        /** Distância em metros informada pela API (pode faltar). */
        val distanceMeters: Double?,
    ) : SearchItem() {
        override val detail get() = PlaceSearchLogic.poiDetail(address, distanceMeters)
    }
}

/** Ponto de acesso para roteamento informado pelo /retrieve. */
data class RoutablePoint(val name: String, val location: LatLng)

/** Resultado do /retrieve já interpretado. */
data class RetrievedPoi(
    val name: String,
    val address: String,
    val location: LatLng,
    val routablePoints: List<RoutablePoint>,
)

sealed class PoiDestination {
    /** [destination]: ponto de acesso (se houver e for coerente) ou o próprio ponto do local. */
    data class Ok(val place: Place, val usedRoutablePoint: Boolean, val routableOffsetMeters: Double?) : PoiDestination()
    data class OutOfArea(val location: LatLng) : PoiDestination()
}

/**
 * Sessão da Search Box. Um token por busca interativa: as sugestões enquanto o usuário digita e o
 * /retrieve final usam o mesmo token. A Mapbox encerra a sessão no /retrieve, após 50 /suggest
 * ou após 180 s sem /retrieve; aqui o token é trocado nesses mesmos pontos.
 */
class SearchSessionTokens(
    private val newToken: () -> String = { UUID.randomUUID().toString() },
) {
    private var token: String? = null
    private var suggestCount = 0
    private var lastUseMillis = 0L

    /** Token para um /suggest. */
    @Synchronized
    fun forSuggest(nowMillis: Long): String {
        val current = token
        val expired = current == null || suggestCount >= MAX_SUGGESTS || nowMillis - lastUseMillis > MAX_IDLE_MS
        val t = if (expired) newToken().also { token = it; suggestCount = 0 } else current!!
        suggestCount++
        lastUseMillis = nowMillis
        return t
    }

    /** Token para o /retrieve: o da sessão em curso (ou um novo, se não houver). A sessão termina aqui. */
    @Synchronized
    fun forRetrieve(): String {
        val t = token ?: newToken()
        end()
        return t
    }

    /** Encerra a sessão local (ex.: o usuário escolheu um endereço da outra fonte). */
    @Synchronized
    fun end() {
        token = null
        suggestCount = 0
    }

    companion object {
        const val MAX_SUGGESTS = 50
        /** Um pouco abaixo dos 180 s da Mapbox, para não usar um token que ela já encerrou. */
        const val MAX_IDLE_MS = 170_000L
    }
}

object PlaceSearchLogic {
    /** Caixa aproximada da Grande São Paulo (a mesma da busca de endereços). */
    const val BBOX = "-47.20,-24.10,-46.10,-23.20"
    private const val MIN_LNG = -47.20
    private const val MIN_LAT = -24.10
    private const val MAX_LNG = -46.10
    private const val MAX_LAT = -23.20

    /** Distância máxima aceita entre o local e o ponto de acesso indicado pela Mapbox. */
    const val MAX_ROUTABLE_OFFSET_METERS = 600.0

    const val MAX_TOTAL = 8
    /** Quantos lugares reservar para a fonte secundária, se ela tiver resultados. */
    const val MIN_SECONDARY = 2

    private val ADDRESS_PREFIX = Regex(
        // Palavra de logradouro no início, com ou sem ponto, seguida de espaço ("R. X", "Av X", "Rua X").
        "^(rua|r|av|avenida|al|alameda|travessa|tv|estrada|estr|praça|praca|pça|rodovia|rod|largo|viela|viaduto|ladeira|cep)\\.?(\\s|$)",
        RegexOption.IGNORE_CASE,
    )

    /** Parece endereço (rua, avenida… ou tem número): endereços vêm primeiro. */
    fun looksLikeAddress(query: String): Boolean {
        val q = query.trim()
        return q.any { it.isDigit() } || ADDRESS_PREFIX.containsMatchIn(q)
    }

    /**
     * Junta as duas fontes numa lista só. A fonte principal depende do texto digitado;
     * a secundária sempre ganha alguns lugares, para a pessoa ter as duas opções à vista.
     */
    fun merge(query: String, pois: List<SearchItem.Poi>, addresses: List<SearchItem.Address>, max: Int = MAX_TOTAL): List<SearchItem> {
        val addressFirst = looksLikeAddress(query)
        val primary: List<SearchItem> = if (addressFirst) addresses else pois
        val secondary: List<SearchItem> = if (addressFirst) pois else addresses
        val reserve = minOf(MIN_SECONDARY, secondary.size)
        val takePrimary = minOf(primary.size, max - reserve)
        val result = primary.take(takePrimary) + secondary.take(max - takePrimary)
        return result.take(max)
    }

    fun inSearchArea(p: LatLng): Boolean = p.lng in MIN_LNG..MAX_LNG && p.lat in MIN_LAT..MAX_LAT

    /**
     * Destino de rota para um estabelecimento: o ponto de acesso mais próximo do local, se estiver a
     * até [MAX_ROUTABLE_OFFSET_METERS]; senão, o próprio ponto do local. Fora da Grande SP: recusado.
     */
    fun destinationFor(poi: RetrievedPoi): PoiDestination {
        if (!inSearchArea(poi.location)) return PoiDestination.OutOfArea(poi.location)
        val nearest = poi.routablePoints
            .filter { inSearchArea(it.location) }
            .map { it to Geo.haversineMeters(poi.location, it.location) }
            .minByOrNull { it.second }
        val useRoutable = nearest != null && nearest.second <= MAX_ROUTABLE_OFFSET_METERS
        val location = if (useRoutable) nearest!!.first.location else poi.location
        return PoiDestination.Ok(
            place = Place(name = poi.name, detail = poi.address, location = location),
            usedRoutablePoint = useRoutable,
            routableOffsetMeters = nearest?.second,
        )
    }

    fun poiDetail(address: String, distanceMeters: Double?): String {
        val distance = distanceMeters?.let { formatDistance(it) }
        return listOf(address, distance.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
    }

    /** "850 m", "3,2 km", "12 km". */
    fun formatDistance(meters: Double): String = when {
        meters < 1000 -> "${(meters / 10).toInt() * 10} m"
        meters < 10_000 -> String.format(Locale.forLanguageTag("pt-BR"), "%.1f km", meters / 1000)
        else -> "${(meters / 1000).toInt()} km"
    }
}
