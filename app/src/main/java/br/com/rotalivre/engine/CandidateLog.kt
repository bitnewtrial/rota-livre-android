package br.com.rotalivre.engine

import kotlin.math.roundToInt

/**
 * Texto de diagnóstico das candidatas e dos trechos, para o arquivo local (`route_audit`).
 * Função pura e testável na JVM. Só formata; não decide nada.
 */
object CandidateLog {

    /**
     * Uma linha por candidata (ou por tentativa sem candidatas), na ordem das tentativas.
     * [approved] = a decisão final foi aprovada; nesse caso a rota escolhida é a melhor
     * candidata da última tentativa (o planner devolve assim que uma tentativa tem rota segura).
     * [observe], se houver, acrescenta a comparação observacional por trecho a cada candidata.
     */
    fun lines(
        attempts: List<PlanAttempt>,
        approved: Boolean,
        observe: ((CandidateDiagnostic) -> List<SegmentObservation>)? = null,
    ): List<String> {
        val lastIndex = attempts.lastIndex
        return attempts.flatMapIndexed { i, attempt ->
            val head = buildString {
                append("t").append(attempt.index).append(':').append(attempt.kind)
                attempt.corridor?.let { c ->
                    append(" corredor=lado").append(if (c.side > 0) "+1" else "-1")
                    append('/').append(meters(c.offsetMeters)).append("m alvo=").append(c.targetFairId)
                }
                append(" ex=").append(attempt.exclusions).append(" via=").append(attempt.via)
            }
            if (attempt.candidateDetails.isEmpty()) {
                listOf("$head sem_candidatas erro=${attempt.error ?: "-"}")
            } else {
                attempt.candidateDetails.map { d ->
                    val chosen = approved && i == lastIndex && d.bestInAttempt
                    buildString {
                        append(head)
                        append(" c").append(d.key)
                        append(' ').append(meters(d.distanceMeters)).append("m ")
                        append(d.durationSeconds.roundToInt()).append('s')
                        append(if (d.approved) " APROVADA" else " REPROVADA")
                        append(" motivo=").append(d.reason)
                        if (d.rejections.isNotEmpty()) {
                            append(':').append(d.rejections.joinToString(",") { "${it.fair.id}@${meters(it.distanceMeters)}m" })
                        }
                        append(" melhor_da_tentativa=").append(d.bestInAttempt)
                        append(" escolhida=").append(chosen)
                        if (observe != null) {
                            // Erro do observador fica só nesta linha; nunca interrompe o registro.
                            try {
                                observe(d).forEach { append(' ').append(observation(it)) }
                            } catch (e: Exception) {
                                append(" erro_observador=").append(e.message ?: e.javaClass.simpleName)
                            }
                        }
                    }
                }
            }
        }
    }

    /** Trecho observado numa candidata. */
    fun observation(o: SegmentObservation): String = buildString {
        append("trecho[").append(o.officialCode).append('/').append(o.fairId).append(']')
        append(" circ=").append(if (o.circleBlocks) "BLOQUEIA" else "LIBERA")
        append(" ponto=").append(meters(o.minDistanceToFairPointMeters)).append('m')
        append(" seg=").append(o.segmentVerdict.name)
        if (o.segmentVerdict != SegmentVerdict.UNAVAILABLE) {
            append(" bloquearia=").append(
                when (o.segmentWouldBlock) {
                    true -> "sim"
                    false -> "nao"
                    null -> "indeterminado"
                },
            )
            append(" sobreposicao=").append(meters(o.overlapMeters)).append('m')
            if (o.originOnSegment) append(" origem_no_trecho")
            if (o.destinationOnSegment) append(" destino_no_trecho")
        }
        append(" cmp=").append(o.comparison.name)
    }

    /** Situação de cada registro de `trechos.json` ao carregar. */
    fun segments(resolved: List<ResolvedSegment>): List<String> = resolved.map { s ->
        "${s.record.officialCode} -> ${s.fairId ?: "sem_feira"} geometria=${s.record.geometryStatus.name}" +
            " pontos=${s.record.geometry.size} utilizavel=${s.usableGeometry != null}" +
            " cruzamentos=${when (s.record.intersectionsClosed) { true -> "fechados"; false -> "abertos"; null -> "desconhecido" }}" +
            " problema=${s.problem ?: "-"}"
    }

    private fun meters(value: Double): String = if (value.isNaN()) "?" else value.roundToInt().toString()
}
