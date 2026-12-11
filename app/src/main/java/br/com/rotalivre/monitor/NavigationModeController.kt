package br.com.rotalivre.monitor

import br.com.rotalivre.engine.LatLng
import java.util.Locale

/**
 * Controla quem está acompanhando a viagem: a navegação Rota Livre (sessão Mapbox) ou o
 * monitor de feiras (enquanto o Google Maps navega). Kotlin puro, testável na JVM.
 *
 * Invariante: a sessão Mapbox e o monitor nunca ficam ativos ao mesmo tempo.
 * Não decide rotas nem recálculo: isso continua com a autoridade do Rota Livre.
 */
enum class NavMode {
    /** Rota Livre na tela, sem navegação ativa (busca, prévia). Sessão Mapbox em modo livre. */
    ROTA_LIVRE_IDLE,

    /** Navegação Rota Livre em andamento (sessão Mapbox com rota ativa). */
    ROTA_LIVRE_NAVIGATING,

    /** Google Maps navegando; Rota Livre só monitora feiras com localização própria. */
    GOOGLE_HANDOFF,
}

enum class SessionAction {
    STOP_MAPBOX_TRIP_SESSION,
    START_MAPBOX_TRIP_SESSION,
    START_FAIR_MONITOR,
    STOP_FAIR_MONITOR,
    OPEN_GOOGLE_MAPS,
}

sealed class ModeResult {
    data class Ok(val actions: List<SessionAction>) : ModeResult()
    data class Refused(val reason: String) : ModeResult()
}

class NavigationModeController(initial: NavMode = NavMode.ROTA_LIVRE_IDLE) {
    var mode: NavMode = initial
        private set
    var mapboxSessionActive: Boolean = initial != NavMode.GOOGLE_HANDOFF
        private set
    var monitorActive: Boolean = initial == NavMode.GOOGLE_HANDOFF
        private set

    /** Abrir o Google Maps: só a partir do Rota Livre sem navegação ativa. */
    fun requestGoogleHandoff(): ModeResult = when (mode) {
        NavMode.ROTA_LIVRE_NAVIGATING -> ModeResult.Refused("Encerre a navegação Rota Livre antes de abrir o Google Maps.")
        NavMode.GOOGLE_HANDOFF -> ModeResult.Refused("O Google Maps já está em uso com o monitor de feiras.")
        NavMode.ROTA_LIVRE_IDLE -> {
            mode = NavMode.GOOGLE_HANDOFF
            val actions = buildList {
                if (mapboxSessionActive) add(SessionAction.STOP_MAPBOX_TRIP_SESSION)
                add(SessionAction.START_FAIR_MONITOR)
                add(SessionAction.OPEN_GOOGLE_MAPS)
            }
            mapboxSessionActive = false
            monitorActive = true
            ModeResult.Ok(actions)
        }
    }

    /**
     * Voltar ao Rota Livre (pela notificação, pelo aviso na tela ou porque o monitor terminou sozinho).
     * [monitorAlreadyStopped]: o serviço já encerrou (chegada, limite de tempo, "Encerrar").
     */
    fun returnToRotaLivre(monitorAlreadyStopped: Boolean = false): ModeResult {
        if (mode != NavMode.GOOGLE_HANDOFF) return ModeResult.Refused("Não há navegação pelo Google Maps em andamento.")
        mode = NavMode.ROTA_LIVRE_IDLE
        val actions = buildList {
            if (monitorActive && !monitorAlreadyStopped) add(SessionAction.STOP_FAIR_MONITOR)
            if (!mapboxSessionActive) add(SessionAction.START_MAPBOX_TRIP_SESSION)
        }
        monitorActive = false
        mapboxSessionActive = true
        return ModeResult.Ok(actions)
    }

    /** Iniciar a navegação Rota Livre: bloqueado enquanto o Google Maps estiver em uso. */
    fun startRotaLivreNavigation(): ModeResult = when (mode) {
        NavMode.GOOGLE_HANDOFF -> ModeResult.Refused("Volte ao Rota Livre e encerre a navegação no Google Maps antes de iniciar.")
        NavMode.ROTA_LIVRE_NAVIGATING -> ModeResult.Refused("A navegação Rota Livre já está ativa.")
        NavMode.ROTA_LIVRE_IDLE -> {
            mode = NavMode.ROTA_LIVRE_NAVIGATING
            ModeResult.Ok(emptyList())
        }
    }

    fun stopRotaLivreNavigation(): ModeResult {
        if (mode != NavMode.ROTA_LIVRE_NAVIGATING) return ModeResult.Refused("Nenhuma navegação Rota Livre ativa.")
        mode = NavMode.ROTA_LIVRE_IDLE
        return ModeResult.Ok(emptyList())
    }

    /** A sessão Mapbox só pode (re)começar fora do modo Google Maps. */
    fun mapboxSessionAllowed(): Boolean = mode != NavMode.GOOGLE_HANDOFF
}

/** Montagem dos links do Google Maps (só destino; nunca waypoints). Sem Android, testável na JVM. */
object GoogleMapsLink {
    const val PACKAGE = "com.google.android.apps.maps"

    /** Intent de navegação curva a curva do app Google Maps, a partir da posição atual. */
    fun navigationUri(destination: LatLng): String =
        "google.navigation:q=${coord(destination.lat)},${coord(destination.lng)}&mode=d"

    /** Link universal (abre o app ou o navegador). Usado só como alternativa. */
    fun webUri(destination: LatLng): String =
        "https://www.google.com/maps/dir/?api=1&destination=${coord(destination.lat)}%2C${coord(destination.lng)}&travelmode=driving"

    const val PLAY_STORE_URI = "market://details?id=$PACKAGE"

    /** Ponto decimal sempre (em pt-BR, String.format usaria vírgula e quebraria o link). */
    private fun coord(value: Double): String = String.format(Locale.US, "%.6f", value)
}
