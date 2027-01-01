package br.com.rotalivre.engine

/**
 * Leitor JSON mínimo, em Kotlin puro, para os arquivos da camada de inteligência geográfica.
 * Existe para que o arquivo real do app possa ser lido e validado nos testes JVM (o `org.json`
 * do Android não funciona fora do aparelho). Aceita JSON padrão (RFC 8259).
 *
 * Resultado: Map<String, Any?>, List<Any?>, String, Double, Boolean ou null.
 * Entrada inválida lança [MiniJson.ParseException].
 */
object MiniJson {
    class ParseException(message: String) : Exception(message)

    fun parse(text: String): Any? {
        val p = Parser(text)
        p.skipSpace()
        val value = p.value()
        p.skipSpace()
        if (!p.atEnd()) throw ParseException("conteúdo extra na posição ${p.pos}")
        return value
    }

    private class Parser(private val s: String) {
        var pos = 0

        fun atEnd() = pos >= s.length

        fun skipSpace() {
            while (pos < s.length && s[pos].let { it == ' ' || it == '\n' || it == '\r' || it == '\t' }) pos++
        }

        fun value(): Any? {
            if (atEnd()) throw ParseException("fim inesperado")
            return when (val c = s[pos]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) num() else throw ParseException("caractere inesperado '$c' na posição $pos")
            }
        }

        private fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, pos)) throw ParseException("valor inválido na posição $pos")
            pos += word.length
            return v
        }

        private fun obj(): Map<String, Any?> {
            pos++ // {
            val out = LinkedHashMap<String, Any?>()
            skipSpace()
            if (!atEnd() && s[pos] == '}') { pos++; return out }
            while (true) {
                skipSpace()
                if (atEnd() || s[pos] != '"') throw ParseException("chave esperada na posição $pos")
                val key = str()
                skipSpace()
                expect(':')
                skipSpace()
                out[key] = value()
                skipSpace()
                if (atEnd()) throw ParseException("objeto não fechado")
                when (s[pos]) {
                    ',' -> pos++
                    '}' -> { pos++; return out }
                    else -> throw ParseException("',' ou '}' esperado na posição $pos")
                }
            }
        }

        private fun arr(): List<Any?> {
            pos++ // [
            val out = ArrayList<Any?>()
            skipSpace()
            if (!atEnd() && s[pos] == ']') { pos++; return out }
            while (true) {
                skipSpace()
                out += value()
                skipSpace()
                if (atEnd()) throw ParseException("lista não fechada")
                when (s[pos]) {
                    ',' -> pos++
                    ']' -> { pos++; return out }
                    else -> throw ParseException("',' ou ']' esperado na posição $pos")
                }
            }
        }

        private fun str(): String {
            pos++ // "
            val sb = StringBuilder()
            while (true) {
                if (atEnd()) throw ParseException("texto não fechado")
                val c = s[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c == '\\' -> {
                        if (atEnd()) throw ParseException("escape incompleto")
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"'); '\\' -> sb.append('\\'); '/' -> sb.append('/')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000C'); 'n' -> sb.append('\n')
                            'r' -> sb.append('\r'); 't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw ParseException("escape unicode incompleto")
                                val hex = s.substring(pos, pos + 4)
                                sb.append(hex.toIntOrNull(16)?.toChar() ?: throw ParseException("escape unicode inválido"))
                                pos += 4
                            }
                            else -> throw ParseException("escape inválido '\\$e'")
                        }
                    }
                    c < ' ' -> throw ParseException("caractere de controle dentro de texto")
                    else -> sb.append(c)
                }
            }
        }

        private fun num(): Double {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && (s[pos].isDigit() || s[pos] in ".eE+-")) pos++
            return s.substring(start, pos).toDoubleOrNull() ?: throw ParseException("número inválido na posição $start")
        }

        private fun expect(c: Char) {
            if (atEnd() || s[pos] != c) throw ParseException("'$c' esperado na posição $pos")
            pos++
        }
    }
}
