package br.com.rotalivre.engine

/**
 * Diagnóstico somente leitura de uma rota contra as feiras ativas. NÃO decide nada e NÃO altera
 * regras: o veredito de cada feira vem de [FairRules.unsafeInterferences], a mesma função que o
 * [RoutePlanner] usa. Os demais campos (distâncias, uso da tolerância) são descritivos, para o
 * registro de diagnóstico e para a futura classificação do alerta de acesso.
 */
enum class FairPassage {
    /** A rota não entra no raio de bloqueio. */
    OUTSIDE,

    /** A rota entra no raio de bloqueio sem ser saída/chegada permitida: reprovada pelo motor. */
    CROSSES,

    /** A origem está no raio e a rota sai sem se aproximar do centro (regra de saída). */
    ORIGIN_EXIT_ALLOWED,

    /** O destino está no raio e a rota chega sem se aproximar do centro (regra de chegada). */
    DESTINATION_ARRIVAL_ALLOWED,

    /** Origem e destino no raio da mesma feira, e as duas regras foram atendidas. */
    ORIGIN_AND_DESTINATION_ALLOWED,
}

data class FairAudit(
    val fair: Fair,
    /** Menor distância entre a rota e o ponto da feira. */
    val minDistanceMeters: Double,
    val originDistanceMeters: Double,
    val destinationDistanceMeters: Double,
    val originInside: Boolean,
    val destinationInside: Boolean,
    /**
     * A rota chegou mais perto do centro do que a própria origem/destino e só foi aceita graças à
     * tolerância de [FairRules.ENDPOINT_TOLERANCE_METERS]. Descritivo.
     */
    val toleranceUsed: Boolean,
    val passage: FairPassage,
)

/** Classificação para diagnóstico e para o futuro alerta flutuante. Não muda a decisão do motor. */
enum class AccessClass {
    /** Rota aprovada e origem/destino fora do raio de qualquer feira ativa. */
    SAFE_ROUTE,

    /** Rota aprovada, mas a origem está no raio estimado de uma feira ativa. */
    ORIGIN_IN_ZONE,

    /** Rota aprovada, mas o destino está no raio estimado de uma feira ativa: acesso possivelmente restrito. */
    POSSIBLE_DESTINATION_RESTRICTION,

    /** Sem rota segura e o destino está no raio de uma feira ativa: possivelmente inacessível por veículo. */
    DESTINATION_POSSIBLY_INACCESSIBLE,

    /** Sem rota segura, e o bloqueio não está no destino. */
    NO_SAFE_ROUTE,

    /** Falha do serviço de rotas (rede, timeout, erro de API). Não diz nada sobre as feiras. */
    PROVIDER_FAILED,

    /** Alarme: rota aprovada que a validação do motor reprova. Nunca deveria acontecer. */
    APPROVED_BUT_UNSAFE,
}

data class RouteAuditResult(
    val unsafeFairIds: List<String>,
    /** Feiras a até [RouteAudit.NEARBY_METERS] da rota, mais próximas primeiro. */
    val nearby: List<FairAudit>,
)

object RouteAudit {
    /** Mesma distância usada no texto "Passa perto de N feira(s)" da prévia. */
    const val NEARBY_METERS = 400.0

    fun audit(path: List<LatLng>, activeFairs: List<Fair>, origin: LatLng, destination: LatLng): RouteAuditResult {
        val radius = FairRules.BLOCK_RADIUS_METERS
        val unsafe = FairRules.unsafeInterferences(path, activeFairs, origin, destination).map { it.fair.id }
        val unsafeSet = unsafe.toSet()
        val nearby = FairRules.interferences(path, activeFairs, NEARBY_METERS).map { hit ->
            val point = hit.fair.location!!
            val originDistance = Geo.haversineMeters(point, origin)
            val destinationDistance = Geo.haversineMeters(point, destination)
            val originInside = originDistance <= radius
            val destinationInside = destinationDistance <= radius
            val passage = when {
                hit.distanceMeters > radius -> FairPassage.OUTSIDE
                hit.fair.id in unsafeSet -> FairPassage.CROSSES
                originInside && destinationInside -> FairPassage.ORIGIN_AND_DESTINATION_ALLOWED
                originInside -> FairPassage.ORIGIN_EXIT_ALLOWED
                destinationInside -> FairPassage.DESTINATION_ARRIVAL_ALLOWED
                else -> FairPassage.CROSSES
            }
            val allowedEndpoint = passage == FairPassage.ORIGIN_EXIT_ALLOWED ||
                passage == FairPassage.DESTINATION_ARRIVAL_ALLOWED ||
                passage == FairPassage.ORIGIN_AND_DESTINATION_ALLOWED
            val closestEndpoint = minOf(
                if (originInside) originDistance else Double.MAX_VALUE,
                if (destinationInside) destinationDistance else Double.MAX_VALUE,
            )
            FairAudit(
                fair = hit.fair,
                minDistanceMeters = hit.distanceMeters,
                originDistanceMeters = originDistance,
                destinationDistanceMeters = destinationDistance,
                originInside = originInside,
                destinationInside = destinationInside,
                toleranceUsed = allowedEndpoint && hit.distanceMeters < closestEndpoint,
                passage = passage,
            )
        }
        return RouteAuditResult(unsafe, nearby)
    }

    /** Classificação de uma rota aprovada pela autoridade. */
    fun classifyApproved(result: RouteAuditResult): AccessClass = when {
        result.unsafeFairIds.isNotEmpty() -> AccessClass.APPROVED_BUT_UNSAFE
        result.nearby.any { it.destinationInside && it.passage != FairPassage.OUTSIDE } -> AccessClass.POSSIBLE_DESTINATION_RESTRICTION
        result.nearby.any { it.originInside && it.passage != FairPassage.OUTSIDE } -> AccessClass.ORIGIN_IN_ZONE
        else -> AccessClass.SAFE_ROUTE
    }

    /** Classificação quando não há rota segura. */
    fun classifyNoRoute(destination: LatLng, activeFairs: List<Fair>): AccessClass =
        if (fairsContaining(destination, activeFairs).isNotEmpty()) AccessClass.DESTINATION_POSSIBLY_INACCESSIBLE
        else AccessClass.NO_SAFE_ROUTE

    /** Feiras ativas cujo raio de bloqueio contém o ponto, mais próximas primeiro. */
    fun fairsContaining(point: LatLng, activeFairs: List<Fair>): List<FairInterference> =
        FairRules.interferences(listOf(point), activeFairs)
}
