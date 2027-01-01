package br.com.rotalivre.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.random.Random

private fun <T> runSyncGeo(block: suspend () -> T): T {
    var outcome: Result<T>? = null
    block.startCoroutine(object : Continuation<T> {
        override val context: CoroutineContext = EmptyCoroutineContext
        override fun resumeWith(result: Result<T>) { outcome = result }
    })
    return outcome!!.getOrThrow()
}

/**
 * E1: identidade estável, validação, suspensão com motivo, reversão e equivalência.
 * As coordenadas operacionais usadas aqui são SINTÉTICAS (só teste); o arquivo do app não tem nenhuma.
 */
class GeoOverlayTest {
    private val official = LatLng(-23.538025, -46.427191)
    private val santaEdith = Fair("feira-695", "Jardim Santa Helena", "Rua Santa Edith,100", 5, official)
    private val other = Fair("feira-1", "Outra", "Rua Outra,10", 5, LatLng(-23.55, -46.44))
    private val third = Fair("feira-2", "Terceira", "Rua Terceira,20", 6, LatLng(-23.56, -46.45))
    private val base = listOf(other, santaEdith, third)

    /** Ponto sintético a cerca de 60 m do oficial. */
    private val shifted = Geo.offsetPoint(official, 60.0, 300.0)

    private fun record(
        status: PointStatus = PointStatus.ATIVA,
        operational: LatLng? = shifted,
        confidence: PointConfidence? = PointConfidence.A,
        fingerprint: String? = FairIdentity.fingerprint(official),
        address: String = "Rua Santa Edith,100",
        day: Int = 5,
        code: String? = "6056-9",
        segmentRef: String? = null,
    ) = GeoRecord(
        officialCode = code, codeStatus = null, baseAddress = address, baseWeekday = day,
        officialPoint = official, officialSource = "teste", officialFingerprint = fingerprint,
        operationalPoint = operational, operationalSource = "teste sintético",
        pointStatus = status, confidence = confidence, segmentRef = segmentRef,
        segmentStatus = SegmentDataStatus.SEM_DADOS, evidenceCount = 0, historyCount = 0,
    )

    private fun resolve(records: List<GeoRecord>, activated: Set<String> = setOf("6056-9"), fairs: List<Fair> = base, segments: List<ResolvedSegment> = emptyList()) =
        GeoOverlay.resolve(fairs, records, activated, segments)

    // ------------------------------------------------------------- aplicação (só quando tudo vale)

    @Test
    fun appliesOnlyWhenActiveActivatedConfidentAndCoherent() {
        val r = resolve(listOf(record()))
        val d = r.decisions.single()
        assertEquals(OverlayOutcome.APLICADA, d.outcome)
        assertEquals("feira-695", d.fairId)
        assertEquals(shifted, r.fairs.single { it.id == "feira-695" }.location)
        // As outras feiras ficam exatamente como estavam.
        assertEquals(other, r.fairs.single { it.id == "feira-1" })
        assertEquals(third, r.fairs.single { it.id == "feira-2" })
        assertTrue(GeoOverlay.logLines(r).single().contains("não valida o trecho interditado"))
    }

    @Test
    fun inactiveStatusesNeverApply() {
        for (status in PointStatus.entries.filter { it != PointStatus.ATIVA }) {
            val r = resolve(listOf(record(status = status)))
            val d = r.decisions.single()
            assertEquals(status.name, OverlayOutcome.INATIVA, d.outcome)
            assertEquals("status_${status.json}", d.reason)
            assertSame(base, r.fairs)
        }
    }

    @Test
    fun activeButNotActivatedInThisBuildIsInactive() {
        val r = resolve(listOf(record()), activated = emptySet())
        assertEquals(OverlayOutcome.INATIVA, r.decisions.single().outcome)
        assertEquals("nao_ativada_nesta_build", r.decisions.single().reason)
        assertSame(base, r.fairs)
    }

    // ------------------------------------------------------------- suspensão com motivo explícito

    private fun assertSuspended(r: OverlayResult, reasonPrefix: String) {
        val d = r.decisions.single()
        assertEquals(OverlayOutcome.SUSPENSA, d.outcome)
        assertTrue(d.reason, d.reason.startsWith(reasonPrefix))
        assertTrue(d.usesOfficial)
        assertSame(base, r.fairs)
        val line = GeoOverlay.logLines(r).single()
        assertTrue(line, line.contains("correção suspensa: usando a coordenada oficial"))
        assertTrue(line, line.contains("sem garantia de segurança"))
    }

    @Test
    fun divergentFingerprintSuspends() = assertSuspended(resolve(listOf(record(fingerprint = "-23.000000,-46.000000"))), "impressao_divergente")

    @Test
    fun missingFingerprintSuspends() = assertSuspended(resolve(listOf(record(fingerprint = null))), "sem_impressao_oficial")

    @Test
    fun confidenceBelowASuspends() {
        assertSuspended(resolve(listOf(record(confidence = PointConfidence.B))), "confianca_insuficiente(B)")
        assertSuspended(resolve(listOf(record(confidence = null))), "confianca_insuficiente(nenhuma)")
    }

    @Test
    fun missingOperationalPointSuspends() = assertSuspended(resolve(listOf(record(operational = null))), "sem_ponto_operacional")

    @Test
    fun excessiveShiftSuspends() =
        assertSuspended(resolve(listOf(record(operational = Geo.offsetPoint(official, 800.0, 0.0)))), "deslocamento_excessivo")

    @Test
    fun unknownOrAmbiguousFairSuspends() {
        assertSuspended(resolve(listOf(record(address = "Rua Inexistente,1"))), "feira_nao_encontrada")
        assertSuspended(resolve(listOf(record(day = 6))), "feira_nao_encontrada")
        val twin = santaEdith.copy(id = "feira-999")
        val r = GeoOverlay.resolve(base + twin, listOf(record()), setOf("6056-9"))
        assertEquals(OverlayOutcome.SUSPENSA, r.decisions.single().outcome)
        assertEquals("feira_ambigua(2)", r.decisions.single().reason)
        assertEquals(base + twin, r.fairs)
    }

    @Test
    fun duplicateRecordsForTheSameFairSuspendBoth() {
        val r = resolve(listOf(record(), record(code = null)), activated = setOf("6056-9", FairIdentity.baseKey("Rua Santa Edith,100", 5)))
        assertEquals(2, r.decisions.size)
        assertTrue(r.decisions.all { it.outcome == OverlayOutcome.SUSPENSA && it.reason == "registro_duplicado_para_a_feira" })
        assertSame(base, r.fairs)
    }

    // ------------------------------------------------------------- conflito com trecho

    private fun segment(geometry: List<LatLng>, fairId: String? = "feira-695", code: String = "6056-9") = ResolvedSegment(
        SegmentRecord(code, "Rua Santa Edith,100", 5, SegmentGeometryStatus.VALIDATED, geometry, null, "teste sintético"),
        fairId, null,
    )

    @Test
    fun operationalPointOffTheApprovedSegmentSuspends() {
        val farLine = listOf(Geo.offsetPoint(official, 200.0, 90.0), Geo.offsetPoint(official, 400.0, 90.0))
        assertSuspended(resolve(listOf(record()), segments = listOf(segment(farLine))), "conflito_com_trecho")
    }

    @Test
    fun operationalPointOnTheApprovedSegmentApplies() {
        val line = listOf(Geo.offsetPoint(shifted, 100.0, 0.0), Geo.offsetPoint(shifted, 100.0, 180.0))
        val r = resolve(listOf(record()), segments = listOf(segment(line)))
        assertEquals(OverlayOutcome.APLICADA, r.decisions.single().outcome)
    }

    @Test
    fun pendingSegmentGeometryDoesNotCreateConflict() {
        val pending = ResolvedSegment(SegmentRecord("6056-9", "Rua Santa Edith,100", 5, SegmentGeometryStatus.PENDING, emptyList(), null, null), "feira-695", null)
        assertEquals(OverlayOutcome.APLICADA, resolve(listOf(record()), segments = listOf(pending)).decisions.single().outcome)
    }

    @Test
    fun segmentReferenceIsCheckedButOnlyWarns() {
        val ok = segment(emptyList(), code = "6056-9")
        val good = resolve(listOf(record(status = PointStatus.PROPOSTA, segmentRef = "trechos.json#6056-9")), segments = listOf(ok))
        assertNull(good.decisions.single().warning)
        val missing = resolve(listOf(record(status = PointStatus.PROPOSTA, segmentRef = "trechos.json#9999-9")), segments = listOf(ok))
        assertEquals("trecho_ref_sem_registro(9999-9)", missing.decisions.single().warning)
        val otherFair = resolve(listOf(record(status = PointStatus.PROPOSTA, segmentRef = "trechos.json#6056-9")), segments = listOf(segment(emptyList(), fairId = "feira-1")))
        assertEquals("trecho_ref_outra_feira(feira-1)", otherFair.decisions.single().warning)
        assertEquals("trecho_ref_formato_invalido", resolve(listOf(record(status = PointStatus.PROPOSTA, segmentRef = "x"))).decisions.single().warning)
    }

    // ------------------------------------------------------------- ponto x trecho

    @Test
    fun pointAndSegmentStatusesStaySeparateInTheLog() {
        val r = resolve(listOf(record()))
        val line = GeoOverlay.logLines(r).single()
        assertTrue(line, line.contains("ponto_status=ativa trecho_status=sem_dados"))
        // Aplicar o ponto não muda o status do trecho.
        assertEquals(SegmentDataStatus.SEM_DADOS, r.decisions.single().segmentStatus)
    }

    // ------------------------------------------------------------- identidade estável e reversão

    @Test
    fun reorderedBaseGetsTheSameCorrectionOnTheSameFair() {
        repeat(20) { seed ->
            val shuffled = base.shuffled(Random(seed)).mapIndexed { i, f -> f.copy(id = "feira-$i") }
            val r = GeoOverlay.resolve(shuffled, listOf(record()), setOf("6056-9"))
            val target = r.fairs.single { it.address == "Rua Santa Edith,100" }
            assertEquals(shifted, target.location)
            assertEquals(target.id, r.decisions.single().fairId)
            r.fairs.filter { it.address != "Rua Santa Edith,100" }.forEach { f ->
                assertEquals(shuffled.single { it.id == f.id }, f)
            }
        }
    }

    @Test
    fun revocationAndDeactivationRestoreTheOfficialList() {
        assertEquals(OverlayOutcome.APLICADA, resolve(listOf(record())).decisions.single().outcome)
        assertSame(base, resolve(listOf(record(status = PointStatus.REVOGADA))).fairs)
        assertSame(base, resolve(listOf(record()), activated = emptySet()).fairs)
        assertSame(base, resolve(emptyList()).fairs)
    }

    @Test
    fun parseErrorsAreReportedInTheLog() {
        val r = GeoOverlay.resolve(base, emptyList(), emptySet(), parseErrors = listOf("json_invalido: x"))
        assertEquals(listOf("erro_de_leitura: json_invalido: x"), GeoOverlay.logLines(r))
        assertEquals(1, GeoOverlay.summary(r)["parse_errors"])
    }

    // ------------------------------------------------------------- equivalência com o original

    @Test
    fun withoutActivationThePlannerDecidesExactlyLikeTheOriginal() {
        val west = LatLng(-23.5380, -46.4320)
        val east = LatLng(-23.5380, -46.4220)
        fun line(a: LatLng, b: LatLng, n: Int = 30) = (0..n).map { LatLng(a.lat + (b.lat - a.lat) * it / n, a.lng + (b.lng - a.lng) * it / n) }
        val routes = listOf(line(west, east), line(west, LatLng(-23.5350, -46.4270)) + line(LatLng(-23.5350, -46.4270), east), line(west, LatLng(-23.5320, -46.4270)) + line(LatLng(-23.5320, -46.4270), east))
        val records = listOf(record(status = PointStatus.PROPOSTA), record(), record(status = PointStatus.ATIVA, confidence = PointConfidence.B))
        for (seed in 0 until 200) {
            val r = GeoOverlay.resolve(base, records, activated = emptySet())
            assertSame(base, r.fairs)
            fun provider() = object : RouteProvider {
                var call = 0; var key = 0
                override suspend fun fetch(request: RouteRequest): List<CandidateRoute> {
                    val rnd = Random(seed * 7919 + call++)
                    if (rnd.nextInt(10) == 0) throw IOException("falha simulada")
                    return (0 until rnd.nextInt(0, 4)).map { CandidateRoute(++key, routes[rnd.nextInt(routes.size)], 60.0 + rnd.nextInt(600), 1000.0 + rnd.nextInt(5000)) }
                }
            }
            fun clock(): () -> Long { var t = 0L; return { t += 700; t } }
            val active = r.fairs.filter { it.weekday == 5 }
            val expected = runSyncGeo { ReferenceRoutePlannerV0(provider(), clock = clock()).plan(west, east, null, base.filter { it.weekday == 5 }) }
            val actual = runSyncGeo { RoutePlanner(provider(), clock = clock()).plan(west, east, null, active) }
            assertEquals("cenário $seed", expected.javaClass, actual.javaClass)
            assertEquals("cenário $seed", expected.attempts, actual.attempts.map { it.copy(candidateDetails = emptyList(), corridor = null) })
            if (expected is PlanResult.Success) assertEquals(expected.route, (actual as PlanResult.Success).route)
        }
    }
}
