package br.com.rotalivre.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.random.Random

private fun <T> runSyncDiag(block: suspend () -> T): T {
    var outcome: Result<T>? = null
    block.startCoroutine(object : Continuation<T> {
        override val context: CoroutineContext = EmptyCoroutineContext
        override fun resumeWith(result: Result<T>) { outcome = result }
    })
    return outcome!!.getOrThrow()
}

/**
 * P0: diagnóstico individual das candidatas.
 * O ponto central é [plannerDecidesExactlyLikeTheFrozenOriginal]: o registro novo não pode mudar
 * nenhuma decisão, tentativa, pedido ou tempo medido.
 */
class CandidateDiagnosticsTest {
    private val west = LatLng(-23.5600, -46.6600)
    private val east = LatLng(-23.5600, -46.6400)
    private val fairOnAvenue = Fair("feira-1", "Feira Teste", "Rua Teste, 100", 3, LatLng(-23.5600, -46.6500))

    private fun line(a: LatLng, b: LatLng, n: Int = 40): List<LatLng> =
        (0..n).map { i -> LatLng(a.lat + (b.lat - a.lat) * i / n, a.lng + (b.lng - a.lng) * i / n) }

    private fun detour(northDegrees: Double): List<LatLng> =
        line(west, LatLng(west.lat + northDegrees, -46.6560)) +
            line(LatLng(west.lat + northDegrees, -46.6560), LatLng(west.lat + northDegrees, -46.6440)) +
            line(LatLng(west.lat + northDegrees, -46.6440), east)

    private val direct = line(west, east)

    // ------------------------------------------------------------- equivalência com o original

    /** Roteador falso determinístico: a resposta depende só da semente e da ordem da chamada. */
    private class ScriptedProvider(private val seed: Int, private val routes: List<List<LatLng>>) : RouteProvider {
        private var call = 0
        private var key = 0
        val requests = mutableListOf<RouteRequest>()
        override suspend fun fetch(request: RouteRequest): List<CandidateRoute> {
            requests += request
            val r = Random(seed * 7919 + call++)
            if (r.nextInt(10) == 0) throw IOException("falha simulada")
            val n = r.nextInt(0, 4)
            return (0 until n).map {
                val geometry = routes[r.nextInt(routes.size)]
                CandidateRoute(++key, geometry, 60.0 + r.nextInt(600), 1000.0 + r.nextInt(5000))
            }
        }
    }

    private fun counterClock(): () -> Long { var t = 0L; return { t += 700; t } }

    private fun strip(result: PlanResult): List<PlanAttempt> =
        result.attempts.map { it.copy(candidateDetails = emptyList(), corridor = null) }

    @Test
    fun plannerDecidesExactlyLikeTheFrozenOriginal() {
        val routes = listOf(direct, detour(0.0011), detour(0.0030), detour(0.0055), line(west, LatLng(-23.5500, -46.6500)) + line(LatLng(-23.5500, -46.6500), east))
        val fairsPool = listOf(
            fairOnAvenue,
            Fair("feira-2", "B", "Rua B, 1", 3, LatLng(-23.5590, -46.6560)),
            Fair("feira-3", "C", "Rua C, 1", 3, LatLng(-23.5545, -46.6500)),
            Fair("feira-4", "D", "Rua D, 1", 3, LatLng(-23.5600, -46.6440)),
            Fair("feira-5", "E", "Rua E, 1", 3, LatLng(-23.6000, -46.7000)),
        )
        var successes = 0
        var noSafe = 0
        var failed = 0
        for (seed in 0 until 600) {
            val pick = Random(seed)
            val fairs = fairsPool.filter { pick.nextBoolean() }
            val bearing = if (pick.nextBoolean()) 90.0 else null
            val refProvider = ScriptedProvider(seed, routes)
            val newProvider = ScriptedProvider(seed, routes)
            val expected = runSyncDiag { ReferenceRoutePlannerV0(refProvider, clock = counterClock()).plan(west, east, bearing, fairs) }
            val actual = runSyncDiag { RoutePlanner(newProvider, clock = counterClock()).plan(west, east, bearing, fairs) }
            assertEquals("cenário $seed: tipo", expected.javaClass, actual.javaClass)
            assertEquals("cenário $seed: tentativas", strip(expected), strip(actual))
            assertEquals("cenário $seed: pedidos ao roteador", refProvider.requests, newProvider.requests)
            when (expected) {
                is PlanResult.Success -> {
                    successes++
                    actual as PlanResult.Success
                    assertEquals("cenário $seed: rota", expected.route, actual.route)
                    assertEquals("cenário $seed: excluídas", expected.excludedFairs, actual.excludedFairs)
                }
                is PlanResult.NoSafeRoute -> {
                    noSafe++
                    assertEquals("cenário $seed: bloqueio", expected.blockingFairs, (actual as PlanResult.NoSafeRoute).blockingFairs)
                }
                is PlanResult.Failed -> {
                    failed++
                    assertEquals("cenário $seed: motivo", expected.reason, (actual as PlanResult.Failed).reason)
                }
            }
        }
        // O conjunto de cenários precisa exercitar os três desfechos.
        assertTrue("sucessos=$successes", successes > 50)
        assertTrue("sem rota=$noSafe", noSafe > 20)
        assertTrue("falhas=$failed", failed > 5)
    }

    // ------------------------------------------------------------- conteúdo do diagnóstico

    @Test
    fun everyCandidateIsRecordedWithTheEngineVerdict() {
        val provider = RouteProvider { req ->
            if (req.via.isEmpty()) {
                listOf(
                    CandidateRoute(1, direct, 100.0, 2040.0),
                    CandidateRoute(2, detour(0.0011), 130.0, 2300.0),
                )
            } else {
                listOf(CandidateRoute(3, detour(0.0055), 200.0, 3200.0), CandidateRoute(4, detour(0.0030), 180.0, 2800.0))
            }
        }
        val result = runSyncDiag { RoutePlanner(provider).plan(west, east, null, listOf(fairOnAvenue)) }
        assertTrue(result is PlanResult.Success)
        for (attempt in result.attempts) {
            assertEquals(attempt.candidates, attempt.candidateDetails.size)
            for (d in attempt.candidateDetails) {
                val expected = FairRules.unsafeInterferences(d.geometry, listOf(fairOnAvenue), west, east)
                assertEquals(expected, d.rejections)
                assertEquals(expected.isEmpty(), d.approved)
                assertEquals(if (d.approved) "aprovada" else "raio_120m", d.reason)
            }
            val safe = attempt.candidateDetails.filter { it.approved }
            val best = attempt.candidateDetails.filter { it.bestInAttempt }
            if (safe.isEmpty()) {
                assertTrue(best.isEmpty())
            } else {
                assertEquals(1, best.size)
                assertEquals(safe.minByOrNull { it.durationSeconds }!!.key, best.single().key)
            }
        }
        val first = result.attempts.first().candidateDetails
        assertEquals(listOf(1, 2), first.map { it.key })
        assertEquals(2040.0, first[0].distanceMeters, 0.0)
        assertEquals(100.0, first[0].durationSeconds, 0.0)
        assertFalse(first[0].approved)
        assertEquals(listOf("feira-1"), first[0].rejections.map { it.fair.id })
        // O escolhido no fim é a melhor candidata da última tentativa.
        val chosen = result.attempts.last().candidateDetails.single { it.bestInAttempt }
        assertEquals((result as PlanResult.Success).route.key, chosen.key)
    }

    @Test
    fun corridorDiagnosticMatchesTheCorridorActuallyUsed() {
        val corridors = FairRules.detourCorridors(fairOnAvenue, direct)
        assertEquals(6, corridors.size)
        corridors.forEachIndexed { variant, points ->
            val d = RoutePlanner.corridorDiagnostic(fairOnAvenue, variant)
            assertEquals(points, FairRules.detourCorridor(fairOnAvenue, direct, d.side, d.offsetMeters))
            assertEquals("feira-1", d.targetFairId)
            assertEquals(variant, d.variant)
        }
    }

    @Test
    fun corridorAttemptsCarryTheirCorridorAndOthersDoNot() {
        val seenVia = mutableListOf<List<LatLng>>()
        val provider = RouteProvider { req ->
            if (req.via.isEmpty()) listOf(CandidateRoute(1, direct, 100.0, 2040.0))
            else {
                seenVia += req.via
                // Os dois primeiros corredores continuam pela feira; o terceiro desvia.
                if (seenVia.size < 3) listOf(CandidateRoute(10 + seenVia.size, direct, 100.0, 2040.0))
                else listOf(CandidateRoute(20, detour(0.0055), 200.0, 3200.0))
            }
        }
        val result = runSyncDiag { RoutePlanner(provider).plan(west, east, null, listOf(fairOnAvenue)) }
        assertTrue(result is PlanResult.Success)
        val corridorAttempts = result.attempts.filter { it.kind == "corridor" }
        assertEquals(3, corridorAttempts.size)
        assertEquals(listOf(1, -1, 1), corridorAttempts.map { it.corridor!!.side })
        assertEquals(listOf(320.0, 320.0, 480.0), corridorAttempts.map { it.corridor!!.offsetMeters })
        corridorAttempts.zip(seenVia).forEach { (attempt, via) ->
            val c = attempt.corridor!!
            assertEquals(via, FairRules.detourCorridor(fairOnAvenue, direct, c.side, c.offsetMeters))
        }
        result.attempts.filter { it.kind != "corridor" }.forEach { assertNull(it.corridor) }
    }

    // ------------------------------------------------------------- texto do registro

    @Test
    fun logLinesShowDistanceDurationVerdictReasonAndChoice() {
        val provider = RouteProvider { req ->
            if (req.via.isEmpty()) listOf(CandidateRoute(1, direct, 100.0, 2040.0))
            else listOf(CandidateRoute(2, detour(0.0055), 200.0, 3200.0))
        }
        val result = runSyncDiag { RoutePlanner(provider).plan(west, east, null, listOf(fairOnAvenue)) }
        val lines = CandidateLog.lines(result.attempts, approved = true)
        assertEquals(result.attempts.sumOf { maxOf(1, it.candidateDetails.size) }, lines.size)
        assertTrue(lines[0], lines[0].startsWith("t1:exclude ex=1 via=0 c1 2040m 100s REPROVADA motivo=raio_120m:feira-1@0m"))
        assertTrue(lines[0], lines[0].endsWith("melhor_da_tentativa=false escolhida=false"))
        val last = lines.last()
        assertTrue(last, last.contains(":corridor corredor=lado+1/320m alvo=feira-1"))
        assertTrue(last, last.contains("c2 3200m 200s APROVADA motivo=aprovada melhor_da_tentativa=true escolhida=true"))
        assertEquals(1, lines.count { it.contains("escolhida=true") })
    }

    @Test
    fun noRouteDecisionMarksNothingAsChosen() {
        val provider = RouteProvider { _ -> listOf(CandidateRoute(1, direct, 100.0, 2040.0)) }
        val result = runSyncDiag { RoutePlanner(provider).plan(west, east, null, listOf(fairOnAvenue)) }
        assertTrue(result is PlanResult.NoSafeRoute)
        val lines = CandidateLog.lines(result.attempts, approved = false)
        assertTrue(lines.isNotEmpty())
        assertTrue(lines.none { it.contains("escolhida=true") })
        assertTrue(lines.all { it.contains("REPROVADA motivo=raio_120m:feira-1@") })
    }

    @Test
    fun failedAttemptIsLoggedWithoutCandidates() {
        val provider = RouteProvider { _ -> throw IOException("sem rede") }
        val result = runSyncDiag { RoutePlanner(provider).plan(west, east, null, listOf(fairOnAvenue)) }
        assertTrue(result is PlanResult.Failed)
        assertEquals(listOf("t1:exclude ex=1 via=0 sem_candidatas erro=sem rede"), CandidateLog.lines(result.attempts, approved = false))
    }

    @Test
    fun observerErrorStaysInItsOwnLine() {
        val provider = RouteProvider { _ ->
            listOf(CandidateRoute(1, direct, 100.0, 2040.0), CandidateRoute(2, detour(0.0055), 200.0, 3200.0))
        }
        val result = runSyncDiag { RoutePlanner(provider).plan(west, east, null, listOf(fairOnAvenue)) }
        var calls = 0
        val lines = CandidateLog.lines(result.attempts, approved = true) { d ->
            calls++
            if (d.key == 1) throw IllegalStateException("falha do observador") else emptyList()
        }
        assertEquals(2, calls)
        assertTrue(lines[0], lines[0].endsWith("erro_observador=falha do observador"))
        assertFalse(lines[1], lines[1].contains("erro_observador"))
        assertTrue(lines[1], lines[1].contains("escolhida=true"))
    }

    @Test
    fun ibiajaraCorridorPathIsFullyRecorded() {
        // Mesmo cenário sintético de IbiajaraScenarioTest: destino a 112 m, dentro do raio.
        val fair = Fair("feira-974", "Xv de Novembro", "Rua Ibiajara,478", 6, LatLng(-23.529037, -46.43468))
        fun at(m: Double) = Geo.offsetPoint(fair.location!!, kotlin.math.abs(m), if (m < 0) 270.0 else 90.0)
        fun street(from: Double, to: Double) = (0..60).map { at(from + (to - from) * it / 60) }
        fun north(p: LatLng, m: Double) = Geo.offsetPoint(p, m, 0.0)
        val origin = at(-208.0)
        val destination = at(112.0)
        val opposite = listOf(origin, north(origin, 400.0), north(at(400.0), 400.0), at(400.0)) + street(400.0, 112.0)
        val provider = RouteProvider { req ->
            if (req.via.isEmpty()) listOf(CandidateRoute(1, street(-208.0, 112.0), 60.0, 320.0))
            else listOf(CandidateRoute(2, opposite, 240.0, 1500.0))
        }
        val result = runSyncDiag { RoutePlanner(provider).plan(origin, destination, 90.0, listOf(fair)) }
        assertTrue(result is PlanResult.Success)
        val lines = CandidateLog.lines(result.attempts, approved = true)
        assertTrue(lines[0], lines[0].startsWith("t1:exclude ex=0 via=0 c1 320m 60s REPROVADA motivo=raio_120m:feira-974@0m"))
        assertTrue(lines[1], lines[1].contains("t2:corridor corredor=lado+1/320m alvo=feira-974 ex=0 via=3 c2 1500m 240s APROVADA"))
        assertTrue(lines[1], lines[1].endsWith("escolhida=true"))
    }
}
