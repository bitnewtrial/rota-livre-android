package br.com.rotalivre.engine

import java.util.Calendar
import java.util.Locale

/** Feira livre normalizada. Portada de `src/services/fairsSource.ts` e `src/lib/fairUtils.ts`. */
data class Fair(
    val id: String,
    val name: String,
    val address: String,
    /** 0 = domingo ... 6 = sábado (mesma convenção do JavaScript `Date.getDay()`). */
    val weekday: Int?,
    val location: LatLng?,
    /** Minutos desde 00:00. A base atual não tem horários; ficam nulos. */
    val startMinutes: Int? = null,
    val endMinutes: Int? = null,
)

enum class FairStatus { ACTIVE, TODAY_LATER, TODAY_ENDED, OTHER_DAY, UNKNOWN }

object FairCalendar {
    /** Folga antes e depois do horário oficial (montagem e desmontagem). */
    const val SETUP_MARGIN_MINUTES = 60

    private val WEEKDAYS = mapOf(
        "dom" to 0, "domingo" to 0,
        "seg" to 1, "segunda" to 1, "segunda-feira" to 1,
        "ter" to 2, "terca" to 2, "terca-feira" to 2,
        "qua" to 3, "quarta" to 3,
        "qui" to 4, "quinta" to 4,
        "sex" to 5, "sexta" to 5,
        "sab" to 6, "sabado" to 6,
    )

    fun parseWeekday(value: Any?): Int? {
        if (value is Number) {
            val n = value.toInt()
            return if (n in 0..6) n else null
        }
        if (value !is String) return null
        val clean = java.text.Normalizer.normalize(value.trim().lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
        if (Regex("^[0-6]$").matches(clean)) return clean.toInt()
        return WEEKDAYS[clean] ?: WEEKDAYS[clean.take(3)]
    }

    /** Dia da semana no padrão 0 = domingo, a partir de um [Calendar]. */
    fun weekdayOf(calendar: Calendar): Int = calendar.get(Calendar.DAY_OF_WEEK) - 1

    fun minutesOf(calendar: Calendar): Int =
        calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)

    /**
     * Mesma regra da versão web: sem horário cadastrado, a feira bloqueia o dia inteiro.
     * É a escolha conservadora (nunca subestima o bloqueio). Ver achado D2 da auditoria.
     */
    fun status(fair: Fair, weekday: Int, minutes: Int): FairStatus {
        val day = fair.weekday ?: return FairStatus.UNKNOWN
        if (day != weekday) return FairStatus.OTHER_DAY
        val start = fair.startMinutes
        val end = fair.endMinutes
        if (start == null && end == null) return FairStatus.ACTIVE
        if (start == null || end == null) return FairStatus.UNKNOWN
        if (minutes < start - SETUP_MARGIN_MINUTES) return FairStatus.TODAY_LATER
        if (minutes > end + SETUP_MARGIN_MINUTES) return FairStatus.TODAY_ENDED
        return FairStatus.ACTIVE
    }

    fun activeFairs(fairs: List<Fair>, weekday: Int, minutes: Int): List<Fair> =
        fairs.filter { it.location != null && status(it, weekday, minutes) == FairStatus.ACTIVE }
}
