package br.com.rotalivre.monitor

import br.com.rotalivre.engine.Fair
import br.com.rotalivre.engine.FairRules
import br.com.rotalivre.engine.Geo
import br.com.rotalivre.engine.LatLng
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Monitor de aproximação de feiras usado enquanto outro app (Google Maps) conduz a navegação.
 *
 * Kotlin puro, sem Android: testável na JVM. NÃO altera regras do motor; só reutiliza
 * [FairRules.BLOCK_RADIUS_METERS] e a geometria de [Geo]. Não conhece a rota do Google:
 * decide "feira à frente" só pela posição, rumo, velocidade e precisão do GPS e, quando houver,
 * pela rota provável calculada antes da troca (rota mais rápida, sem restrições).
 *
 * Os valores de [MonitorConfig] são pontos de partida para testes, não valores definitivos.
 */
data class GpsFix(
    val location: LatLng,
    val timeMillis: Long,
    /** Precisão horizontal em metros (null = desconhecida). */
    val accuracyMeters: Double? = null,
    /** Velocidade em m/s informada pelo GPS (null = desconhecida). */
    val speedMps: Double? = null,
    /** Rumo em graus informado pelo GPS (null = desconhecido). */
    val bearingDegrees: Double? = null,
)

data class MonitorConfig(
    /** Feiras mais distantes que isto nem são avaliadas. */
    val prefilterMeters: Double = 900.0,
    /** Meia-abertura do cone à frente do veículo. */
    val coneDegrees: Double = 35.0,
    /** Distância máxima, ao longo do rumo, para considerar uma feira "à frente". */
    val maxAheadMeters: Double = 600.0,
    /**
     * Desvio lateral máximo entre a linha de deslocamento e o ponto da feira, antes da precisão.
     * Mais estreito que o raio de bloqueio de propósito: ruas paralelas ficam a 80-100 m.
     */
    val lateralBaseMeters: Double = 40.0,
    /** Parte da precisão do GPS somada à faixa lateral (limitada). */
    val lateralAccuracyCapMeters: Double = 30.0,
    /** Distância máxima até a rota provável para considerar que o veículo está nela. */
    val probableRouteCorridorMeters: Double = 30.0,
    /** Acima disto a leitura é descartada. */
    val maxAccuracyMeters: Double = 50.0,
    /** Abaixo disto o rumo informado pelo GPS não é confiável. */
    val minSpeedForGpsBearing: Double = 3.0,
    /** Deslocamento mínimo para calcular o rumo entre duas leituras. */
    val minDisplacementForBearing: Double = 8.0,
    /** Abaixo disto o veículo é considerado parado: não confirma nem emite alertas. */
    val minMovingSpeed: Double = 2.0,
    /** Leituras seguidas, aproximando-se, para confirmar. */
    val confirmFixes: Int = 3,
    /** Leituras seguidas fora da condição "à frente" para cancelar a aproximação. */
    val cancelAfterMisses: Int = 3,
    /** Pré-aviso: segundos estimados até a borda da área (só para feira na rota provável). */
    val preWarningSeconds: Double = 45.0,
    /** Aviso: segundos estimados até a borda da área. */
    val warningSeconds: Double = 20.0,
    /** Aviso também quando a borda está a esta distância ou menos. */
    val warningMinDistanceMeters: Double = 150.0,
    /** Intervalo mínimo entre sequências de alerta da mesma feira. */
    val cooldownMillis: Long = 5 * 60_000L,
)

enum class AlertLevel { PRE_WARNING, WARNING }

data class FairAlert(
    val fair: Fair,
    val level: AlertLevel,
    /** Distância estimada até a borda da área de bloqueio, ao longo do deslocamento. */
    val distanceToZoneMeters: Double,
    val etaSeconds: Double,
    /** A feira cruza a rota provável (mais rápida) e o veículo está nessa rota. Não prova que está na rota do Google. */
    val onProbableRoute: Boolean,
)

enum class GpsQuality { OK, IMPRECISE, STATIONARY, NO_HEADING }

data class MonitorUpdate(val alerts: List<FairAlert>, val quality: GpsQuality)

class FairProximityMonitor(
    private val config: MonitorConfig = MonitorConfig(),
    /** Rota provável calculada antes da troca para o Google (pode ser vazia). */
    private val probableRoute: List<LatLng> = emptyList(),
) {
    private class Track {
        var count = 0
        var misses = 0
        var lastAlong = Double.NaN
        var preEmitted = false
        var warnEmitted = false
        var lastAlertAt = Long.MIN_VALUE / 2

        fun resetApproach() {
            count = 0
            misses = 0
            lastAlong = Double.NaN
            preEmitted = false
            warnEmitted = false
        }
    }

    private val tracks = HashMap<String, Track>()
    private val ignored = HashSet<String>()
    private var lastFix: GpsFix? = null

    /** Posição de cada feira ao longo da rota provável (metros), para feiras que a rota cruza. */
    private var probableIndex: Map<String, Double> = emptyMap()
    private var indexedFairs: List<Fair>? = null
    private val routeCumulative: DoubleArray = cumulative(probableRoute)

    /** O usuário pediu para não ser mais avisado desta feira nesta viagem. */
    fun ignoreFair(fairId: String) {
        ignored += fairId
        tracks.remove(fairId)
    }

    fun update(fix: GpsFix, activeFairs: List<Fair>): MonitorUpdate {
        if ((fix.accuracyMeters ?: 0.0) > config.maxAccuracyMeters) return MonitorUpdate(emptyList(), GpsQuality.IMPRECISE)
        val previous = lastFix
        val speed = fix.speedMps ?: previous?.let { estimateSpeed(it, fix) } ?: 0.0
        val heading = headingOf(fix, previous, speed)
        // A leitura anterior para o cálculo de rumo só avança quando houve deslocamento suficiente.
        if (previous == null || Geo.haversineMeters(previous.location, fix.location) >= config.minDisplacementForBearing ||
            (fix.speedMps ?: 0.0) >= config.minSpeedForGpsBearing
        ) {
            lastFix = fix
        }
        if (speed < config.minMovingSpeed) return MonitorUpdate(emptyList(), GpsQuality.STATIONARY)
        if (heading == null) return MonitorUpdate(emptyList(), GpsQuality.NO_HEADING)

        ensureProbableIndex(activeFairs)
        val lateralLimit = config.lateralBaseMeters + min(fix.accuracyMeters ?: 0.0, config.lateralAccuracyCapMeters)
        val vehicleOnRoute = vehicleAlongProbableRoute(fix)
        val alerts = ArrayList<FairAlert>()
        val seen = HashSet<String>()

        for (fair in activeFairs) {
            val point = fair.location ?: continue
            if (fair.id in ignored) continue
            val distance = Geo.haversineMeters(fix.location, point)
            if (distance > config.prefilterMeters) continue
            seen += fair.id
            val track = tracks.getOrPut(fair.id) { Track() }
            if (distance <= FairRules.BLOCK_RADIUS_METERS) {
                // Já dentro da área estimada: tarde para avisar; não insiste.
                track.resetApproach()
                continue
            }
            val candidate = aheadDistance(fix, heading, fair, point, distance, lateralLimit, vehicleOnRoute)
            if (candidate == null) {
                track.misses++
                if (track.misses >= config.cancelAfterMisses) track.resetApproach()
                continue
            }
            val (along, onRoute) = candidate
            if (!track.lastAlong.isNaN() && along > track.lastAlong + 2.0) {
                // Afastando-se: a aproximação acabou.
                track.resetApproach()
                continue
            }
            track.misses = 0
            if (track.lastAlong.isNaN() || along < track.lastAlong) track.count++
            track.lastAlong = along
            if (track.count < config.confirmFixes) continue
            if (fix.timeMillis - track.lastAlertAt < config.cooldownMillis && !track.preEmitted && !track.warnEmitted) continue

            val toZone = along - FairRules.BLOCK_RADIUS_METERS
            if (toZone <= 0.0) continue
            val eta = toZone / speed
            val level = when {
                !track.warnEmitted && (eta <= config.warningSeconds || toZone <= config.warningMinDistanceMeters) -> AlertLevel.WARNING
                onRoute && !track.preEmitted && !track.warnEmitted && eta <= config.preWarningSeconds -> AlertLevel.PRE_WARNING
                else -> null
            } ?: continue
            if (level == AlertLevel.WARNING) {
                track.warnEmitted = true
                track.preEmitted = true
            } else {
                track.preEmitted = true
            }
            track.lastAlertAt = fix.timeMillis
            alerts += FairAlert(fair, level, toZone, eta, onRoute)
        }
        // Feiras que saíram do pré-filtro deixam de ser acompanhadas (mantendo o intervalo mínimo).
        tracks.entries.filter { it.key !in seen }.forEach { it.value.resetApproach() }
        return MonitorUpdate(alerts.sortedBy { it.distanceToZoneMeters }, GpsQuality.OK)
    }

    /**
     * Distância ao longo do deslocamento até o ponto da feira, se ela estiver "à frente".
     * Primeiro pela rota provável (quando o veículo está nela e a feira a cruza à frente);
     * senão pelo cone + faixa lateral estreita em relação ao rumo atual.
     */
    private fun aheadDistance(
        fix: GpsFix, heading: Double, fair: Fair, point: LatLng, distance: Double, lateralLimit: Double, vehicleAlong: Double?,
    ): Pair<Double, Boolean>? {
        val fairAlong = probableIndex[fair.id]
        if (vehicleAlong != null && fairAlong != null) {
            val ahead = fairAlong - vehicleAlong
            if (ahead > 0 && ahead <= config.maxAheadMeters + FairRules.BLOCK_RADIUS_METERS) return ahead to true
        }
        val relative = angleDiff(heading, Geo.bearingDegrees(fix.location, point))
        if (abs(relative) > config.coneDegrees) return null
        val rad = Math.toRadians(relative)
        val along = distance * cos(rad)
        val lateral = abs(distance * sin(rad))
        if (along <= 0 || along > config.maxAheadMeters || lateral > lateralLimit) return null
        return along to false
    }

    private fun vehicleAlongProbableRoute(fix: GpsFix): Double? {
        if (probableRoute.size < 2) return null
        val projection = Geo.projectOnPath(fix.location, probableRoute)
        val corridor = config.probableRouteCorridorMeters + min(fix.accuracyMeters ?: 0.0, config.lateralAccuracyCapMeters)
        if (projection.distanceMeters > corridor) return null
        return alongAt(projection.segmentIndex, projection.t)
    }

    private fun ensureProbableIndex(activeFairs: List<Fair>) {
        if (probableRoute.size < 2 || indexedFairs === activeFairs) return
        indexedFairs = activeFairs
        probableIndex = FairRules.interferences(probableRoute, activeFairs).associate { hit ->
            val p = Geo.projectOnPath(hit.fair.location!!, probableRoute)
            hit.fair.id to alongAt(p.segmentIndex, p.t)
        }
    }

    private fun alongAt(segmentIndex: Int, t: Double): Double {
        val i = segmentIndex.coerceIn(0, probableRoute.size - 2)
        val segment = routeCumulative[i + 1] - routeCumulative[i]
        return routeCumulative[i] + segment * t.coerceIn(0.0, 1.0)
    }

    private fun headingOf(fix: GpsFix, previous: GpsFix?, speed: Double): Double? {
        val gpsBearing = fix.bearingDegrees
        if (gpsBearing != null && speed >= config.minSpeedForGpsBearing) return gpsBearing
        if (previous == null) return null
        if (Geo.haversineMeters(previous.location, fix.location) < config.minDisplacementForBearing) return null
        return Geo.bearingDegrees(previous.location, fix.location)
    }

    private fun estimateSpeed(previous: GpsFix, fix: GpsFix): Double {
        val dt = (fix.timeMillis - previous.timeMillis) / 1000.0
        if (dt <= 0) return 0.0
        return Geo.haversineMeters(previous.location, fix.location) / dt
    }

    companion object {
        /** Diferença angular em (-180, 180]. */
        fun angleDiff(from: Double, to: Double): Double {
            var d = (to - from) % 360.0
            if (d > 180) d -= 360
            if (d <= -180) d += 360
            return d
        }

        /** Chegada ao destino para encerrar o monitor. */
        fun isArrived(fix: GpsFix, destination: LatLng, thresholdMeters: Double = 50.0): Boolean =
            Geo.haversineMeters(fix.location, destination) <= thresholdMeters

        private fun cumulative(path: List<LatLng>): DoubleArray {
            val out = DoubleArray(path.size)
            for (i in 1 until path.size) out[i] = out[i - 1] + Geo.haversineMeters(path[i - 1], path[i])
            return out
        }
    }
}

/** Textos dos alertas, só com dados próprios (base de feiras do Rota Livre). */
object FairAlertText {
    private fun roundedDistance(meters: Double): Int = (((meters + 25) / 50).toInt() * 50).coerceAtLeast(50)

    fun speech(alert: FairAlert): String {
        val street = streetOf(alert.fair)
        val where = if (street.isBlank()) "" else ", ${street}"
        return when (alert.level) {
            AlertLevel.PRE_WARNING -> "Atenção: feira livre ativa à frente, a cerca de ${roundedDistance(alert.distanceToZoneMeters)} metros$where."
            AlertLevel.WARNING -> "Feira livre à frente$where. Se puder, desvie."
        }
    }

    fun title(alert: FairAlert): String = when (alert.level) {
        AlertLevel.PRE_WARNING -> "Feira ativa à frente"
        AlertLevel.WARNING -> "Feira próxima à frente"
    }

    fun body(alert: FairAlert): String {
        val street = streetOf(alert.fair).ifBlank { alert.fair.name }
        return "$street, a cerca de ${roundedDistance(alert.distanceToZoneMeters)} m. Toque em \"Ver desvio\" para abrir a alternativa no Rota Livre (com o carro parado)."
    }

    /** Nome da rua a partir do endereço da base ("Rua Ibiajara,478" -> "Rua Ibiajara"). */
    fun streetOf(fair: Fair): String = fair.address.substringBefore(",").trim()
}
