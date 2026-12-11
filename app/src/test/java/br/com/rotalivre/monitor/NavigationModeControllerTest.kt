package br.com.rotalivre.monitor

import br.com.rotalivre.engine.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** Ciclo de vida: a sessão Mapbox e o monitor nunca podem estar ativos ao mesmo tempo. */
class NavigationModeControllerTest {
    private fun ok(result: ModeResult): List<SessionAction> {
        assertTrue("esperado Ok, veio $result", result is ModeResult.Ok)
        return (result as ModeResult.Ok).actions
    }

    private fun NavigationModeController.neverBoth() =
        assertFalse("Mapbox e monitor ativos ao mesmo tempo", mapboxSessionActive && monitorActive)

    @Test
    fun handoffStopsMapboxBeforeStartingMonitorAndOpeningGoogle() {
        val c = NavigationModeController()
        val actions = ok(c.requestGoogleHandoff())
        assertEquals(
            listOf(SessionAction.STOP_MAPBOX_TRIP_SESSION, SessionAction.START_FAIR_MONITOR, SessionAction.OPEN_GOOGLE_MAPS),
            actions,
        )
        assertEquals(NavMode.GOOGLE_HANDOFF, c.mode)
        assertFalse(c.mapboxSessionActive)
        assertTrue(c.monitorActive)
        c.neverBoth()
    }

    @Test
    fun handoffRefusedDuringRotaLivreNavigation() {
        val c = NavigationModeController()
        ok(c.startRotaLivreNavigation())
        assertTrue(c.requestGoogleHandoff() is ModeResult.Refused)
        assertEquals(NavMode.ROTA_LIVRE_NAVIGATING, c.mode)
        assertTrue(c.mapboxSessionActive)
        c.neverBoth()
    }

    @Test
    fun secondHandoffIsRefused() {
        val c = NavigationModeController()
        ok(c.requestGoogleHandoff())
        assertTrue(c.requestGoogleHandoff() is ModeResult.Refused)
        c.neverBoth()
    }

    @Test
    fun rotaLivreNavigationBlockedWhileGoogleHandoff() {
        val c = NavigationModeController()
        ok(c.requestGoogleHandoff())
        assertTrue(c.startRotaLivreNavigation() is ModeResult.Refused)
        assertFalse(c.mapboxSessionAllowed())
        c.neverBoth()
    }

    @Test
    fun returnStopsMonitorThenRestartsMapbox() {
        val c = NavigationModeController()
        ok(c.requestGoogleHandoff())
        val actions = ok(c.returnToRotaLivre())
        assertEquals(listOf(SessionAction.STOP_FAIR_MONITOR, SessionAction.START_MAPBOX_TRIP_SESSION), actions)
        assertEquals(NavMode.ROTA_LIVRE_IDLE, c.mode)
        assertTrue(c.mapboxSessionActive)
        assertFalse(c.monitorActive)
        assertTrue(c.mapboxSessionAllowed())
    }

    @Test
    fun returnAfterMonitorEndedByItselfOnlyRestartsMapbox() {
        val c = NavigationModeController()
        ok(c.requestGoogleHandoff())
        assertEquals(listOf(SessionAction.START_MAPBOX_TRIP_SESSION), ok(c.returnToRotaLivre(monitorAlreadyStopped = true)))
    }

    @Test
    fun mapboxNavigationWorksNormallyAfterReturn() {
        val c = NavigationModeController()
        ok(c.requestGoogleHandoff())
        ok(c.returnToRotaLivre())
        assertEquals(emptyList<SessionAction>(), ok(c.startRotaLivreNavigation()))
        assertEquals(NavMode.ROTA_LIVRE_NAVIGATING, c.mode)
        ok(c.stopRotaLivreNavigation())
        assertEquals(NavMode.ROTA_LIVRE_IDLE, c.mode)
        c.neverBoth()
    }

    @Test
    fun returnWithoutHandoffIsRefusedAndChangesNothing() {
        val c = NavigationModeController()
        assertTrue(c.returnToRotaLivre() is ModeResult.Refused)
        assertEquals(NavMode.ROTA_LIVRE_IDLE, c.mode)
        assertTrue(c.mapboxSessionActive)
    }

    @Test
    fun restoredHandoffStateAfterProcessRestart() {
        // App recriado com o monitor ainda ativo (estado salvo): começa em GOOGLE_HANDOFF, sem Mapbox.
        val c = NavigationModeController(NavMode.GOOGLE_HANDOFF)
        assertFalse(c.mapboxSessionActive)
        assertTrue(c.monitorActive)
        assertEquals(listOf(SessionAction.STOP_FAIR_MONITOR, SessionAction.START_MAPBOX_TRIP_SESSION), ok(c.returnToRotaLivre()))
    }

    @Test
    fun repeatedCyclesNeverOverlap() {
        val c = NavigationModeController()
        repeat(5) {
            ok(c.requestGoogleHandoff()); c.neverBoth()
            ok(c.returnToRotaLivre()); c.neverBoth()
            ok(c.startRotaLivreNavigation()); c.neverBoth()
            ok(c.stopRotaLivreNavigation()); c.neverBoth()
        }
    }

    @Test
    fun googleLinksCarryOnlyTheDestinationWithDecimalPoint() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("pt-BR"))
            val dest = LatLng(-23.529037, -46.43468)
            assertEquals("google.navigation:q=-23.529037,-46.434680&mode=d", GoogleMapsLink.navigationUri(dest))
            val web = GoogleMapsLink.webUri(dest)
            assertTrue(web.startsWith("https://www.google.com/maps/dir/?api=1&destination=-23.529037%2C-46.434680"))
            assertFalse(web.contains("waypoints"))
        } finally {
            Locale.setDefault(previous)
        }
    }
}
