package br.com.rotalivre.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/** Executa uma função suspensa de forma síncrona (os roteadores falsos não suspendem). */
private fun <T> runSync(block: suspend () -> T): T {
    var outcome: Result<T>? = null
    block.startCoroutine(object : Continuation<T> {
        override val context: CoroutineContext = EmptyCoroutineContext
        override fun resumeWith(result: Result<T>) { outcome = result }
    })
    return outcome!!.getOrThrow()
}

class EngineTest {
    // Avenida fictícia de oeste para leste em São Paulo.
    private val west = LatLng(-23.5600, -46.6600)
    private val east = LatLng(-23.5600, -46.6400)
    private val fairOnAvenue = Fair("feira-1", "Feira Teste", "Rua Teste, 100", 3, LatLng(-23.5600, -46.6500))
    private val farFair = Fair("feira-2", "Feira Longe", "Rua Longe, 1", 3, LatLng(-23.6000, -46.7000))

    private fun line(a: LatLng, b: LatLng, n: Int = 40): List<LatLng> =
        (0..n).map { i -> LatLng(a.lat + (b.lat - a.lat) * i / n, a.lng + (b.lng - a.lng) * i / n) }

    /** Rota que contorna pelo norte, ~600 m acima da avenida. */
    private val northDetour: List<LatLng> = run {
        val north = 0.0055
        line(west, LatLng(west.lat + north, -46.6560)) +
            line(LatLng(west.lat + north, -46.6560), LatLng(west.lat + north, -46.6440)) +
            line(LatLng(west.lat + north, -46.6440), east)
    }

    @Test
    fun haversineMatchesKnownDistance() {
        val d = Geo.haversineMeters(west, east)
        // 0,02° de longitude a 23,56° S ≈ 2,04 km
        assertTrue("distância $d", d in 2000.0..2080.0)
    }

    @Test
    fun weekdayParsingFollowsWebRules() {
        assertEquals(0, FairCalendar.parseWeekday(0))
        assertEquals(2, FairCalendar.parseWeekday("Terça-feira"))
        assertEquals(6, FairCalendar.parseWeekday("SÁBADO"))
        assertEquals(null, FairCalendar.parseWeekday("xyz"))
    }

    @Test
    fun fairWithoutHoursBlocksWholeDay() {
        assertEquals(FairStatus.ACTIVE, FairCalendar.status(fairOnAvenue, 3, 23 * 60))
        assertEquals(FairStatus.OTHER_DAY, FairCalendar.status(fairOnAvenue, 4, 10 * 60))
        val withHours = fairOnAvenue.copy(startMinutes = 7 * 60, endMinutes = 13 * 60)
        assertEquals(FairStatus.TODAY_LATER, FairCalendar.status(withHours, 3, 5 * 60))
        assertEquals(FairStatus.ACTIVE, FairCalendar.status(withHours, 3, 6 * 60 + 30))
        assertEquals(FairStatus.TODAY_ENDED, FairCalendar.status(withHours, 3, 15 * 60))
    }

    @Test
    fun directRouteThroughFairIsUnsafe() {
        val unsafe = FairRules.unsafeInterferences(line(west, east), listOf(fairOnAvenue, farFair), west, east)
        assertEquals(listOf("feira-1"), unsafe.map { it.fair.id })
    }

    @Test
    fun detourOutsideRadiusIsSafe() {
        val unsafe = FairRules.unsafeInterferences(northDetour, listOf(fairOnAvenue), west, east)
        assertTrue(unsafe.isEmpty())
    }

    @Test
    fun originInsideRadiusAllowsLeavingAwayFromCenter() {
        // Origem 80 m a leste da feira, saindo para leste: permitido.
        val origin = Geo.offsetPoint(fairOnAvenue.location!!, 80.0, 90.0)
        val leaving = line(origin, east)
        assertTrue(FairRules.unsafeInterferences(leaving, listOf(fairOnAvenue), origin, east).isEmpty())
        // Mesma origem, mas atravessando a feira para oeste: proibido.
        val crossing = line(origin, west)
        assertEquals(1, FairRules.unsafeInterferences(crossing, listOf(fairOnAvenue), origin, west).size)
    }

    @Test
    fun exclusionCandidatesRespectLimitAndPriority() {
        val many = (0 until 80).map { i ->
            Fair("f$i", "F$i", "", 3, LatLng(-23.5600 + (i % 10) * 0.0005, -46.6600 + (i / 10) * 0.0025))
        }
        val chosen = FairRules.exclusionCandidates(many, west, east, priority = setOf("f79"))
        assertEquals(FairRules.MAX_EXCLUSION_POINTS, chosen.size)
        assertEquals("f79", chosen.first().id)
    }

    @Test
    fun exclusionSkipsFairContainingDestination() {
        val atDestination = Fair("dest", "", "", 3, Geo.offsetPoint(east, 50.0, 0.0))
        val chosen = FairRules.exclusionCandidates(listOf(atDestination, fairOnAvenue), west, east)
        assertEquals(listOf("feira-1"), chosen.map { it.id })
    }

    @Test
    fun corridorPointsStayOutsideRadius() {
        val corridors = FairRules.detourCorridors(fairOnAvenue, line(west, east))
        assertEquals(6, corridors.size)
        corridors.flatten().forEach { p ->
            assertTrue(Geo.haversineMeters(p, fairOnAvenue.location!!) > FairRules.BLOCK_RADIUS_METERS)
        }
    }

    @Test
    fun plannerReturnsSafeRouteWhenRouterHonorsExclusions() {
        val provider = RouteProvider { req ->
            if (req.exclusions.isNotEmpty()) listOf(CandidateRoute(1, northDetour, 400.0, 2600.0))
            else listOf(CandidateRoute(0, line(west, east), 300.0, 2040.0))
        }
        val result = runSync { RoutePlanner(provider).plan(west, east, 90.0, listOf(fairOnAvenue)) }
        assertTrue(result is PlanResult.Success)
        assertEquals(1, (result as PlanResult.Success).route.key)
    }

    @Test
    fun plannerNeverAcceptsRouteThroughFair() {
        // Roteador "teimoso": sempre devolve a rota pela feira (exclusão de melhor esforço falhou).
        val provider = RouteProvider { _ -> listOf(CandidateRoute(0, line(west, east), 300.0, 2040.0)) }
        val result = runSync { RoutePlanner(provider).plan(west, east, null, listOf(fairOnAvenue)) }
        assertTrue("resultado: $result", result is PlanResult.NoSafeRoute)
        assertEquals(listOf("feira-1"), (result as PlanResult.NoSafeRoute).blockingFairs.map { it.id })
    }

    @Test
    fun plannerFallsBackToCorridor() {
        // Exclusão ignorada pelo roteador, mas pontos de passagem obedecidos.
        val provider = RouteProvider { req ->
            if (req.via.isNotEmpty()) listOf(CandidateRoute(7, listOf(req.origin) + req.via + listOf(req.destination), 500.0, 3000.0))
            else listOf(CandidateRoute(0, line(west, east), 300.0, 2040.0))
        }
        val result = runSync { RoutePlanner(provider).plan(west, east, null, listOf(fairOnAvenue)) }
        assertTrue("resultado: $result", result is PlanResult.Success)
        assertEquals(7, (result as PlanResult.Success).route.key)
        assertTrue(result.attempts.any { it.kind == "corridor" })
    }

    @Test
    fun plannerReportsFailureWhenRouterIsDown() {
        val provider = RouteProvider { _ -> throw IllegalStateException("timeout") }
        val result = runSync { RoutePlanner(provider).plan(west, east, null, listOf(fairOnAvenue)) }
        assertTrue(result is PlanResult.Failed)
    }

    @Test
    fun plannerPicksFastestSafeCandidate() {
        val slowSafe = CandidateRoute(1, northDetour, 600.0, 2700.0)
        val fastSafe = CandidateRoute(2, northDetour, 420.0, 2650.0)
        val unsafeFastest = CandidateRoute(3, line(west, east), 200.0, 2040.0)
        val provider = RouteProvider { _ -> listOf(unsafeFastest, slowSafe, fastSafe) }
        val result = runSync { RoutePlanner(provider).plan(west, east, null, listOf(fairOnAvenue)) }
        assertEquals(2, (result as PlanResult.Success).route.key)
    }

    @Test
    fun plannerRespectsTimeBudget() {
        var now = 0L
        val provider = RouteProvider { _ ->
            now += 6_000 // cada chamada "demora" 6 s
            listOf(CandidateRoute(0, line(west, east), 300.0, 2040.0))
        }
        val result = runSync { RoutePlanner(provider, clock = { now }, budgetMs = 10_000).plan(west, east, null, listOf(fairOnAvenue)) }
        assertTrue(result is PlanResult.NoSafeRoute)
        assertTrue("tentativas: ${result.attempts.size}", result.attempts.size <= 2)
    }
}
