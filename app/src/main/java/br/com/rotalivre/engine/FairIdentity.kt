package br.com.rotalivre.engine

import java.text.Normalizer
import java.util.Locale

/**
 * Identificação estável de uma feira, independente da posição na lista de `feiras.json`.
 *
 * O `Fair.id` ("feira-N") muda se a base for reordenada; por isso nada da camada de inteligência
 * geográfica o grava. A ligação com a base é feita por endereço normalizado + dia da semana, e
 * conferida por uma impressão da coordenada oficial ([fingerprint]).
 */
object FairIdentity {

    /** Minúsculas, sem acentos, só letras e dígitos. "Rua Ibiajara,478" -> "ruaibiajara478". */
    fun normalizeAddress(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9]"), "")

    /**
     * Chave de ligação com a base: endereço normalizado + dia (0 = domingo ... 6 = sábado).
     * Feira sem dia recebe "-" e nunca corresponde a um registro (que exige dia de 0 a 6).
     */
    fun baseKey(address: String, weekday: Int?): String = "${normalizeAddress(address)}|${weekday ?: "-"}"

    /** Impressão da coordenada, com 6 casas decimais (a precisão de `feiras.json`). */
    fun fingerprint(location: LatLng?): String? =
        location?.let { String.format(Locale.ROOT, "%.6f,%.6f", it.lat, it.lng) }

    sealed class Match {
        data class Found(val fair: Fair) : Match()
        object NotFound : Match()
        data class Ambiguous(val count: Int) : Match()
    }

    /** Índice da base pela chave estável. */
    fun index(fairs: List<Fair>): Map<String, List<Fair>> = fairs.groupBy { baseKey(it.address, it.weekday) }

    /** Procura a feira pela chave estável; exige correspondência única. */
    fun find(index: Map<String, List<Fair>>, address: String, weekday: Int): Match {
        val hits = index[baseKey(address, weekday)].orEmpty()
        return when (hits.size) {
            0 -> Match.NotFound
            1 -> Match.Found(hits.single())
            else -> Match.Ambiguous(hits.size)
        }
    }
}
