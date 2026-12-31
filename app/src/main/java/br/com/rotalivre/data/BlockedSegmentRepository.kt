package br.com.rotalivre.data

import android.content.Context
import br.com.rotalivre.engine.LatLng
import br.com.rotalivre.engine.SegmentGeometryStatus
import br.com.rotalivre.engine.SegmentRecord
import org.json.JSONObject

/**
 * Lê `assets/trechos.json` (interdição por trecho, modo observacional).
 * Arquivo separado de `feiras.json`, que não muda. Sem arquivo ou com erro de leitura, devolve
 * lista vazia e o motivo: o app segue exatamente como antes.
 */
object BlockedSegmentRepository {

    data class LoadResult(val records: List<SegmentRecord>, val error: String?)

    fun load(context: Context): LoadResult = try {
        val text = context.assets.open(FILE).bufferedReader(Charsets.UTF_8).use { it.readText() }
        LoadResult(parse(text), null)
    } catch (e: Exception) {
        LoadResult(emptyList(), e.message ?: e.javaClass.simpleName)
    }

    private fun parse(text: String): List<SegmentRecord> {
        val array = JSONObject(text).optJSONArray("trechos") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val code = o.optString("codigo_oficial").trim()
            val base = o.optJSONObject("base") ?: return@mapNotNull null
            val address = base.optString("endereco").trim()
            val day = base.optInt("dia", -1)
            if (code.isEmpty() || address.isEmpty() || day !in 0..6) return@mapNotNull null
            val status = if (o.optString("geometria_status").trim().lowercase() == "validada") {
                SegmentGeometryStatus.VALIDATED
            } else {
                SegmentGeometryStatus.PENDING
            }
            val points = o.optJSONArray("geometria")
            val geometry = if (points == null) emptyList() else (0 until points.length()).mapNotNull { k ->
                val pair = points.optJSONArray(k) ?: return@mapNotNull null
                val lng = pair.optDouble(0, Double.NaN)
                val lat = pair.optDouble(1, Double.NaN)
                if (lat.isNaN() || lng.isNaN()) null else LatLng(lat, lng)
            }
            val closed = if (!o.has("cruzamentos_fechados") || o.isNull("cruzamentos_fechados")) null
            else o.optBoolean("cruzamentos_fechados")
            val source = if (o.isNull("fonte_geometria")) null else o.optString("fonte_geometria").ifBlank { null }
            SegmentRecord(code, address, day, status, geometry, closed, source)
        }
    }

    const val FILE = "trechos.json"
}
