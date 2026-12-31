package br.com.rotalivre.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * P1: interdição por trecho em modo observacional.
 *
 * ATENÇÃO: as geometrias de trecho usadas aqui são SINTÉTICAS e existem só nos testes. Elas não
 * representam a Rua Ibiajara real. O arquivo do app (`trechos.json`) fica com geometria pendente.
 */
class SegmentShadowTest {
    private val ibiajara = Fair("feira-974", "Xv de Novembro", "Rua Ibiajara,478", 6, LatLng(-23.529037, -46.43468))

    /** Ponto a [m] metros do ponto da feira, numa rua sintética leste-oeste. */
    private fun at(m: Double, northMeters: Double = 0.0): LatLng {
        val p = Geo.offsetPoint(ibiajara.location!!, kotlin.math.abs(m), if (m < 0) 270.0 else 90.0)
        return if (northMeters == 0.0) p else Geo.offsetPoint(p, kotlin.math.abs(northMeters), if (northMeters > 0) 0.0 else 180.0)
    }

    private fun street(from: Double, to: Double, north: Double = 0.0, n: Int = 80): List<LatLng> =
        (0..n).map { at(from + (to - from) * it / n, north) }

    /** Rua norte-sul sintética que cruza a rua da feira em x = [x] metros do ponto. */
    private fun crossStreet(x: Double, fromNorth: Double, toNorth: Double, n: Int = 60): List<LatLng> =
        (0..n).map { at(x, fromNorth + (toNorth - fromNorth) * it / n) }

    private fun record(
        status: SegmentGeometryStatus,
        geometry: List<LatLng>,
        closed: Boolean? = null,
        address: String = "Rua Ibiajara,478",
        day: Int = 6,
    ) = SegmentRecord("7052-1", address, day, status, geometry, closed, if (geometry.isEmpty()) null else "teste sintético")

    /** Trecho sintético de 477 m, de -200 m a +277 m do ponto (só para teste). */
    private val syntheticSegment = street(-200.0, 277.0, n = 10)

    private fun shadowWith(rec: SegmentRecord, fairs: List<Fair> = listOf(ibiajara)) =
        SegmentShadow(SegmentCatalog.resolve(listOf(rec), fairs))

    private fun observe(shadow: SegmentShadow, path: List<LatLng>, origin: LatLng, destination: LatLng): SegmentObservation {
        val unsafe = FairRules.unsafeInterferences(path, listOf(ibiajara), origin, destination)
        return shadow.observe(path, origin, destination, listOf(ibiajara), unsafe).single()
    }

    // ------------------------------------------------------------- identificação estável

    @Test
    fun recordIsLinkedByAddressAndWeekdayNotByListPosition() {
        val others = (0 until 5).map { Fair("feira-$it", "X", "Rua Outra,$it", 6, LatLng(-23.5, -46.5)) }
        val moved = ibiajara.copy(id = "feira-3", address = "RUA  IBIAJARA, 478")
        val fairs = others.take(3) + moved + others.drop(3)
        val resolved = SegmentCatalog.resolve(listOf(record(SegmentGeometryStatus.PENDING, emptyList())), fairs).single()
        assertEquals("feira-3", resolved.fairId)
        assertNull(resolved.problem)
        assertEquals("7052-1", resolved.record.officialCode)
    }

    @Test
    fun unresolvedOrAmbiguousRecordsAreFlaggedAndNeverObserved() {
        val wrongDay = SegmentCatalog.resolve(listOf(record(SegmentGeometryStatus.PENDING, emptyList(), day = 3)), listOf(ibiajara)).single()
        assertNull(wrongDay.fairId)
        assertEquals("feira_nao_encontrada", wrongDay.problem)
        val twin = ibiajara.copy(id = "feira-999")
        val ambiguous = SegmentCatalog.resolve(listOf(record(SegmentGeometryStatus.PENDING, emptyList())), listOf(ibiajara, twin)).single()
        assertNull(ambiguous.fairId)
        assertEquals("feira_ambigua(2)", ambiguous.problem)
        val shadow = SegmentShadow(listOf(wrongDay, ambiguous))
        assertTrue(shadow.observe(street(-300.0, 300.0), at(-300.0), at(300.0), listOf(ibiajara, twin), emptyList()).isEmpty())
    }

    @Test
    fun addressNormalization() {
        assertEquals("ruaibiajara478", SegmentCatalog.normalizeAddress("Rua Ibiajara,478"))
        assertEquals("ruaibiajara478", SegmentCatalog.normalizeAddress("  RUA IBIAJARA, 478 "))
        assertEquals("avsaojoao10", SegmentCatalog.normalizeAddress("Av. São João, 10"))
    }

    // ------------------------------------------------------------- geometria pendente

    @Test
    fun pendingGeometryIsIgnoredEvenIfFilled() {
        val filled = SegmentCatalog.resolve(listOf(record(SegmentGeometryStatus.PENDING, syntheticSegment)), listOf(ibiajara)).single()
        assertNull(filled.usableGeometry)
        assertEquals("geometria_pendente_ignorada", filled.problem)
        val o = observe(SegmentShadow(listOf(filled)), street(-300.0, 300.0), at(-300.0), at(300.0))
        assertEquals(SegmentVerdict.UNAVAILABLE, o.segmentVerdict)
        assertEquals(SegmentComparison.SEGMENT_UNAVAILABLE, o.comparison)
        assertNull(o.segmentWouldBlock)
    }

    @Test
    fun pendingRecordStillReportsTheCurrentCircleVerdict() {
        val shadow = shadowWith(record(SegmentGeometryStatus.PENDING, emptyList()))
        val through = observe(shadow, street(-300.0, 300.0), at(-300.0), at(300.0))
        assertTrue(through.circleBlocks)
        assertEquals(0.0, through.minDistanceToFairPointMeters, 1.0)
        val far = observe(shadow, street(-300.0, 300.0, north = 300.0), at(-300.0, 300.0), at(300.0, 300.0))
        assertFalse(far.circleBlocks)
        assertEquals(300.0, far.minDistanceToFairPointMeters, 2.0)
    }

    @Test
    fun validatedButBrokenGeometryIsUnusable() {
        val broken = SegmentCatalog.resolve(listOf(record(SegmentGeometryStatus.VALIDATED, listOf(at(0.0)))), listOf(ibiajara)).single()
        assertNull(broken.usableGeometry)
        assertEquals("geometria_validada_invalida", broken.problem)
    }

    @Test
    fun inactiveFairIsNotObserved() {
        val shadow = shadowWith(record(SegmentGeometryStatus.PENDING, emptyList()))
        assertTrue(shadow.observe(street(-300.0, 300.0), at(-300.0), at(300.0), emptyList(), emptyList()).isEmpty())
    }

    // ------------------------------------------------------------- comparação com geometria sintética

    @Test
    fun routeAlongTheSegmentTraversesAndBothBlock() {
        val shadow = shadowWith(record(SegmentGeometryStatus.VALIDATED, syntheticSegment))
        val o = observe(shadow, street(-400.0, 400.0), at(-400.0), at(400.0))
        assertEquals(SegmentVerdict.TRAVERSES, o.segmentVerdict)
        assertEquals(SegmentComparison.BOTH_BLOCK, o.comparison)
        assertEquals(477.0, o.overlapMeters, 15.0)
    }

    @Test
    fun parallelStreetInsideTheRadiusIsACircleOnlyBlock() {
        // Paralela a 80 m: dentro do raio de 120 m, mas sem bancas.
        val shadow = shadowWith(record(SegmentGeometryStatus.VALIDATED, syntheticSegment))
        val o = observe(shadow, street(-400.0, 400.0, north = 80.0), at(-400.0, 80.0), at(400.0, 80.0))
        assertTrue(o.circleBlocks)
        assertEquals(SegmentVerdict.CLEAR, o.segmentVerdict)
        assertEquals(SegmentComparison.CIRCLE_ONLY, o.comparison)
    }

    @Test
    fun crossingDependsOnIntersectionData() {
        val path = crossStreet(60.0, -300.0, 300.0)
        val origin = path.first()
        val destination = path.last()
        val unknown = observe(shadowWith(record(SegmentGeometryStatus.VALIDATED, syntheticSegment, closed = null)), path, origin, destination)
        assertEquals(SegmentVerdict.CROSSES, unknown.segmentVerdict)
        assertNull(unknown.segmentWouldBlock)
        assertEquals(SegmentComparison.UNDETERMINED, unknown.comparison)
        val open = observe(shadowWith(record(SegmentGeometryStatus.VALIDATED, syntheticSegment, closed = false)), path, origin, destination)
        assertEquals(SegmentComparison.CIRCLE_ONLY, open.comparison)
        val closed = observe(shadowWith(record(SegmentGeometryStatus.VALIDATED, syntheticSegment, closed = true)), path, origin, destination)
        assertEquals(SegmentComparison.BOTH_BLOCK, closed.comparison)
        assertTrue(unknown.overlapMeters < 25.0)
    }

    @Test
    fun segmentEndBeyondTheRadiusIsASegmentOnlyBlock() {
        // A rota entra só na ponta leste do trecho (de +277 a +180 m), a mais de 120 m do ponto.
        val path = crossStreet(400.0, 300.0, 0.0) + street(400.0, 180.0).drop(1) + crossStreet(180.0, 0.0, 300.0).drop(1)
        val o = observe(shadowWith(record(SegmentGeometryStatus.VALIDATED, syntheticSegment)), path, path.first(), path.last())
        assertFalse(o.circleBlocks)
        assertEquals(SegmentVerdict.TRAVERSES, o.segmentVerdict)
        assertEquals(SegmentComparison.SEGMENT_ONLY, o.comparison)
    }

    @Test
    fun destinationOnTheSegmentIsFlagged() {
        val shadow = shadowWith(record(SegmentGeometryStatus.VALIDATED, syntheticSegment))
        val o = observe(shadow, street(-400.0, 112.0), at(-400.0), at(112.0))
        assertTrue(o.destinationOnSegment)
        assertFalse(o.originOnSegment)
        assertEquals(SegmentVerdict.TRAVERSES, o.segmentVerdict)
    }

    @Test
    fun undirectedDifferenceTreatsBothDirectionsAsAligned() {
        assertEquals(0.0, SegmentShadow.undirectedDifference(90.0, 90.0), 1e-9)
        assertEquals(0.0, SegmentShadow.undirectedDifference(90.0, 270.0), 1e-9)
        assertEquals(90.0, SegmentShadow.undirectedDifference(0.0, 90.0), 1e-9)
        assertEquals(10.0, SegmentShadow.undirectedDifference(355.0, 5.0), 1e-9)
        assertEquals(10.0, SegmentShadow.undirectedDifference(175.0, 5.0), 1e-9)
    }

    @Test
    fun observationTextForTheLog() {
        val pending = observe(shadowWith(record(SegmentGeometryStatus.PENDING, emptyList())), street(-300.0, 300.0), at(-300.0), at(300.0))
        assertEquals(
            "trecho[7052-1/feira-974] circ=BLOQUEIA ponto=0m seg=UNAVAILABLE cmp=SEGMENT_UNAVAILABLE",
            CandidateLog.observation(pending),
        )
        val resolved = SegmentCatalog.resolve(listOf(record(SegmentGeometryStatus.PENDING, emptyList())), listOf(ibiajara))
        assertEquals(
            listOf("7052-1 -> feira-974 geometria=PENDING pontos=0 utilizavel=false cruzamentos=desconhecido problema=-"),
            CandidateLog.segments(resolved),
        )
    }

    // ------------------------------------------------------------- arquivos reais do app

    private fun asset(name: String): File {
        // Testes unitários rodam com o diretório do módulo `app` como diretório atual.
        val f = File("src/main/assets/$name")
        assertTrue("arquivo não encontrado: ${f.absolutePath}", f.exists())
        return f
    }

    @Test
    fun appSegmentFileHasIbiajaraPendingWithoutGeometry() {
        val text = asset("trechos.json").readText(Charsets.UTF_8)
        assertEquals(1, Regex("\"codigo_oficial\"\\s*:\\s*\"7052-1\"").findAll(text).count())
        assertTrue(Regex("\"geometria_status\"\\s*:\\s*\"pendente\"").containsMatchIn(text))
        assertTrue(Regex("\"geometria\"\\s*:\\s*\\[\\s*]").containsMatchIn(text))
        assertTrue(Regex("\"endereco\"\\s*:\\s*\"Rua Ibiajara,478\"\\s*,\\s*\"dia\"\\s*:\\s*6").containsMatchIn(text))
        assertFalse("nenhum trecho validado nesta etapa", Regex("\"geometria_status\"\\s*:\\s*\"validada\"").containsMatchIn(text))
    }

    @Test
    fun ibiajaraExistsExactlyOnceInTheFairBaseOnSaturday() {
        val text = asset("feiras.json").readText(Charsets.UTF_8)
        val hits = Regex("\\{[^{}]*\"address\"\\s*:\\s*\"Rua Ibiajara,478\"[^{}]*}").findAll(text).map { it.value }.toList()
        assertEquals(1, hits.size)
        assertTrue(hits.single(), Regex("\"day\"\\s*:\\s*6").containsMatchIn(hits.single()))
    }

    @Test
    fun fairBaseIsUnchanged() {
        val sha = MessageDigest.getInstance("SHA-256").digest(asset("feiras.json").readBytes()).joinToString("") { "%02x".format(it) }
        // SHA-256 registrado na Fase A (10/12/2026): aaad97d8…900d6.
        assertTrue(sha, sha.startsWith("aaad97d8") && sha.endsWith("900d6"))
    }
}
