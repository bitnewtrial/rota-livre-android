package br.com.rotalivre.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

private fun <T> runSyncIbiajara(block: suspend () -> T): T {
    var outcome: Result<T>? = null
    block.startCoroutine(object : Continuation<T> {
        override val context: CoroutineContext = EmptyCoroutineContext
        override fun resumeWith(result: Result<T>) { outcome = result }
    })
    return outcome!!.getOrThrow()
}

/**
 * Cenário da Rua Ibiajara (feira-974, sábado), com a coordenada REAL da feira da base.
 *
 * ATENÇÃO: a rua, a origem e o destino são SINTÉTICOS (rua reta passando pelo ponto da feira,
 * distâncias aproximadas). Estes testes provam como as regras do motor se comportam nessas
 * geometrias; não provam como é a rota real da Mapbox nem onde a busca coloca os endereços.
 * Isso só os registros `route_audit` do aparelho mostram.
 */
class IbiajaraScenarioTest {
    private val fair = Fair("feira-974", "Xv de Novembro", "Rua Ibiajara,478", 6, LatLng(-23.529037, -46.43468))
    private val fairs = listOf(fair)

    /** Ponto na rua sintética, a [m] metros do ponto da feira (negativo = lado da origem). */
    private fun at(m: Double): LatLng = Geo.offsetPoint(fair.location!!, kotlin.math.abs(m), if (m < 0) 270.0 else 90.0)

    private fun street(from: Double, to: Double, n: Int = 60): List<LatLng> = (0..n).map { at(from + (to - from) * it / n) }

    private fun north(p: LatLng, m: Double) = Geo.offsetPoint(p, m, 0.0)

    private val origin = at(-208.0)
    private val destination = at(112.0)

    /** Chegada pelo lado oposto: contorna a quadra pelo norte e entra na rua a 400 m depois da feira. */
    private val oppositeSide: List<LatLng> =
        listOf(origin, north(origin, 400.0), north(at(400.0), 400.0), at(400.0)) + street(400.0, 112.0)

    @Test
    fun saturdayMakesFair974Active() {
        val saturday = 6
        assertEquals(listOf("feira-974"), FairCalendar.activeFairs(fairs, saturday, 10 * 60).map { it.id })
        assertTrue(FairCalendar.activeFairs(fairs, 0, 10 * 60).isEmpty())
    }

    @Test
    fun directPassageThroughFairIsRejected() {
        val path = street(-208.0, 112.0)
        assertEquals(listOf("feira-974"), FairRules.unsafeInterferences(path, fairs, origin, destination).map { it.fair.id })
        val audit = RouteAudit.audit(path, fairs, origin, destination)
        assertEquals(FairPassage.CROSSES, audit.nearby.single().passage)
        assertEquals(AccessClass.APPROVED_BUT_UNSAFE, RouteAudit.classifyApproved(audit))
    }

    @Test
    fun arrivalFromOppositeSideIsAllowedAndFlaggedAsPossibleRestriction() {
        assertTrue(FairRules.unsafeInterferences(oppositeSide, fairs, origin, destination).isEmpty())
        val audit = RouteAudit.audit(oppositeSide, fairs, origin, destination)
        val f = audit.nearby.single()
        assertEquals(FairPassage.DESTINATION_ARRIVAL_ALLOWED, f.passage)
        assertTrue(f.destinationInside)
        assertFalse(f.originInside)
        assertFalse(f.toleranceUsed)
        assertEquals(AccessClass.POSSIBLE_DESTINATION_RESTRICTION, RouteAudit.classifyApproved(audit))
    }

    @Test
    fun destinationWithinToleranceOfFairPointAllowsDirectPassage() {
        // Comportamento ATUAL documentado: destino a 10 m do ponto da feira (dentro dos 12 m de
        // tolerância). A rota direta pelo centro é aprovada. O diagnóstico marca a tolerância.
        val near = at(10.0)
        val path = street(-208.0, 10.0)
        assertTrue(FairRules.unsafeInterferences(path, fairs, origin, near).isEmpty())
        val f = RouteAudit.audit(path, fairs, origin, near).nearby.single()
        assertEquals(FairPassage.DESTINATION_ARRIVAL_ALLOWED, f.passage)
        assertTrue(f.toleranceUsed)
    }

    @Test
    fun destinationAt30mStillRejectsDirectPassage() {
        val near = at(30.0)
        assertEquals(1, FairRules.unsafeInterferences(street(-208.0, 30.0), fairs, origin, near).size)
    }

    @Test
    fun fairContainingDestinationIsNotSentToExclude() {
        // Regra existente: o carro precisa chegar; quem barra a travessia é a validação.
        assertTrue(FairRules.exclusionCandidates(fairs, origin, destination).isEmpty())
        assertEquals(listOf("feira-974"), RouteAudit.fairsContaining(destination, fairs).map { it.fair.id })
        assertTrue(RouteAudit.fairsContaining(origin, fairs).isEmpty())
    }

    @Test
    fun plannerApprovesOnlyTheOppositeSideRoute() {
        // Roteador sintético: sem pontos de passagem devolve a rota direta pela feira;
        // com corredor, devolve a chegada pelo lado oposto.
        val provider = RouteProvider { req ->
            if (req.via.isEmpty()) listOf(CandidateRoute(1, street(-208.0, 112.0), 60.0, 320.0))
            else listOf(CandidateRoute(2, oppositeSide, 240.0, 1500.0))
        }
        val result = runSyncIbiajara { RoutePlanner(provider).plan(origin, destination, 90.0, fairs) }
        assertTrue("resultado: $result", result is PlanResult.Success)
        result as PlanResult.Success
        assertEquals(2, result.route.key)
        assertEquals("feira-974", result.attempts.first().unsafeFairIds.single())
        // Com a feira fora do exclude, a rodada refinada repetiria o mesmo pedido e é pulada.
        assertTrue(result.attempts.none { it.kind == "exclude-refined" })
        assertTrue(result.attempts.any { it.kind == "corridor" })
        val audit = RouteAudit.audit(result.route.geometry, fairs, origin, destination)
        assertTrue(audit.unsafeFairIds.isEmpty())
    }

    @Test
    fun plannerRefusesWhenOnlyDirectPassageExistsAndClassifiesDestination() {
        val provider = RouteProvider { _ -> listOf(CandidateRoute(1, street(-208.0, 112.0), 60.0, 320.0)) }
        val result = runSyncIbiajara { RoutePlanner(provider).plan(origin, destination, 90.0, fairs) }
        assertTrue("resultado: $result", result is PlanResult.NoSafeRoute)
        assertEquals(listOf("feira-974"), (result as PlanResult.NoSafeRoute).blockingFairs.map { it.id })
        assertEquals(AccessClass.DESTINATION_POSSIBLY_INACCESSIBLE, RouteAudit.classifyNoRoute(destination, fairs))
        assertEquals(AccessClass.NO_SAFE_ROUTE, RouteAudit.classifyNoRoute(at(-600.0), fairs))
    }

    @Test
    fun replanFromInsideTheFairZoneStillValidates() {
        // Recálculo com o carro já dentro do raio (a 40 m antes do centro), indo para o destino.
        val inside = at(-40.0)
        val forward = street(-40.0, 112.0)
        assertEquals(1, FairRules.unsafeInterferences(forward, fairs, inside, destination).size)
        val back = listOf(inside, at(-208.0), north(at(-208.0), 400.0), north(at(400.0), 400.0), at(400.0)) + street(400.0, 112.0)
        assertTrue(FairRules.unsafeInterferences(back, fairs, inside, destination).isEmpty())
        assertEquals(FairPassage.ORIGIN_AND_DESTINATION_ALLOWED, RouteAudit.audit(back, fairs, inside, destination).nearby.single().passage)
    }
}
