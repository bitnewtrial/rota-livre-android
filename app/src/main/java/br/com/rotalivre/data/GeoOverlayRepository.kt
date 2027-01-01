package br.com.rotalivre.data

import android.content.Context
import br.com.rotalivre.engine.GeoOverlay

/**
 * Lê `assets/geo_inteligencia.json` (camada de inteligência geográfica).
 * A interpretação é feita por [GeoOverlay.parse], em Kotlin puro e testada na JVM.
 * Sem arquivo ou com erro de leitura, devolve nenhum registro e o motivo: o app segue com as
 * coordenadas oficiais, como antes.
 */
object GeoOverlayRepository {

    fun load(context: Context): GeoOverlay.Parsed = try {
        val text = context.assets.open(FILE).bufferedReader(Charsets.UTF_8).use { it.readText() }
        GeoOverlay.parse(text)
    } catch (e: Exception) {
        GeoOverlay.Parsed(emptyList(), listOf("arquivo_indisponivel: ${e.message ?: e.javaClass.simpleName}"))
    }

    const val FILE = "geo_inteligencia.json"
}
