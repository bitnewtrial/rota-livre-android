package br.com.rotalivre.monitor

import android.content.Context
import br.com.rotalivre.engine.LatLng
import java.util.Locale

/**
 * Estado da viagem entregue ao Google Maps, salvo fora da Activity: sobrevive à troca de app,
 * à tela bloqueada e à recriação da Activity. Só dados próprios (destino escolhido no Rota Livre,
 * rota provável da Mapbox e opções de teste). Nada do Google é salvo.
 */
class HandoffStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("google_handoff", Context.MODE_PRIVATE)

    data class Handoff(
        val destination: LatLng,
        val label: String,
        val startedAtMillis: Long,
        /** Rota mais rápida da Mapbox sem restrições, só para estimar o caminho provável. Pode ser vazia. */
        val probableRoute: List<LatLng>,
        /** Modo teste (só build DEV): considerar ativas todas as feiras da base. */
        val allFairsTest: Boolean,
    )

    fun save(handoff: Handoff) {
        prefs.edit()
            .putBoolean(KEY_ACTIVE, true)
            .putString(KEY_DEST, encode(listOf(handoff.destination)))
            .putString(KEY_LABEL, handoff.label)
            .putLong(KEY_STARTED, handoff.startedAtMillis)
            .putString(KEY_ROUTE, encode(handoff.probableRoute))
            .putBoolean(KEY_ALL_FAIRS, handoff.allFairsTest)
            .commit() // síncrono: o serviço lê logo em seguida
    }

    fun load(): Handoff? {
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return null
        val dest = decode(prefs.getString(KEY_DEST, null)).firstOrNull() ?: return null
        return Handoff(
            destination = dest,
            label = prefs.getString(KEY_LABEL, "") ?: "",
            startedAtMillis = prefs.getLong(KEY_STARTED, 0L),
            probableRoute = decode(prefs.getString(KEY_ROUTE, null)),
            allFairsTest = prefs.getBoolean(KEY_ALL_FAIRS, false),
        )
    }

    fun isActive(): Boolean = prefs.getBoolean(KEY_ACTIVE, false)

    fun clear() {
        prefs.edit().clear().commit()
    }

    private companion object {
        const val KEY_ACTIVE = "active"
        const val KEY_DEST = "dest"
        const val KEY_LABEL = "label"
        const val KEY_STARTED = "started"
        const val KEY_ROUTE = "route"
        const val KEY_ALL_FAIRS = "all_fairs_test"

        fun encode(points: List<LatLng>): String =
            points.joinToString(";") { String.format(Locale.US, "%.6f,%.6f", it.lat, it.lng) }

        fun decode(text: String?): List<LatLng> {
            if (text.isNullOrBlank()) return emptyList()
            return text.split(';').mapNotNull { pair ->
                val parts = pair.split(',')
                val lat = parts.getOrNull(0)?.toDoubleOrNull()
                val lng = parts.getOrNull(1)?.toDoubleOrNull()
                if (lat != null && lng != null) LatLng(lat, lng) else null
            }
        }
    }
}
