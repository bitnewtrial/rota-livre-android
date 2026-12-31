package br.com.rotalivre.engine

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

/*
 * Interdição por trecho: MODO OBSERVACIONAL.
 *
 * Nada neste arquivo participa da decisão de rota. O motor continua decidindo só pelo raio de
 * [FairRules.BLOCK_RADIUS_METERS] e pela tolerância de [FairRules.ENDPOINT_TOLERANCE_METERS].
 * Aqui só se calcula, para registro, o que uma futura validação por trecho diria da mesma
 * candidata, e como isso se compara ao veredito circular atual.
 *
 * Os dados vêm de `assets/trechos.json` (arquivo separado; `feiras.json` não muda).
 * Uma geometria só é usada quando o registro diz que ela foi VALIDADA. Geometria pendente, ainda
 * que preenchida, é ignorada: nenhum limite presumido vira dado.
 */

enum class SegmentGeometryStatus { PENDING, VALIDATED }

/** Registro de `trechos.json`, já lido. Independente de Android. */
data class SegmentRecord(
    /** Código oficial da feira (ex.: "7052-1"). Identificação estável, independente da ordem da base. */
    val officialCode: String,
    /** Endereço do registro correspondente em `feiras.json`, usado só para encontrar a feira na base. */
    val baseAddress: String,
    /** Dia da semana do registro correspondente (0 = domingo ... 6 = sábado). */
    val baseWeekday: Int,
    val geometryStatus: SegmentGeometryStatus,
    /** Linha do trecho ocupado, em ordem. Só considerada quando [geometryStatus] é VALIDATED. */
    val geometry: List<LatLng>,
    /** true = cruzamentos fechados; false = abertos; null = ainda não levantado. */
    val intersectionsClosed: Boolean?,
    val geometrySource: String?,
)

/** Registro ligado (ou não) a uma feira da base. */
data class ResolvedSegment(
    val record: SegmentRecord,
    /** `Fair.id` atual da feira correspondente, ou null se não foi encontrada sem ambiguidade. */
    val fairId: String?,
    /** Problema encontrado ao ligar ou validar o registro; null se nenhum. */
    val problem: String?,
) {
    /** Geometria utilizável: validada e com pelo menos dois pontos. */
    val usableGeometry: List<LatLng>?
        get() = record.geometry.takeIf {
            record.geometryStatus == SegmentGeometryStatus.VALIDATED && it.size >= 2
        }
}

object SegmentCatalog {
    /**
     * Liga cada registro à feira da base pelo endereço normalizado + dia da semana (não pela
     * posição na lista). Exige correspondência única; senão o registro fica sem feira e com problema.
     */
    fun resolve(records: List<SegmentRecord>, fairs: List<Fair>): List<ResolvedSegment> =
        records.map { record ->
            val key = normalizeAddress(record.baseAddress)
            val matches = fairs.filter { it.weekday == record.baseWeekday && normalizeAddress(it.address) == key }
            val problems = mutableListOf<String>()
            val fairId = when (matches.size) {
                1 -> matches.single().id
                0 -> { problems += "feira_nao_encontrada"; null }
                else -> { problems += "feira_ambigua(${matches.size})"; null }
            }
            if (record.geometryStatus == SegmentGeometryStatus.VALIDATED && record.geometry.size < 2) {
                problems += "geometria_validada_invalida"
            }
            if (record.geometryStatus == SegmentGeometryStatus.PENDING && record.geometry.isNotEmpty()) {
                problems += "geometria_pendente_ignorada"
            }
            ResolvedSegment(record, fairId, problems.joinToString(",").ifEmpty { null })
        }

    /** Minúsculas, sem acentos, só letras e dígitos. "Rua Ibiajara,478" -> "ruaibiajara478". */
    fun normalizeAddress(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9]"), "")
}

/** O que a futura regra por trecho diria da candidata. */
enum class SegmentVerdict {
    /** Geometria validada ainda não disponível. */
    UNAVAILABLE,

    /** A rota não toca o trecho. */
    CLEAR,

    /** A rota toca o trecho só de través (cruzamento), sem percorrê-lo. */
    CROSSES,

    /** A rota percorre o trecho por pelo menos [SegmentShadowConfig.minOverlapMeters]. */
    TRAVERSES,
}

/** Comparação entre o veredito circular atual e o veredito por trecho. */
enum class SegmentComparison {
    /** Sem geometria validada: só o veredito circular existe. */
    SEGMENT_UNAVAILABLE,

    /** Os dois bloqueiam. */
    BOTH_BLOCK,

    /** Os dois liberam. */
    BOTH_CLEAR,

    /** Só o raio bloqueia: possível falso positivo do modelo atual. */
    CIRCLE_ONLY,

    /** Só o trecho bloquearia: possível falso negativo do modelo atual. */
    SEGMENT_ONLY,

    /** O trecho depende de dado ainda não levantado (cruzamento aberto ou fechado). */
    UNDETERMINED,
}

data class SegmentObservation(
    val officialCode: String,
    val fairId: String,
    /** Veredito atual do motor para esta feira nesta candidata (true = reprovou). */
    val circleBlocks: Boolean,
    /** Menor distância da rota ao ponto da feira em `feiras.json`. */
    val minDistanceToFairPointMeters: Double,
    val segmentVerdict: SegmentVerdict,
    /** true/false = o trecho bloquearia ou não; null = indeterminado ou indisponível. */
    val segmentWouldBlock: Boolean?,
    /** Extensão da rota sobre o trecho (alinhada e a até [SegmentShadowConfig.matchMeters]). */
    val overlapMeters: Double,
    val originOnSegment: Boolean,
    val destinationOnSegment: Boolean,
    val comparison: SegmentComparison,
)

/**
 * Parâmetros PROVISÓRIOS da comparação observacional. Não são regras em vigor e não afetam rotas.
 * Devem ser calibrados com dados de campo antes de qualquer proposta de regra.
 */
data class SegmentShadowConfig(
    /** Distância máxima entre a rota e a linha do trecho para considerar que a rota está nele. */
    val matchMeters: Double = 10.0,
    /** Diferença máxima de direção (nos dois sentidos) para considerar a rota alinhada ao trecho. */
    val alignmentDegrees: Double = 35.0,
    /** Extensão mínima sobre o trecho para dizer que a rota o percorre. */
    val minOverlapMeters: Double = 25.0,
    /** Passo de amostragem da rota perto do trecho. */
    val sampleStepMeters: Double = 5.0,
    /** Folga para pré-filtrar os segmentos da rota que podem estar perto do trecho. */
    val prefilterMarginMeters: Double = 60.0,
)

/**
 * Observador SOMENTE de diagnóstico de uma candidata já decidida pelo motor.
 * Roda fora do caminho da decisão (no registro em segundo plano do `AuditingAuthority`).
 */
fun interface CandidateObserver {
    fun observe(
        path: List<LatLng>,
        origin: LatLng,
        destination: LatLng,
        activeFairs: List<Fair>,
        unsafe: List<FairInterference>,
    ): List<SegmentObservation>
}

/** Comparação observacional entre o raio atual e os trechos de `trechos.json`. Só registra. */
class SegmentShadow(
    private val segments: List<ResolvedSegment>,
    private val config: SegmentShadowConfig = SegmentShadowConfig(),
) : CandidateObserver {

    override fun observe(
        path: List<LatLng>,
        origin: LatLng,
        destination: LatLng,
        activeFairs: List<Fair>,
        unsafe: List<FairInterference>,
    ): List<SegmentObservation> {
        val activeById = activeFairs.associateBy { it.id }
        val unsafeIds = unsafe.map { it.fair.id }.toSet()
        return segments.mapNotNull { segment ->
            val fairId = segment.fairId ?: return@mapNotNull null
            // Só feiras ativas agora: as demais não interferem na decisão atual.
            val fair = activeById[fairId] ?: return@mapNotNull null
            val point = fair.location ?: return@mapNotNull null
            observeOne(segment, fair.id, point, path, origin, destination, fair.id in unsafeIds)
        }
    }

    fun observeOne(
        segment: ResolvedSegment,
        fairId: String,
        fairPoint: LatLng,
        path: List<LatLng>,
        origin: LatLng,
        destination: LatLng,
        circleBlocks: Boolean,
    ): SegmentObservation {
        val minToPoint = Geo.distanceToPathMeters(fairPoint, path)
        val geometry = segment.usableGeometry
        if (geometry == null || path.size < 2) {
            return SegmentObservation(
                officialCode = segment.record.officialCode,
                fairId = fairId,
                circleBlocks = circleBlocks,
                minDistanceToFairPointMeters = minToPoint,
                segmentVerdict = SegmentVerdict.UNAVAILABLE,
                segmentWouldBlock = null,
                overlapMeters = 0.0,
                originOnSegment = false,
                destinationOnSegment = false,
                comparison = SegmentComparison.SEGMENT_UNAVAILABLE,
            )
        }
        val measure = measure(path, geometry)
        val originOn = Geo.distanceToPathMeters(origin, geometry) <= config.matchMeters
        val destinationOn = Geo.distanceToPathMeters(destination, geometry) <= config.matchMeters
        val verdict = when {
            measure.overlapMeters >= config.minOverlapMeters -> SegmentVerdict.TRAVERSES
            measure.touches -> SegmentVerdict.CROSSES
            else -> SegmentVerdict.CLEAR
        }
        val wouldBlock: Boolean? = when (verdict) {
            SegmentVerdict.TRAVERSES -> true
            SegmentVerdict.CROSSES -> segment.record.intersectionsClosed
            SegmentVerdict.CLEAR -> false
            SegmentVerdict.UNAVAILABLE -> null
        }
        val comparison = when (wouldBlock) {
            null -> SegmentComparison.UNDETERMINED
            true -> if (circleBlocks) SegmentComparison.BOTH_BLOCK else SegmentComparison.SEGMENT_ONLY
            false -> if (circleBlocks) SegmentComparison.CIRCLE_ONLY else SegmentComparison.BOTH_CLEAR
        }
        return SegmentObservation(
            officialCode = segment.record.officialCode,
            fairId = fairId,
            circleBlocks = circleBlocks,
            minDistanceToFairPointMeters = minToPoint,
            segmentVerdict = verdict,
            segmentWouldBlock = wouldBlock,
            overlapMeters = measure.overlapMeters,
            originOnSegment = originOn,
            destinationOnSegment = destinationOn,
            comparison = comparison,
        )
    }

    private data class Measure(val overlapMeters: Double, val touches: Boolean)

    /** Amostra a rota só onde ela pode estar perto do trecho e mede a parte alinhada. */
    private fun measure(path: List<LatLng>, segment: List<LatLng>): Measure {
        val segmentLength = Geo.pathLengthMeters(segment)
        val reach = config.prefilterMarginMeters + config.matchMeters
        var overlap = 0.0
        var touches = false
        for (i in 0 until path.size - 1) {
            val a = path[i]
            val b = path[i + 1]
            val edgeLength = Geo.haversineMeters(a, b)
            if (edgeLength == 0.0) continue
            // Pré-filtro: a aresta da rota precisa passar perto de algum ponto do trecho
            // (vértices ou pontos a cada [reach] metros ao longo dele).
            if (!edgeNear(a, b, segment, segmentLength, reach)) continue
            val edgeBearing = Geo.bearingDegrees(a, b)
            val steps = max(1, ceil(edgeLength / config.sampleStepMeters).toInt())
            val stepLength = edgeLength / steps
            for (s in 0 until steps) {
                val t = (s + 0.5) / steps
                val p = LatLng(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t)
                val proj = Geo.projectOnPath(p, segment)
                if (proj.distanceMeters > config.matchMeters) continue
                touches = true
                // Além das pontas do trecho (projeção presa no início ou no fim) a rota só encosta:
                // não conta como percorrer o trecho.
                val beyondStart = proj.segmentIndex == 0 && proj.t <= 0.0
                val beyondEnd = proj.segmentIndex == segment.size - 2 && proj.t >= 1.0
                if (beyondStart || beyondEnd) continue
                val segStart = segment[proj.segmentIndex]
                val segEnd = segment.getOrElse(proj.segmentIndex + 1) { segStart }
                if (Geo.haversineMeters(segStart, segEnd) == 0.0) continue
                val segBearing = Geo.bearingDegrees(segStart, segEnd)
                if (undirectedDifference(edgeBearing, segBearing) <= config.alignmentDegrees) overlap += stepLength
            }
        }
        return Measure(overlap, touches)
    }

    private fun edgeNear(a: LatLng, b: LatLng, segment: List<LatLng>, segmentLength: Double, reach: Double): Boolean {
        val probes = sampleAlong(segment, segmentLength, max(reach, 1.0))
        return probes.any { Geo.projectOnSegment(it, a, b).distanceMeters <= reach }
    }

    private fun sampleAlong(line: List<LatLng>, length: Double, step: Double): List<LatLng> {
        val out = mutableListOf<LatLng>()
        for (i in 0 until line.size - 1) {
            val a = line[i]
            val b = line[i + 1]
            val d = Geo.haversineMeters(a, b)
            val n = max(1, ceil(d / step).toInt())
            for (k in 0 until n) {
                val t = k.toDouble() / n
                out += LatLng(a.lat + (b.lat - a.lat) * t, a.lng + (b.lng - a.lng) * t)
            }
        }
        if (line.isNotEmpty()) out += line.last()
        return if (length == 0.0 && line.isNotEmpty()) listOf(line.first()) else out
    }

    companion object {
        /** Diferença de direção sem sentido, de 0 a 90 graus (ida e volta contam como alinhadas). */
        fun undirectedDifference(a: Double, b: Double): Double {
            // Diferença com sentido, normalizada para 0..180 (0 = mesmo sentido, 180 = opostos).
            val directed = abs(((a - b) % 360.0 + 540.0) % 360.0 - 180.0)
            return minOf(directed, 180.0 - directed)
        }
    }
}
