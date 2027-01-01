package br.com.rotalivre.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/**
 * E1: leitor de `geo_inteligencia.json`, arquivos inválidos e conferência dos arquivos reais do app.
 */
class GeoOverlayFileTest {

    private fun asset(name: String): File {
        val f = File("src/main/assets/$name")
        assertTrue("arquivo não encontrado: ${f.absolutePath}", f.exists())
        return f
    }

    /** Lê feiras.json como o FairRepository (mesma posição, dia e coordenada), sem org.json. */
    private fun appFairs(): List<Fair> {
        val array = MiniJson.parse(asset("feiras.json").readText(Charsets.UTF_8)) as List<*>
        return array.mapIndexed { i, item ->
            val o = item as Map<*, *>
            val lat = o["lat"] as? Double
            val lng = o["lng"] as? Double
            Fair(
                id = "feira-$i",
                name = (o["name"] as? String).orEmpty(),
                address = (o["address"] as? String).orEmpty(),
                weekday = FairCalendar.parseWeekday((o["day"] as? Double)?.toInt()),
                location = if (lat == null || lng == null) null else LatLng(lat, lng),
            )
        }
    }

    private val segmentCodes = listOf("7052-1")

    // ------------------------------------------------------------- arquivo real

    @Test
    fun appFileHasTheThreeProofOfConceptRecordsAllInactive() {
        val parsed = GeoOverlay.parse(asset("geo_inteligencia.json").readText(Charsets.UTF_8))
        assertEquals(emptyList<String>(), parsed.errors)
        assertEquals(3, parsed.records.size)
        assertEquals(listOf("Rua Santa Edith,100", "Rua Antonio Crespo,50", "Rua Ibiajara,478"), parsed.records.map { it.baseAddress })
        assertTrue("nenhum registro ativo na E1", parsed.records.none { it.pointStatus == PointStatus.ATIVA })
        assertTrue("nenhum ponto operacional inventado", parsed.records.all { it.operationalPoint == null && it.confidence == null })
        assertEquals(listOf(PointStatus.PROPOSTA, PointStatus.EM_INVESTIGACAO, PointStatus.OFICIAL_MANTIDO), parsed.records.map { it.pointStatus })
        assertEquals(listOf(SegmentDataStatus.SEM_DADOS, SegmentDataStatus.SEM_DADOS, SegmentDataStatus.PENDENTE), parsed.records.map { it.segmentStatus })
        assertEquals(listOf("6056-9", null, "7052-1"), parsed.records.map { it.officialCode })
        assertTrue(parsed.records.all { it.evidenceCount > 0 && it.historyCount > 0 })
    }

    @Test
    fun appRecordsLinkToTheRightFairsWithMatchingFingerprints() {
        val fairs = appFairs()
        assertEquals(975, fairs.size)
        val parsed = GeoOverlay.parse(asset("geo_inteligencia.json").readText(Charsets.UTF_8))
        val index = FairIdentity.index(fairs)
        val found = parsed.records.map { r -> (FairIdentity.find(index, r.baseAddress, r.baseWeekday) as FairIdentity.Match.Found).fair }
        assertEquals(listOf("feira-695", "feira-779", "feira-974"), found.map { it.id })
        parsed.records.zip(found).forEach { (r, f) -> assertEquals(r.baseAddress, r.officialFingerprint, FairIdentity.fingerprint(f.location)) }
    }

    @Test
    fun appFilesResolveToTheUnchangedOfficialListWithoutWarnings() {
        val fairs = appFairs()
        val parsed = GeoOverlay.parse(asset("geo_inteligencia.json").readText(Charsets.UTF_8))
        val segments = SegmentCatalog.resolve(
            listOf(SegmentRecord("7052-1", "Rua Ibiajara,478", 6, SegmentGeometryStatus.PENDING, emptyList(), null, null)), fairs,
        )
        val r = GeoOverlay.resolve(fairs, parsed.records, activated = emptySet(), segments = segments, parseErrors = parsed.errors)
        assertSame(fairs, r.fairs)
        assertTrue(r.decisions.all { it.outcome == OverlayOutcome.INATIVA && it.warning == null })
        assertEquals(mapOf("records" to 3, "applied" to 0, "suspended" to 0, "inactive" to 3, "parse_errors" to 0), GeoOverlay.summary(r))
        assertTrue(segmentCodes.all { code -> segments.any { it.record.officialCode == code && it.fairId == "feira-974" } })
    }

    @Test
    fun officialBaseAndSegmentFileAreUnchanged() {
        val sha = MessageDigest.getInstance("SHA-256").digest(asset("feiras.json").readBytes()).joinToString("") { "%02x".format(it) }
        assertTrue(sha, sha.startsWith("aaad97d8") && sha.endsWith("900d6"))
        val trechos = asset("trechos.json").readText(Charsets.UTF_8)
        assertTrue(Regex("\"geometria_status\"\\s*:\\s*\"pendente\"").containsMatchIn(trechos))
    }

    // ------------------------------------------------------------- arquivos inválidos

    @Test
    fun malformedJsonYieldsNoRecordsAndAnError() {
        val p = GeoOverlay.parse("{ \"feiras\": [ { \"vinculo_base\": ")
        assertTrue(p.records.isEmpty())
        assertTrue(p.errors.single(), p.errors.single().startsWith("json_invalido"))
    }

    @Test
    fun missingListYieldsStructureError() {
        val p = GeoOverlay.parse("{ \"versao\": 1 }")
        assertTrue(p.records.isEmpty())
        assertTrue(p.errors.single().startsWith("estrutura_invalida"))
    }

    @Test
    fun invalidRecordsAreDroppedWithReasonAndValidOnesKept() {
        val text = """
            { "feiras": [
              { "vinculo_base": { "endereco": "Rua A,1", "dia": 5 }, "ponto_status": "ativa_demais", "trecho_status": "sem_dados" },
              { "vinculo_base": { "endereco": "", "dia": 9 }, "ponto_status": "proposta", "trecho_status": "sem_dados" },
              { "vinculo_base": { "endereco": "Rua B,2", "dia": 3 }, "ponto_status": "proposta", "trecho_status": "xyz" },
              { "vinculo_base": { "endereco": "Rua C,3", "dia": 2 }, "ponto_status": "ativa", "trecho_status": "sem_dados", "ponto_confianca": "Z" },
              { "vinculo_base": { "endereco": "Rua D,4", "dia": 1 }, "ponto_status": "ativa", "trecho_status": "sem_dados", "ponto_operacional": { "lat": 999, "lng": 0 } },
              { "vinculo_base": { "endereco": "Rua E,5", "dia": 4 }, "ponto_status": "proposta", "trecho_status": "pendente" }
            ] }
        """.trimIndent()
        val p = GeoOverlay.parse(text)
        assertEquals(listOf("Rua E,5"), p.records.map { it.baseAddress })
        assertEquals(5, p.errors.size)
        assertTrue(p.errors[0], p.errors[0].contains("ponto_status desconhecido"))
        assertTrue(p.errors[1], p.errors[1].contains("endereco ausente") && p.errors[1].contains("dia inválido"))
        assertTrue(p.errors[2], p.errors[2].contains("trecho_status desconhecido"))
        assertTrue(p.errors[3], p.errors[3].contains("ponto_confianca inválida"))
        assertTrue(p.errors[4], p.errors[4].contains("ponto_operacional sem lat/lng válidos"))
    }

    @Test
    fun anInvalidFileLeavesTheOfficialListUntouched() {
        val fairs = appFairs()
        val p = GeoOverlay.parse("not json")
        val r = GeoOverlay.resolve(fairs, p.records, activated = setOf("6056-9"), parseErrors = p.errors)
        assertSame(fairs, r.fairs)
        assertFalse(GeoOverlay.logLines(r).isEmpty())
    }

    // ------------------------------------------------------------- leitor JSON mínimo

    @Test
    fun miniJsonParsesStandardValues() {
        val v = MiniJson.parse("""{"a":[1,-2.5e1,true,false,null,"x\"\\\u00e9\n"],"b":{}}""") as Map<*, *>
        assertEquals(listOf(1.0, -25.0, true, false, null, "x\"\\é\n"), v["a"])
        assertEquals(emptyMap<String, Any?>(), v["b"])
        assertNull(MiniJson.parse("null"))
    }

    @Test
    fun miniJsonRejectsInvalidInput() {
        for (bad in listOf("", "{", "[1,]x", "{\"a\" 1}", "\"abc", "tru", "{\"a\":1} extra", "[01.2.3]")) {
            val failed = try { MiniJson.parse(bad); false } catch (e: MiniJson.ParseException) { true }
            assertTrue("deveria falhar: $bad", failed)
        }
    }

    // ------------------------------------------------------------- identidade

    @Test
    fun fingerprintAndKeyFormats() {
        assertEquals("-23.529037,-46.434680", FairIdentity.fingerprint(LatLng(-23.529037, -46.43468)))
        assertNull(FairIdentity.fingerprint(null))
        assertEquals("ruasantaedith100|5", FairIdentity.baseKey("  RUA SANTA EDITH, 100 ", 5))
        assertEquals("ruax1|-", FairIdentity.baseKey("Rua X,1", null))
        assertEquals(FairIdentity.normalizeAddress("Av. São João, 10"), SegmentCatalog.normalizeAddress("Av. São João, 10"))
    }
}
