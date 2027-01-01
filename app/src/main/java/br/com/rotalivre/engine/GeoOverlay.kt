package br.com.rotalivre.engine

/*
 * Camada de inteligência geográfica (E1): estrutura e validação, SEM ativação.
 *
 * Separa, para cada feira:
 *  - o ponto OFICIAL (feiras.json / GeoSampa), nunca alterado;
 *  - o ponto OPERACIONAL corrigido, com status próprio;
 *  - a referência ao TRECHO interditado (trechos.json), com status próprio.
 *
 * Um ponto operacional aprovado indica ONDE fica a feira. Ele NÃO valida a extensão da interdição
 * nem a rua ocupada por inteiro: isso é o trecho, que tem status independente.
 *
 * O motor (FairRules, RoutePlanner) não muda. [GeoOverlay.resolve] só decide qual coordenada cada
 * Fair levaria, e só aplica correções ATIVAS, ativadas na build e coerentes. Na E1 a build não
 * ativa nenhuma correção.
 */

enum class PointStatus(val json: String) {
    PROPOSTA("proposta"),
    EM_INVESTIGACAO("em_investigacao"),
    EM_VALIDACAO("em_validacao"),
    APROVADA("aprovada"),
    ATIVA("ativa"),
    REJEITADA("rejeitada"),
    REVOGADA("revogada"),
    OFICIAL_MANTIDO("oficial_mantido");

    companion object {
        fun fromJson(v: String?): PointStatus? = entries.firstOrNull { it.json == v }
    }
}

/** Status do trecho, independente do status do ponto. */
enum class SegmentDataStatus(val json: String) {
    SEM_DADOS("sem_dados"),
    PENDENTE("pendente"),
    MEDIDO("medido"),
    APROVADO("aprovado");

    companion object {
        fun fromJson(v: String?): SegmentDataStatus? = entries.firstOrNull { it.json == v }
    }
}

enum class PointConfidence { A, B, C }

/** Registro de `geo_inteligencia.json`, já validado na leitura. */
data class GeoRecord(
    val officialCode: String?,
    val codeStatus: String?,
    val baseAddress: String,
    val baseWeekday: Int,
    val officialPoint: LatLng?,
    val officialSource: String?,
    /** Impressão da coordenada oficial em `feiras.json` no momento do registro (trava de divergência). */
    val officialFingerprint: String?,
    val operationalPoint: LatLng?,
    val operationalSource: String?,
    val pointStatus: PointStatus,
    val confidence: PointConfidence?,
    /** Ex.: "trechos.json#7052-1". */
    val segmentRef: String?,
    val segmentStatus: SegmentDataStatus,
    val evidenceCount: Int,
    val historyCount: Int,
) {
    /** Chave usada para ativação e diagnóstico: código oficial, senão endereço + dia. */
    val key: String get() = officialCode ?: FairIdentity.baseKey(baseAddress, baseWeekday)
}

/** O que aconteceu com um registro na resolução. */
enum class OverlayOutcome {
    /** Não pretendia ser aplicado (status diferente de ATIVA, ou não ativado nesta build). */
    INATIVA,

    /** Pretendia ser aplicado, mas falhou numa validação: voltou à coordenada oficial. */
    SUSPENSA,

    /** Ponto operacional aplicado. */
    APLICADA,
}

data class OverlayDecision(
    val key: String,
    val fairId: String?,
    val outcome: OverlayOutcome,
    /** Motivo legível (sempre preenchido). */
    val reason: String,
    val pointStatus: PointStatus,
    val segmentStatus: SegmentDataStatus,
    /** Aviso adicional que não impede nem causa aplicação (ex.: referência de trecho inconsistente). */
    val warning: String? = null,
) {
    /** true quando a feira continua com a coordenada oficial. */
    val usesOfficial: Boolean get() = outcome != OverlayOutcome.APLICADA
}

data class OverlayResult(val fairs: List<Fair>, val decisions: List<OverlayDecision>, val parseErrors: List<String>)

data class GeoOverlayConfig(
    /** Distância máxima entre ponto operacional e ponto oficial sem justificativa (m). */
    val maxShiftMeters: Double = 500.0,
    /** Distância máxima entre ponto operacional e linha de trecho aprovado (m). */
    val maxDistanceToSegmentMeters: Double = 15.0,
)

object GeoOverlay {

    /** Leitura do arquivo. Registros inválidos são descartados com o motivo em `errors`. */
    data class Parsed(val records: List<GeoRecord>, val errors: List<String>)

    fun parse(text: String): Parsed {
        val root = try {
            MiniJson.parse(text)
        } catch (e: MiniJson.ParseException) {
            return Parsed(emptyList(), listOf("json_invalido: ${e.message}"))
        }
        val feiras = (root as? Map<*, *>)?.get("feiras") as? List<*>
            ?: return Parsed(emptyList(), listOf("estrutura_invalida: falta a lista 'feiras'"))
        val records = mutableListOf<GeoRecord>()
        val errors = mutableListOf<String>()
        feiras.forEachIndexed { i, item ->
            val o = item as? Map<*, *>
            if (o == null) { errors += "registro $i: não é objeto"; return@forEachIndexed }
            val problem = mutableListOf<String>()
            val vinculo = o["vinculo_base"] as? Map<*, *>
            val address = (vinculo?.get("endereco") as? String)?.trim().orEmpty()
            val day = (vinculo?.get("dia") as? Double)?.toInt() ?: -1
            if (address.isEmpty()) problem += "vinculo_base.endereco ausente"
            if (day !in 0..6) problem += "vinculo_base.dia inválido"
            val pointStatus = PointStatus.fromJson(o["ponto_status"] as? String)
            if (pointStatus == null) problem += "ponto_status desconhecido (${o["ponto_status"]})"
            val segmentStatus = SegmentDataStatus.fromJson(o["trecho_status"] as? String)
            if (segmentStatus == null) problem += "trecho_status desconhecido (${o["trecho_status"]})"
            val confRaw = o["ponto_confianca"]
            val confidence = when (confRaw) {
                null -> null
                is String -> PointConfidence.entries.firstOrNull { it.name == confRaw }.also { if (it == null) problem += "ponto_confianca inválida ($confRaw)" }
                else -> { problem += "ponto_confianca inválida"; null }
            }
            val official = o["ponto_oficial"] as? Map<*, *>
            val officialPoint = point(official)
            val operational = o["ponto_operacional"]
            val operationalPoint = when (operational) {
                null -> null
                is Map<*, *> -> point(operational) ?: run { problem += "ponto_operacional sem lat/lng válidos"; null }
                else -> { problem += "ponto_operacional inválido"; null }
            }
            if (problem.isNotEmpty()) {
                errors += "registro $i (${o["codigo_oficial"] ?: address}): ${problem.joinToString("; ")}"
                return@forEachIndexed
            }
            records += GeoRecord(
                officialCode = (o["codigo_oficial"] as? String)?.trim()?.ifEmpty { null },
                codeStatus = o["codigo_status"] as? String,
                baseAddress = address,
                baseWeekday = day,
                officialPoint = officialPoint,
                officialSource = official?.get("fonte") as? String,
                officialFingerprint = official?.get("impressao_base") as? String,
                operationalPoint = operationalPoint,
                operationalSource = (operational as? Map<*, *>)?.get("fonte") as? String,
                pointStatus = pointStatus!!,
                confidence = confidence,
                segmentRef = (o["trecho_ref"] as? String)?.ifEmpty { null },
                segmentStatus = segmentStatus!!,
                evidenceCount = (o["evidencias"] as? List<*>)?.size ?: 0,
                historyCount = (o["historico"] as? List<*>)?.size ?: 0,
            )
        }
        return Parsed(records, errors)
    }

    private fun point(m: Map<*, *>?): LatLng? {
        val lat = m?.get("lat") as? Double ?: return null
        val lng = m["lng"] as? Double ?: return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        return LatLng(lat, lng)
    }

    /**
     * Resolve a coordenada de cada feira.
     *
     * Só aplica um ponto operacional quando TODAS as condições valem: status ATIVA, chave ativada
     * nesta build ([activated]), ponto operacional presente, confiança A, feira encontrada sem
     * ambiguidade, impressão oficial igual à da base, deslocamento até [GeoOverlayConfig.maxShiftMeters],
     * coerência com trecho aprovado (se houver) e registro único para a feira.
     *
     * Em qualquer outro caso a feira fica com a coordenada oficial, e a decisão registra o motivo.
     * Voltar à coordenada oficial NÃO é garantia de segurança: a coordenada oficial pode estar errada.
     */
    fun resolve(
        fairs: List<Fair>,
        records: List<GeoRecord>,
        activated: Set<String>,
        segments: List<ResolvedSegment> = emptyList(),
        config: GeoOverlayConfig = GeoOverlayConfig(),
        parseErrors: List<String> = emptyList(),
    ): OverlayResult {
        val index = FairIdentity.index(fairs)
        val matches = records.map { it to FairIdentity.find(index, it.baseAddress, it.baseWeekday) }
        val perFair = matches.mapNotNull { (_, m) -> (m as? FairIdentity.Match.Found)?.fair?.id }.groupingBy { it }.eachCount()
        val replacements = mutableMapOf<String, LatLng>()
        val decisions = matches.map { (record, match) ->
            val fair = (match as? FairIdentity.Match.Found)?.fair
            val warning = segmentRefWarning(record, fair, segments)
            fun decide(outcome: OverlayOutcome, reason: String) = OverlayDecision(
                record.key, fair?.id, outcome, reason, record.pointStatus, record.segmentStatus, warning,
            )

            val wantsToApply = record.pointStatus == PointStatus.ATIVA && record.key in activated
            when {
                record.pointStatus != PointStatus.ATIVA ->
                    decide(OverlayOutcome.INATIVA, "status_${record.pointStatus.json}")
                record.key !in activated ->
                    decide(OverlayOutcome.INATIVA, "nao_ativada_nesta_build")
                // A partir daqui a correção pretendia ser aplicada: qualquer falha é SUSPENSÃO.
                match is FairIdentity.Match.NotFound -> decide(OverlayOutcome.SUSPENSA, "feira_nao_encontrada")
                match is FairIdentity.Match.Ambiguous -> decide(OverlayOutcome.SUSPENSA, "feira_ambigua(${match.count})")
                fair == null -> decide(OverlayOutcome.SUSPENSA, "feira_nao_encontrada")
                (perFair[fair.id] ?: 0) > 1 -> decide(OverlayOutcome.SUSPENSA, "registro_duplicado_para_a_feira")
                record.operationalPoint == null -> decide(OverlayOutcome.SUSPENSA, "sem_ponto_operacional")
                record.confidence != PointConfidence.A -> decide(OverlayOutcome.SUSPENSA, "confianca_insuficiente(${record.confidence ?: "nenhuma"})")
                record.officialFingerprint == null -> decide(OverlayOutcome.SUSPENSA, "sem_impressao_oficial")
                FairIdentity.fingerprint(fair.location) != record.officialFingerprint ->
                    decide(OverlayOutcome.SUSPENSA, "impressao_divergente(base=${FairIdentity.fingerprint(fair.location)} registro=${record.officialFingerprint})")
                fair.location == null -> decide(OverlayOutcome.SUSPENSA, "feira_sem_coordenada_oficial")
                Geo.haversineMeters(fair.location, record.operationalPoint) > config.maxShiftMeters ->
                    decide(OverlayOutcome.SUSPENSA, "deslocamento_excessivo(${Geo.haversineMeters(fair.location, record.operationalPoint).toInt()}m)")
                else -> {
                    val conflict = segmentConflict(record, fair, segments, config)
                    if (conflict != null) {
                        decide(OverlayOutcome.SUSPENSA, conflict)
                    } else {
                        check(wantsToApply)
                        replacements[fair.id] = record.operationalPoint
                        decide(OverlayOutcome.APLICADA, "aplicada")
                    }
                }
            }
        }
        val resolved = if (replacements.isEmpty()) fairs else fairs.map { f ->
            replacements[f.id]?.let { f.copy(location = it) } ?: f
        }
        return OverlayResult(resolved, decisions, parseErrors)
    }

    /** Trecho aprovado da mesma feira: o ponto operacional precisa estar sobre ele. */
    private fun segmentConflict(record: GeoRecord, fair: Fair, segments: List<ResolvedSegment>, config: GeoOverlayConfig): String? {
        val op = record.operationalPoint ?: return null
        val geometry = segments.firstOrNull { it.fairId == fair.id }?.usableGeometry ?: return null
        val d = Geo.distanceToPathMeters(op, geometry)
        return if (d > config.maxDistanceToSegmentMeters) "conflito_com_trecho(${d.toInt()}m)" else null
    }

    /** Confere se `trecho_ref` aponta para um registro de `trechos.json` da mesma feira. Só aviso. */
    private fun segmentRefWarning(record: GeoRecord, fair: Fair?, segments: List<ResolvedSegment>): String? {
        val ref = record.segmentRef ?: return null
        val code = ref.substringAfter('#', "")
        if (!ref.startsWith("trechos.json#") || code.isEmpty()) return "trecho_ref_formato_invalido"
        val seg = segments.firstOrNull { it.record.officialCode == code } ?: return "trecho_ref_sem_registro($code)"
        if (record.officialCode != null && record.officialCode != code) return "trecho_ref_codigo_diferente($code)"
        if (fair != null && seg.fairId != fair.id) return "trecho_ref_outra_feira(${seg.fairId ?: "sem_feira"})"
        return null
    }

    // ------------------------------------------------------------- texto para o diagnóstico

    /**
     * Uma linha por registro. Suspensões dizem explicitamente que o app voltou à coordenada oficial,
     * sem apresentar isso como garantia de segurança. O status do ponto e o do trecho aparecem
     * separados: ponto operacional aprovado não equivale a trecho validado.
     */
    fun logLines(result: OverlayResult): List<String> =
        result.decisions.map { d ->
            buildString {
                append(d.key).append(" -> ").append(d.fairId ?: "sem_feira")
                append(" ponto_status=").append(d.pointStatus.json)
                append(" trecho_status=").append(d.segmentStatus.json)
                append(" resultado=").append(d.outcome.name)
                append(" motivo=").append(d.reason)
                when (d.outcome) {
                    OverlayOutcome.SUSPENSA -> append(" | correção suspensa: usando a coordenada oficial, que pode estar incorreta (sem garantia de segurança)")
                    OverlayOutcome.INATIVA -> append(" | usando a coordenada oficial")
                    OverlayOutcome.APLICADA -> append(" | ponto operacional aplicado; não valida o trecho interditado")
                }
                d.warning?.let { append(" | aviso=").append(it) }
            }
        } + result.parseErrors.map { "erro_de_leitura: $it" }

    /** Resumo numérico para o evento `geo_overlay_loaded`. */
    fun summary(result: OverlayResult): Map<String, Any?> = mapOf(
        "records" to result.decisions.size,
        "applied" to result.decisions.count { it.outcome == OverlayOutcome.APLICADA },
        "suspended" to result.decisions.count { it.outcome == OverlayOutcome.SUSPENSA },
        "inactive" to result.decisions.count { it.outcome == OverlayOutcome.INATIVA },
        "parse_errors" to result.parseErrors.size,
    )
}
