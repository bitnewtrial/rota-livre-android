package br.com.rotalivre.data

import br.com.rotalivre.engine.Geo
import br.com.rotalivre.engine.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lógica da busca de destinos. Os pontos dos estabelecimentos são os devolvidos pelo /retrieve
 * real da Mapbox Search Box em 11/12/2026 (Playground oficial), não valores inventados.
 */
class PlaceSearchLogicTest {

    // ---------- sessão (session_token)

    private fun counterTokens(): SearchSessionTokens {
        var n = 0
        return SearchSessionTokens { "t${++n}" }
    }

    @Test
    fun suggestsShareTokenAndRetrieveClosesSession() {
        val tokens = counterTokens()
        assertEquals("t1", tokens.forSuggest(0))
        assertEquals("t1", tokens.forSuggest(1_000))
        assertEquals("t1", tokens.forSuggest(2_000))
        assertEquals("t1", tokens.forRetrieve())
        assertEquals("t2", tokens.forSuggest(3_000))
    }

    @Test
    fun newTokenAfterFiftySuggests() {
        val tokens = counterTokens()
        repeat(SearchSessionTokens.MAX_SUGGESTS) { assertEquals("t1", tokens.forSuggest(it * 100L)) }
        assertEquals("t2", tokens.forSuggest(6_000))
    }

    @Test
    fun newTokenAfterIdleTimeout() {
        val tokens = counterTokens()
        assertEquals("t1", tokens.forSuggest(0))
        assertEquals("t1", tokens.forSuggest(SearchSessionTokens.MAX_IDLE_MS))
        assertEquals("t2", tokens.forSuggest(SearchSessionTokens.MAX_IDLE_MS * 2 + 1))
    }

    @Test
    fun endStartsFreshSession() {
        val tokens = counterTokens()
        tokens.forSuggest(0)
        tokens.end()
        assertEquals("t2", tokens.forSuggest(10))
    }

    @Test
    fun retrieveWithoutSuggestStillGetsToken() {
        val tokens = counterTokens()
        assertEquals("t1", tokens.forRetrieve())
        assertEquals("t2", tokens.forSuggest(0))
    }

    // ---------- tipo de consulta e ordenação

    @Test
    fun addressQueriesAreRecognized() {
        assertTrue(PlaceSearchLogic.looksLikeAddress("Rua Ibiajara 478"))
        assertTrue(PlaceSearchLogic.looksLikeAddress("Avenida Aricanduva"))
        assertTrue(PlaceSearchLogic.looksLikeAddress("av paulista"))
        assertTrue(PlaceSearchLogic.looksLikeAddress("R. Gonçalves Crespo"))
        assertTrue(PlaceSearchLogic.looksLikeAddress("Estrada da Fazenda do Carmo"))
        assertTrue(PlaceSearchLogic.looksLikeAddress("08270-070"))
    }

    @Test
    fun placeNameQueriesAreNotAddresses() {
        listOf(
            "Shopping Aricanduva", "Sesc Itaquera", "Neo Química Arena", "Parque do Carmo",
            "Poupatempo Itaquera", "Aeroporto de Congonhas", "Hospital Santa Marcelina Itaquera",
            "Terminal Rodoviário Tietê", "Ruamar Lanches", "Avenue Café",
        ).forEach { assertFalse(it, PlaceSearchLogic.looksLikeAddress(it)) }
    }

    private fun poi(i: Int) = SearchItem.Poi("id$i", "POI $i", "Endereço $i", null)
    private fun address(i: Int) = SearchItem.Address(Place("Rua $i", "São Paulo", LatLng(-23.5, -46.5)))

    @Test
    fun nameQueryPutsEstablishmentsFirstAndKeepsAddresses() {
        val merged = PlaceSearchLogic.merge("Shopping Aricanduva", (1..6).map(::poi), (1..6).map(::address))
        assertEquals(8, merged.size)
        assertTrue(merged.take(6).all { it is SearchItem.Poi })
        assertTrue(merged.drop(6).all { it is SearchItem.Address })
    }

    @Test
    fun addressQueryPutsAddressesFirstAndKeepsEstablishments() {
        val merged = PlaceSearchLogic.merge("Avenida Aricanduva 5555", (1..6).map(::poi), (1..6).map(::address))
        assertEquals(8, merged.size)
        assertTrue(merged.take(6).all { it is SearchItem.Address })
        assertTrue(merged.drop(6).all { it is SearchItem.Poi })
    }

    @Test
    fun withoutEstablishmentsTheAddressSearchIsUnchanged() {
        val addresses = (1..6).map(::address)
        assertEquals(addresses, PlaceSearchLogic.merge("Rua Ibiajara 478", emptyList(), addresses))
        assertEquals(addresses, PlaceSearchLogic.merge("Shopping X", emptyList(), addresses))
    }

    @Test
    fun smallListsAreNotPadded() {
        val merged = PlaceSearchLogic.merge("Sesc Itaquera", (1..2).map(::poi), (1..1).map(::address))
        assertEquals(3, merged.size)
    }

    // ---------- coordenadas e ponto de acesso (dados reais do /retrieve)

    private fun retrieved(name: String, poi: LatLng, vararg routable: LatLng) =
        RetrievedPoi(name, "São Paulo", poi, routable.map { RoutablePoint("POI", it) })

    @Test
    fun routablePointIsUsedAsDestinationWhenClose() {
        // Shopping Penha: ponto de acesso a cerca de 120 m do ponto do local.
        val penha = retrieved("Shopping Penha", LatLng(-23.52524393, -46.54692254), LatLng(-23.524317, -46.547519))
        val d = PlaceSearchLogic.destinationFor(penha) as PoiDestination.Ok
        assertTrue(d.usedRoutablePoint)
        assertEquals(LatLng(-23.524317, -46.547519), d.place.location)
        assertTrue(d.routableOffsetMeters!! in 100.0..140.0)
    }

    @Test
    fun congonhasAccessOnWashingtonLuisIsAccepted() {
        // Aeroporto de Congonhas: ponto de acesso cerca de 245 m a oeste do ponto do local.
        val cgh = retrieved("Aeroporto de Congonhas", LatLng(-23.62576256, -46.65885597), LatLng(-23.625792, -46.661264))
        val d = PlaceSearchLogic.destinationFor(cgh) as PoiDestination.Ok
        assertTrue(d.usedRoutablePoint)
        assertTrue(d.routableOffsetMeters!! in 230.0..260.0)
    }

    @Test
    fun farRoutablePointIsIgnored() {
        val p = LatLng(-23.54078154, -46.47033013) // Shopping Metrô Itaquera
        val far = Geo.offsetPoint(p, 900.0, 90.0)
        val d = PlaceSearchLogic.destinationFor(retrieved("X", p, far)) as PoiDestination.Ok
        assertFalse(d.usedRoutablePoint)
        assertEquals(p, d.place.location)
    }

    @Test
    fun withoutRoutablePointsThePlacePointIsUsed() {
        val p = LatLng(-23.51731714, -46.62441868) // Terminal Tietê
        val d = PlaceSearchLogic.destinationFor(retrieved("Tietê", p)) as PoiDestination.Ok
        assertFalse(d.usedRoutablePoint)
        assertEquals(p, d.place.location)
    }

    @Test
    fun nearestOfSeveralRoutablePointsIsChosen() {
        val p = LatLng(-23.5453324, -46.4742865) // Neo Química Arena
        val near = LatLng(-23.546252, -46.472979)
        val farther = Geo.offsetPoint(p, 400.0, 0.0)
        val d = PlaceSearchLogic.destinationFor(retrieved("Arena", p, farther, near)) as PoiDestination.Ok
        assertEquals(near, d.place.location)
    }

    @Test
    fun placesOutsideGreaterSaoPauloAreRejected() {
        // "Hospital Santa Marcelina" de Porto Velho (RO), que aparecia sem o filtro de região.
        val porto = retrieved("Hospital Santa Marcelina", LatLng(-8.76, -63.90))
        assertTrue(PlaceSearchLogic.destinationFor(porto) is PoiDestination.OutOfArea)
    }

    @Test
    fun allValidatedPlacesAreInsideTheSearchArea() {
        listOf(
            LatLng(-23.54078154, -46.47033013), LatLng(-23.56511369, -46.50746329), LatLng(-23.52524393, -46.54692254),
            LatLng(-23.53881779, -46.57627911), LatLng(-23.5453324, -46.4742865), LatLng(-23.55520619, -46.46148126),
            LatLng(-23.597217, -46.4036495), LatLng(-23.57197017, -46.4520531), LatLng(-23.58256465, -46.47046871),
            LatLng(-23.54170643, -46.47111218), LatLng(-23.51731714, -46.62441868), LatLng(-23.62576256, -46.65885597),
        ).forEach { assertTrue(it.toString(), PlaceSearchLogic.inSearchArea(it)) }
    }

    // ---------- texto da sugestão

    @Test
    fun distanceFormatting() {
        assertEquals("850 m", PlaceSearchLogic.formatDistance(853.0))
        assertEquals("3,2 km", PlaceSearchLogic.formatDistance(3_210.0))
        assertEquals("12 km", PlaceSearchLogic.formatDistance(12_400.0))
    }

    @Test
    fun poiDetailShowsAddressAndDistance() {
        assertEquals("Av. do Contorno, São Paulo · 1,3 km", PlaceSearchLogic.poiDetail("Av. do Contorno, São Paulo", 1_290.0))
        assertEquals("R. Sócrates, São Paulo", PlaceSearchLogic.poiDetail("R. Sócrates, São Paulo", null))
        assertTrue(PlaceSearchLogic.poiDetail("Endereço", 500.0).none { it == '—' })
    }
}
