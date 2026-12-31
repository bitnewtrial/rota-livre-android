package br.com.rotalivre.engine

/** Pedido de rota que o motor envia ao roteador (Mapbox Directions, via SDK). */
data class RouteRequest(
    val origin: LatLng,
    val destination: LatLng,
    /** Rumo do veículo na origem, em graus. Evita rotas que começam com retorno (achado R4). */
    val originBearing: Double?,
    /** Pontos enviados como `exclude=point(...)`. No máximo [FairRules.MAX_EXCLUSION_POINTS]. */
    val exclusions: List<LatLng>,
    /** Pontos de passagem silenciosos (corredor de contorno). */
    val via: List<LatLng> = emptyList(),
)

/** Rota candidata devolvida pelo roteador. [key] identifica o objeto nativo correspondente. */
data class CandidateRoute(
    val key: Int,
    val geometry: List<LatLng>,
    val durationSeconds: Double,
    val distanceMeters: Double,
)

/** Abstração do roteador. Lança exceção em falha de rede, timeout ou resposta inválida. */
fun interface RouteProvider {
    suspend fun fetch(request: RouteRequest): List<CandidateRoute>
}

/**
 * Corredor lateral usado numa tentativa `corridor`. Só diagnóstico.
 * [variant] é a posição na lista de [FairRules.detourCorridors]: lado e afastamento saem dela.
 */
data class CorridorDiagnostic(
    val targetFairId: String,
    /** +1 ou -1, igual ao parâmetro `side` de [FairRules.detourCorridor]. */
    val side: Int,
    val offsetMeters: Double,
    val variant: Int,
)

/**
 * Diagnóstico de UMA candidata devolvida pelo roteador. Só descreve; não participa da decisão.
 * O veredito ([approved], [rejections]) é exatamente o de [FairRules.unsafeInterferences],
 * calculado uma única vez pelo planner.
 */
data class CandidateDiagnostic(
    val key: Int,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val approved: Boolean,
    /** Feiras que reprovaram a candidata, com a menor distância da rota ao ponto. Vazia se aprovada. */
    val rejections: List<FairInterference>,
    /** A candidata segura mais rápida desta tentativa, ou seja, a que o planner devolveria por ela. */
    val bestInAttempt: Boolean,
    /** Mesma lista da candidata (sem cópia), para a comparação observacional fora do planner. */
    val geometry: List<LatLng>,
) {
    /** Motivo legível: "aprovada" ou "raio_120m" (única regra de reprovação do motor). */
    val reason: String get() = if (approved) "aprovada" else "raio_120m"

    override fun toString(): String =
        "CandidateDiagnostic(key=$key, distanceMeters=$distanceMeters, durationSeconds=$durationSeconds, " +
            "approved=$approved, rejections=${rejections.map { it.fair.id }}, bestInAttempt=$bestInAttempt, " +
            "geometry=${geometry.size} pontos)"
}

data class PlanAttempt(
    val index: Int,
    val kind: String,
    val exclusions: Int,
    val via: Int,
    val candidates: Int,
    val unsafeFairIds: List<String>,
    val error: String?,
    val elapsedMs: Long,
    /** Diagnóstico de cada candidata, na ordem devolvida pelo roteador. Só registro. */
    val candidateDetails: List<CandidateDiagnostic> = emptyList(),
    /** Preenchido só nas tentativas `corridor`. Só registro. */
    val corridor: CorridorDiagnostic? = null,
)

sealed class PlanResult {
    abstract val attempts: List<PlanAttempt>

    data class Success(
        val route: CandidateRoute,
        val excludedFairs: Int,
        override val attempts: List<PlanAttempt>,
    ) : PlanResult()

    /** O roteador respondeu, mas nenhuma rota passou na validação. Nunca aceitar em silêncio. */
    data class NoSafeRoute(
        val blockingFairs: List<Fair>,
        override val attempts: List<PlanAttempt>,
    ) : PlanResult()

    /** Nenhuma resposta utilizável do roteador (rede, timeout, erro de API). */
    data class Failed(
        val reason: String,
        override val attempts: List<PlanAttempt>,
    ) : PlanResult()
}

/**
 * Motor de planejamento do Rota Livre.
 *
 * Estratégia:
 * 1. Pede a rota excluindo as feiras ativas relevantes (até 50 pontos).
 * 2. Valida TODAS as candidatas contra TODAS as feiras ativas.
 * 3. Se nenhuma for segura, repete priorizando as feiras que reprovaram.
 * 4. Se ainda falhar, tenta corredores laterais de contorno (plano B da versão web).
 * 5. Sem rota segura dentro do orçamento de tempo: devolve [PlanResult.NoSafeRoute].
 */
class RoutePlanner(
    private val provider: RouteProvider,
    private val clock: () -> Long = System::currentTimeMillis,
    private val budgetMs: Long = 10_000,
    private val maxAttempts: Int = 6,
) {

    suspend fun plan(
        origin: LatLng,
        destination: LatLng,
        originBearing: Double?,
        activeFairs: List<Fair>,
    ): PlanResult {
        val startedAt = clock()
        val attempts = mutableListOf<PlanAttempt>()
        val priority = linkedSetOf<String>()
        val blocking = linkedMapOf<String, Fair>()
        var bestUnsafe: CandidateRoute? = null
        var lastExclusionIds: List<String>? = null
        var anyResponse = false
        var lastError: String? = null

        fun budgetLeft() = clock() - startedAt < budgetMs && attempts.size < maxAttempts

        suspend fun run(kind: String, exclusions: List<Fair>, via: List<LatLng>, corridor: CorridorDiagnostic? = null): CandidateRoute? {
            val t0 = clock()
            val request = RouteRequest(origin, destination, originBearing, exclusions.mapNotNull { it.location }, via)
            val candidates = try {
                provider.fetch(request)
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
                attempts += PlanAttempt(
                    attempts.size + 1, kind, exclusions.size, via.size, 0, emptyList(), lastError, clock() - t0,
                    corridor = corridor,
                )
                return null
            }
            anyResponse = true
            var best: CandidateRoute? = null
            val unsafeIds = mutableListOf<String>()
            val verdicts = mutableListOf<Pair<CandidateRoute, List<FairInterference>>>()
            for (candidate in candidates) {
                val unsafe = FairRules.unsafeInterferences(candidate.geometry, activeFairs, origin, destination)
                verdicts += candidate to unsafe
                if (unsafe.isEmpty()) {
                    if (best == null || candidate.durationSeconds < best.durationSeconds) best = candidate
                } else {
                    unsafe.forEach {
                        unsafeIds += it.fair.id
                        priority += it.fair.id
                        blocking[it.fair.id] = it.fair
                    }
                    if (bestUnsafe == null || candidate.durationSeconds < bestUnsafe!!.durationSeconds) bestUnsafe = candidate
                }
            }
            val elapsed = clock() - t0
            // Só registro, depois da decisão desta tentativa: nada abaixo altera `best`, e o tempo
            // registrado é medido no mesmo ponto de antes.
            val chosen = best
            val details = verdicts.map { (candidate, unsafe) ->
                CandidateDiagnostic(
                    key = candidate.key,
                    distanceMeters = candidate.distanceMeters,
                    durationSeconds = candidate.durationSeconds,
                    approved = unsafe.isEmpty(),
                    rejections = unsafe,
                    bestInAttempt = chosen != null && candidate === chosen,
                    geometry = candidate.geometry,
                )
            }
            attempts += PlanAttempt(
                attempts.size + 1, kind, exclusions.size, via.size, candidates.size,
                unsafeIds.distinct(), null, elapsed,
                candidateDetails = details,
                corridor = corridor,
            )
            return best
        }

        // 1 e 2: exclusões, refinadas pelas feiras que reprovaram.
        for (round in 0 until 2) {
            if (!budgetLeft()) break
            val exclusions = FairRules.exclusionCandidates(
                activeFairs, origin, destination, priority, bestUnsafe?.geometry,
            )
            val ids = exclusions.map { it.id }
            if (ids == lastExclusionIds) break
            lastExclusionIds = ids
            val safe = run(if (round == 0) "exclude" else "exclude-refined", exclusions, emptyList())
            if (safe != null) return PlanResult.Success(safe, exclusions.size, attempts)
            if (!anyResponse && round == 0) {
                // Sem resposta do roteador na primeira tentativa: não adianta refinar.
                break
            }
        }

        // 3: corredores laterais em torno da feira bloqueante mais próxima da melhor rota reprovada.
        val reference = bestUnsafe
        if (reference != null && blocking.isNotEmpty()) {
            val target = FairRules.interferences(reference.geometry, blocking.values.toList()).firstOrNull()?.fair
            if (target != null) {
                val exclusions = FairRules.exclusionCandidates(activeFairs, origin, destination, priority, reference.geometry)
                    .filter { it.id != target.id }
                for ((variant, corridor) in FairRules.detourCorridors(target, reference.geometry).withIndex()) {
                    if (!budgetLeft()) break
                    val safe = run("corridor", exclusions, corridor, corridorDiagnostic(target, variant))
                    if (safe != null) return PlanResult.Success(safe, exclusions.size, attempts)
                }
            }
        }

        return if (anyResponse) {
            PlanResult.NoSafeRoute(blocking.values.toList(), attempts)
        } else {
            PlanResult.Failed(lastError ?: "Sem resposta do serviço de rotas", attempts)
        }
    }

    companion object {
        /**
         * Lado e afastamento da variante [variant] de [FairRules.detourCorridors], que gera, para cada
         * afastamento de [FairRules.DETOUR_OFFSETS_METERS], primeiro o lado +1 e depois o lado -1.
         * Só diagnóstico. A correspondência é conferida em teste contra [FairRules.detourCorridor].
         */
        fun corridorDiagnostic(target: Fair, variant: Int): CorridorDiagnostic = CorridorDiagnostic(
            targetFairId = target.id,
            side = if (variant % 2 == 0) 1 else -1,
            offsetMeters = FairRules.DETOUR_OFFSETS_METERS.getOrElse(variant / 2) { Double.NaN },
            variant = variant,
        )
    }
}
