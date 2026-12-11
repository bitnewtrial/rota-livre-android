package br.com.rotalivre.monitor

import br.com.rotalivre.engine.Fair
import br.com.rotalivre.engine.Geo
import br.com.rotalivre.engine.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Cenário de referência: Rua Ibiajara (feira-974) com a coordenada REAL da base.
 * As ruas são SINTÉTICAS (retas, eixo leste-oeste passando pelo ponto da feira) e as feiras
 * são tratadas como ativas por construção: nenhum teste depende de dia/hora nem de ir até a feira.
 * Os testes provam o comportamento do monitor nessas geometrias, não o comportamento em campo.
 */
class FairProximityMonitorTest {
    private val fair = Fair("feira-974", "Xv de Novembro", "Rua Ibiajara,478", 6, LatLng(-23.529037, -46.43468))
    private val fairs = listOf(fair)
    private val center = fair.location!!

    /** Ponto a [x] metros a leste (negativo = oeste) e [y] metros ao norte do ponto da feira. */
    private fun p(x: Double, y: Double = 0.0): LatLng {
        val ew = Geo.offsetPoint(center, abs(x), if (x < 0) 270.0 else 90.0)
        return Geo.offsetPoint(ew, abs(y), if (y < 0) 180.0 else 0.0)
    }

    /** Simula leituras de GPS a cada [stepMs] percorrendo [path] a [speed] m/s. */
    private fun drive(
        path: List<LatLng>,
        speed: Double = 10.0,
        stepMs: Long = 1000,
        accuracy: Double? = 8.0,
        startMs: Long = 0,
        withBearing: Boolean = true,
        withSpeed: Boolean = true,
    ): List<GpsFix> {
        val out = ArrayList<GpsFix>()
        var t = startMs
        val step = speed * stepMs / 1000.0
        for (i in 0 until path.size - 1) {
            val a = path[i]
            val b = path[i + 1]
            val length = Geo.haversineMeters(a, b)
            val bearing = Geo.bearingDegrees(a, b)
            var d = 0.0
            while (d < length) {
                out += GpsFix(
                    Geo.offsetPoint(a, d, bearing), t, accuracy,
                    if (withSpeed) speed else null, if (withBearing) bearing else null,
                )
                t += stepMs
                d += step
            }
        }
        return out
    }

    private fun run(monitor: FairProximityMonitor, fixes: List<GpsFix>, active: List<Fair> = fairs): List<Pair<GpsFix, FairAlert>> {
        val out = ArrayList<Pair<GpsFix, FairAlert>>()
        for (fix in fixes) monitor.update(fix, active).alerts.forEach { out += fix to it }
        return out
    }

    /** Rota provável que atravessa a feira pela própria rua (rota mais rápida, sem restrições). */
    private val probableThroughFair = listOf(p(-1500.0), p(1500.0))

    // ---------- aproximação frontal ----------

    @Test
    fun frontalApproachWithoutProbableRouteGivesSingleWarning() {
        val alerts = run(FairProximityMonitor(), drive(listOf(p(-900.0), p(-125.0))))
        assertEquals(1, alerts.size)
        val (fix, alert) = alerts.single()
        assertEquals(AlertLevel.WARNING, alert.level)
        assertFalse("sem rota provável, nunca afirmar que está na rota", alert.onProbableRoute)
        // Aviso entre ~20 s e 150 m da borda da área (120 m): ponto entre 270 m e 330 m da feira.
        val dist = Geo.haversineMeters(fix.location, center)
        assertTrue("aviso a $dist m", dist in 260.0..340.0)
    }

    @Test
    fun frontalApproachOnProbableRouteGivesPreWarningThenWarning() {
        val monitor = FairProximityMonitor(probableRoute = probableThroughFair)
        val alerts = run(monitor, drive(listOf(p(-1000.0), p(-125.0))))
        assertEquals(listOf(AlertLevel.PRE_WARNING, AlertLevel.WARNING), alerts.map { it.second.level })
        assertTrue(alerts.all { it.second.onProbableRoute })
        val preDist = Geo.haversineMeters(alerts[0].first.location, center)
        assertTrue("pré-aviso a $preDist m", preDist in 500.0..600.0)
    }

    @Test
    fun frontalApproachFromEastAlsoWarns() {
        val alerts = run(FairProximityMonitor(), drive(listOf(p(900.0), p(125.0))))
        assertEquals(listOf(AlertLevel.WARNING), alerts.map { it.second.level })
    }

    @Test
    fun headingFromDisplacementWhenGpsHasNoBearing() {
        val alerts = run(FairProximityMonitor(), drive(listOf(p(-900.0), p(-125.0)), withBearing = false, withSpeed = false))
        assertEquals(listOf(AlertLevel.WARNING), alerts.map { it.second.level })
    }

    // ---------- rua paralela (prioridade: sem falso alerta) ----------

    @Test
    fun parallelStreet90mNorthNeverAlerts() {
        val path = listOf(p(-900.0, 90.0), p(900.0, 90.0))
        assertTrue(run(FairProximityMonitor(), drive(path)).isEmpty())
    }

    @Test
    fun parallelStreet90mWithModerateGpsErrorNeverAlerts() {
        val path = listOf(p(-900.0, 90.0), p(900.0, 90.0))
        assertTrue(run(FairProximityMonitor(), drive(path, accuracy = 30.0)).isEmpty())
        assertTrue(run(FairProximityMonitor(), drive(path, accuracy = 45.0)).isEmpty())
    }

    @Test
    fun parallelStreetNeverAlertsEvenWithProbableRouteOnFairStreet() {
        val monitor = FairProximityMonitor(probableRoute = probableThroughFair)
        val path = listOf(p(-900.0, 90.0), p(900.0, 90.0))
        assertTrue(run(monitor, drive(path, accuracy = 20.0)).isEmpty())
    }

    @Test
    fun parallelStreet90mSouthNeverAlerts() {
        val path = listOf(p(900.0, -90.0), p(-900.0, -90.0))
        assertTrue(run(FairProximityMonitor(), drive(path)).isEmpty())
    }

    // ---------- cruzamento perpendicular ----------

    @Test
    fun perpendicularStreet200mAwayDoesNotAlert() {
        val path = listOf(p(200.0, -900.0), p(200.0, 900.0))
        assertTrue(run(FairProximityMonitor(), drive(path)).isEmpty())
    }

    @Test
    fun perpendicularStreetThroughFairAlerts() {
        val path = listOf(p(0.0, -900.0), p(0.0, -125.0))
        assertEquals(listOf(AlertLevel.WARNING), run(FairProximityMonitor(), drive(path)).map { it.second.level })
    }

    // ---------- conversão antes da feira ----------

    @Test
    fun turningAwayBeforeWarningCancelsApproach() {
        val monitor = FairProximityMonitor(probableRoute = probableThroughFair)
        // Pela rua da feira até 380 m antes dela, depois vira para o norte e segue.
        val path = listOf(p(-1000.0), p(-380.0), p(-380.0, 900.0))
        val alerts = run(monitor, drive(path))
        assertEquals(listOf(AlertLevel.PRE_WARNING), alerts.map { it.second.level })
    }

    @Test
    fun turningAwayWithoutProbableRouteGivesNoAlert() {
        val path = listOf(p(-1000.0), p(-380.0), p(-380.0, 900.0))
        assertTrue(run(FairProximityMonitor(), drive(path)).isEmpty())
    }

    // ---------- veículo parado ----------

    @Test
    fun stoppedVehicleFacingFairDoesNotAlert() {
        val monitor = FairProximityMonitor()
        val here = p(-250.0)
        val fixes = (0 until 120).map { GpsFix(here, it * 1000L, 8.0, 0.0, 90.0) }
        val updates = fixes.map { monitor.update(it, fairs) }
        assertTrue(updates.all { it.alerts.isEmpty() })
        assertEquals(GpsQuality.STATIONARY, updates.last().quality)
    }

    @Test
    fun crawlingInTrafficDoesNotAlertUntilMovingAgain() {
        val monitor = FairProximityMonitor()
        // 1 m/s (trânsito parado) de -400 a -300: nenhum alerta.
        val slow = drive(listOf(p(-400.0), p(-300.0)), speed = 1.0)
        assertTrue(run(monitor, slow).isEmpty())
        // Volta a andar a 8 m/s: alerta depois de confirmar.
        val moving = drive(listOf(p(-300.0), p(-125.0)), speed = 8.0, startMs = slow.last().timeMillis + 1000)
        assertEquals(listOf(AlertLevel.WARNING), run(monitor, moving).map { it.second.level })
    }

    // ---------- GPS impreciso ----------

    @Test
    fun impreciseGpsNeverAlerts() {
        val monitor = FairProximityMonitor()
        val fixes = drive(listOf(p(-900.0), p(-125.0)), accuracy = 80.0)
        val updates = fixes.map { monitor.update(it, fairs) }
        assertTrue(updates.all { it.alerts.isEmpty() })
        assertTrue(updates.all { it.quality == GpsQuality.IMPRECISE })
    }

    @Test
    fun noHeadingNoAlert() {
        val monitor = FairProximityMonitor()
        // Velocidade informada, mas sem rumo e com leituras quase no mesmo ponto (GPS "pulando").
        val fixes = (0 until 30).map { GpsFix(p(-300.0 + (it % 2) * 3.0), it * 1000L, 8.0, 2.5, null) }
        assertTrue(fixes.all { monitor.update(it, fairs).alerts.isEmpty() })
    }

    // ---------- supressão ----------

    @Test
    fun noAlertInsideZoneAndNoRepeatAfterPassing() {
        val alerts = run(FairProximityMonitor(), drive(listOf(p(-900.0), p(900.0))))
        assertEquals(1, alerts.size)
    }

    @Test
    fun cooldownBlocksRepeatWithinFiveMinutesThenAllowsIt() {
        val monitor = FairProximityMonitor()
        val first = drive(listOf(p(-900.0), p(-200.0), p(-200.0, 600.0)))
        assertEquals(1, run(monitor, first).size)
        // Volta e se aproxima de novo 1 minuto depois: suprimido.
        val t1 = first.last().timeMillis + 60_000
        val second = drive(listOf(p(-900.0), p(-200.0), p(-200.0, 600.0)), startMs = t1)
        assertTrue(run(monitor, second).isEmpty())
        // Depois de 5 minutos: avisa de novo.
        val t2 = second.last().timeMillis + 6 * 60_000
        assertEquals(1, run(monitor, drive(listOf(p(-900.0), p(-200.0)), startMs = t2)).size)
    }

    @Test
    fun ignoredFairNeverAlerts() {
        val monitor = FairProximityMonitor()
        monitor.ignoreFair("feira-974")
        assertTrue(run(monitor, drive(listOf(p(-900.0), p(-125.0)))).isEmpty())
    }

    @Test
    fun inactiveFairIsNotConsidered() {
        assertTrue(run(FairProximityMonitor(), drive(listOf(p(-900.0), p(-125.0))), active = emptyList()).isEmpty())
    }

    // ---------- chegada e textos ----------

    @Test
    fun arrivalDetection() {
        val dest = p(500.0, 300.0)
        assertTrue(FairProximityMonitor.isArrived(GpsFix(p(480.0, 300.0), 0), dest))
        assertFalse(FairProximityMonitor.isArrived(GpsFix(p(400.0, 300.0), 0), dest))
    }

    @Test
    fun alertTextUsesOnlyOwnDataAndNeverClaimsGoogleRoute() {
        val alert = FairAlert(fair, AlertLevel.WARNING, 180.0, 18.0, onProbableRoute = false)
        val texts = listOf(FairAlertText.speech(alert), FairAlertText.title(alert), FairAlertText.body(alert))
        assertTrue(FairAlertText.speech(alert).contains("Rua Ibiajara"))
        assertTrue(texts.none { it.contains("Google", ignoreCase = true) })
        assertTrue(texts.none { it.contains("sua rota", ignoreCase = true) })
        assertTrue(texts.none { it.contains("—") })
    }

    @Test
    fun angleDiffWrapsCorrectly() {
        assertEquals(20.0, FairProximityMonitor.angleDiff(350.0, 10.0), 1e-9)
        assertEquals(-20.0, FairProximityMonitor.angleDiff(10.0, 350.0), 1e-9)
        assertEquals(180.0, FairProximityMonitor.angleDiff(0.0, 180.0), 1e-9)
    }
}
