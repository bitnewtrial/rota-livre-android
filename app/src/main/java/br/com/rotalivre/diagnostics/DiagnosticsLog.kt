package br.com.rotalivre.diagnostics

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Telemetria local (regra 16 das instruções do projeto).
 * Um arquivo JSON Lines por sessão em `files/diagnostics/`. Cada linha:
 * {"t": epochMs, "type": "...", ...campos}. Nada é enviado para fora do aparelho;
 * o motorista compartilha o arquivo pelo botão "Diagnóstico".
 */
class DiagnosticsLog(private val context: Context) {
    private val executor = Executors.newSingleThreadExecutor()
    private val dir = File(context.filesDir, "diagnostics").apply { mkdirs() }
    private var writer: BufferedWriter? = null
    var currentFile: File? = null
        private set

    fun startSession(label: String) {
        executor.execute {
            writer?.close()
            pruneOldFiles()
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = File(dir, "rotalivre-$stamp-$label.jsonl")
            currentFile = file
            writer = file.bufferedWriter()
        }
    }

    fun event(type: String, fields: Map<String, Any?> = emptyMap()) {
        val now = System.currentTimeMillis()
        executor.execute {
            val w = writer ?: return@execute
            val json = JSONObject()
            json.put("t", now)
            json.put("type", type)
            fields.forEach { (k, v) -> json.put(k, v ?: JSONObject.NULL) }
            w.write(json.toString())
            w.newLine()
            // Flush frequente: se o app morrer, o registro até ali está salvo.
            w.flush()
        }
    }

    fun close() {
        executor.execute {
            writer?.close()
            writer = null
        }
    }

    /** Intent de compartilhamento do arquivo mais recente (ou nulo se não houver). */
    fun shareLatestIntent(): Intent? {
        val latest = dir.listFiles()?.filter { it.length() > 0 }?.maxByOrNull { it.lastModified() } ?: return null
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", latest)
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Rota Livre: diagnóstico ${latest.name}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun pruneOldFiles(keep: Int = 30) {
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(keep)?.forEach { it.delete() }
    }
}
