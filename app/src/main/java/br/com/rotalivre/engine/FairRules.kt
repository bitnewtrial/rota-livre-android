package br.com.rotalivre.engine

import kotlin.math.max
import kotlin.math.min

data class FairInterference(val fair: Fair, val distanceMeters: Double)

/**
 * Regras de bloqueio do motor Rota Livre. Portadas de `src/lib/routeUtils.ts`.
 * A validação é a palavra final: nenhuma rota é aceita sem passar por [unsafeInterferences].
 */
object FairRules {
    /** Raio de bloqueio ao redor do ponto da feira (igual à versão web). */
    const val BLOCK_RADIUS_METERS = 120.0

    /** Tolerância para origem/destino dentro do raio. */
    const val ENDPOINT_TOLERANCE_METERS = 12.0

    /** Limite do parâmetro `exclude=point(...)` da Mapbox Directions API. */
    const val MAX_EXCLUSION_POINTS = 50

    /** Afastamentos laterais testados no corredor de contorno. */
    val DETOUR_OFFSETS_METERS = listOf(320.0, 480.0, 640.0)

    /** Feiras a menos de [radius] da rota, mais próximas primeiro. */
    fun interferences(path: List<LatLng>, fairs: List<Fair>, radius: Double = BLOCK_RADIUS_METERS): List<FairInterference> =
        fairs.mapNotNull { fair ->
            val p = fair.location ?: return@mapNotNull null
            val d = Geo.distanceToPathMeters(p, path)
            if (d <= radius) FairInterference(fair, d) else null
        }.sortedBy { it.distanceMeters }

    /**
     * Porta fiel de `detectUnsafeInterferences`: rejeita qualquer rota que entre no raio de uma
     * feira ativa, exceto o trecho contínuo de saída/chegada quando a própria origem ou destino
     * já está dentro do raio e esse trecho não se aproxima do centro do bloqueio.
     */
    fun unsafeInterferences(
        path: List<LatLng>,
        fairs: List<Fair>,
        origin: LatLng,
        destination: LatLng,
        radius: Double = BLOCK_RADIUS_METERS,
    ): List<FairInterference> {
        val unsafe = mutableListOf<FairInterference>()
        for (fair in fairs) {
            val fairPoint = fair.location ?: continue
            val routeDistance = Geo.distanceToPathMeters(fairPoint, path)
            if (routeDistance > radius) continue

            val originDistance = Geo.haversineMeters(fairPoint, origin)
            val destinationDistance = Geo.haversineMeters(fairPoint, destination)
            val originInside = originDistance <= radius
            val destinationInside = destinationDistance <= radius
            if (!originInside && !destinationInside) {
                unsafe += FairInterference(fair, routeDistance)
                continue
            }

            var firstOutside = 0
            if (originInside) {
                while (firstOutside < path.size && Geo.haversineMeters(fairPoint, path[firstOutside]) <= radius) {
                    firstOutside += 1
                }
            }
            var lastOutside = path.size - 1
            if (destinationInside) {
                while (lastOutside >= 0 && Geo.haversineMeters(fairPoint, path[lastOutside]) <= radius) {
                    lastOutside -= 1
                }
            }

            val middleStart = max(0, firstOutside)
            val middleEnd = min(path.size, lastOutside + 1)
            val middle = if (middleStart < middleEnd) path.subList(middleStart, middleEnd) else emptyList()
            val crossesBlockedMiddle = middle.size >= 2 && Geo.distanceToPathMeters(fairPoint, middle) <= radius

            val originApproach = if (originInside) path.subList(0, min(path.size, firstOutside + 1)) else emptyList()
            val destinationApproach = if (destinationInside) path.subList(max(0, lastOutside), path.size) else emptyList()
            val cutsCloserThanOrigin = originApproach.size >= 2 &&
                Geo.distanceToPathMeters(fairPoint, originApproach) < originDistance - ENDPOINT_TOLERANCE_METERS
            val cutsCloserThanDestination = destinationApproach.size >= 2 &&
                Geo.distanceToPathMeters(fairPoint, destinationApproach) < destinationDistance - ENDPOINT_TOLERANCE_METERS

            if (crossesBlockedMiddle || cutsCloserThanOrigin || cutsCloserThanDestination) {
                unsafe += FairInterference(fair, routeDistance)
            }
        }
        return unsafe.sortedBy { it.distanceMeters }
    }

    /**
     * Escolhe até [MAX_EXCLUSION_POINTS] feiras para enviar ao roteador como `exclude`.
     * Prioridade: feiras já vistas em rotas reprovadas, depois as mais próximas da linha
     * origem-destino (ou do trajeto de referência, se houver).
     */
    fun exclusionCandidates(
        activeFairs: List<Fair>,
        origin: LatLng,
        destination: LatLng,
        priority: Collection<String> = emptySet(),
        referencePath: List<LatLng>? = null,
        limit: Int = MAX_EXCLUSION_POINTS,
    ): List<Fair> {
        val straight = listOf(origin, destination)
        val corridor = max(1500.0, Geo.haversineMeters(origin, destination) * 0.35)
        val scored = activeFairs.mapNotNull { fair ->
            val p = fair.location ?: return@mapNotNull null
            // Feira em que a própria origem ou destino está dentro não pode ser excluída do
            // roteador (o carro precisa sair/chegar). A validação trata esses casos.
            if (Geo.haversineMeters(p, origin) <= BLOCK_RADIUS_METERS ||
                Geo.haversineMeters(p, destination) <= BLOCK_RADIUS_METERS
            ) return@mapNotNull null
            val dLine = Geo.distanceToPathMeters(p, straight)
            val dRef = referencePath?.let { Geo.distanceToPathMeters(p, it) } ?: Double.MAX_VALUE
            val d = min(dLine, dRef)
            if (fair.id !in priority && d > corridor) return@mapNotNull null
            Triple(fair, fair.id in priority, d)
        }
        return scored
            .sortedWith(compareBy<Triple<Fair, Boolean, Double>>({ !it.second }, { it.third }))
            .take(limit)
            .map { it.first }
    }

    /**
     * Corredor lateral de três pontos (entrada, meio, saída) ao redor de uma feira.
     * Porta de `detourCorridorFor`. Plano B quando o `exclude` não basta.
     */
    fun detourCorridor(fair: Fair, path: List<LatLng>, side: Int, offsetMeters: Double): List<LatLng> {
        val fairPoint = fair.location ?: return emptyList()
        if (path.size < 2) return emptyList()
        val projection = Geo.projectOnPath(fairPoint, path)
        val segStart = path[projection.segmentIndex]
        val segEnd = path.getOrElse(projection.segmentIndex + 1) { segStart }
        val heading = Geo.bearingDegrees(segStart, segEnd)
        val lateral = (heading + side * 90.0 + 360.0) % 360.0
        val longitudinal = max(BLOCK_RADIUS_METERS + 70.0, offsetMeters * 0.7)
        val before = Geo.offsetPoint(projection.point, longitudinal, (heading + 180.0) % 360.0)
        val after = Geo.offsetPoint(projection.point, longitudinal, heading)
        return listOf(
            Geo.offsetPoint(before, offsetMeters, lateral),
            Geo.offsetPoint(projection.point, offsetMeters, lateral),
            Geo.offsetPoint(after, offsetMeters, lateral),
        )
    }

    /** Variações de corredor, dos dois lados, com afastamento crescente. */
    fun detourCorridors(fair: Fair, path: List<LatLng>): List<List<LatLng>> =
        DETOUR_OFFSETS_METERS.flatMap { offset ->
            listOf(detourCorridor(fair, path, 1, offset), detourCorridor(fair, path, -1, offset))
        }.filter { it.isNotEmpty() }
}
