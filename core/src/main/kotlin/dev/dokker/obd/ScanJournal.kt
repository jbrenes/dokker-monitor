package dev.dokker.obd

import java.io.File
import java.io.FileOutputStream

enum class ScanKind(val letter: Char, val label: String) {
    FOUND('F', "Found"),
    LOCKED('L', "Locked"),
    /** "Conditions not right". Worth another try later. */
    LATER('C', "Try again later"),
    REFUSED('R', "Refused"),
    UNCLEAR('U', "Reply not understood"),
    /** Only kept if an earlier reply said something else. */
    MISSING('M', "Not available"),
}

/** One identifier that is worth keeping. [data] is what followed the identifier. */
data class ScanResult(val ecu: EcuAddress, val id: Int, val kind: ScanKind, val data: List<Int> = emptyList(), val code: Int? = null) {
    val idText: String get() = "%04X".format(id)
    val raw: String get() = data.joinToString(" ") { "%02X".format(it) }
    val known: RenaultValue? get() = RenaultValues.find(idText, ecu.request)
    val value: String? get() = known?.takeIf { kind == ScanKind.FOUND }?.text(data.toIntArray())
}

/** How far a full scan got. Everything before [next] has been tested. */
data class ScanProgress(val first: Int, val last: Int, val next: Int, val finished: Boolean = false) {
    val total: Int get() = last - first + 1
    val tested: Int get() = next - first
    val percent: Double get() = 100.0 * tested / total
}

/**
 * The saved scan of one ECU in one car. It only ever grows, so a crash or an empty battery can at most
 * cut off the last line, and a cut line is ignored. Results are written before the progress that
 * covers them, so nothing counts as tested without its result.
 */
class ScanJournal(private val ecu: EcuAddress, private val file: File?) {
    var progress: ScanProgress? = null
        private set
    private val found = LinkedHashMap<Int, ScanResult>()
    val results: Collection<ScanResult> get() = found.values

    init {
        if (file?.exists() == true) load(file)
    }

    private fun load(file: File) {
        val text = file.readText()
        val complete = text.substringBeforeLast('\n', "")
        complete.split('\n').forEach { runCatching { read(it) } }
        // Without this, the next line would be glued to the cut one.
        if (text.isNotEmpty() && !text.endsWith("\n")) file.writeText(if (complete.isEmpty()) "" else complete + "\n")
    }

    private fun read(line: String) {
        val parts = line.split(' ')
        fun hex(i: Int) = parts[i].toInt(16)
        when (parts[0]) {
            "RANGE" -> {
                found.clear()
                progress = ScanProgress(hex(1), hex(2), hex(1))
            }
            "NEXT" -> progress = progress?.copy(next = hex(1))
            "END" -> progress = progress?.copy(finished = true)
            else -> {
                val kind = ScanKind.entries.first { it.letter.toString() == parts[0] }
                keep(ScanResult(ecu, hex(1), kind, parts[3].chunked(2).filter { it.isNotEmpty() }.map { it.toInt(16) }, parts[2].takeIf { it != "-" }?.toInt(16)))
            }
        }
    }

    private fun keep(result: ScanResult) {
        if (result.kind == ScanKind.MISSING) found.remove(result.id) else found[result.id] = result
    }

    fun start(first: Int, last: Int) {
        found.clear()
        progress = ScanProgress(first, last, first)
        write("RANGE %04X %04X\n".format(first, last), append = false)
    }

    fun add(results: List<ScanResult>, next: Int, finished: Boolean = false) {
        results.forEach(::keep)
        progress = progress?.copy(next = next, finished = finished)
        val lines = results.map { r ->
            "${r.kind.letter} ${r.idText} ${r.code?.let { "%02X".format(it) } ?: "-"} ${r.data.joinToString("") { "%02X".format(it) }}\n"
        }
        write(lines.joinToString("") + "NEXT %04X\n".format(next) + if (finished) "END\n" else "", append = true)
    }

    private fun write(text: String, append: Boolean) {
        if (file == null) return
        file.parentFile?.mkdirs()
        FileOutputStream(file, append).use {
            it.write(text.toByteArray())
            it.fd.sync() // Must survive a phone that switches off.
        }
    }
}

object ScanCsv {
    const val HEADER = "ecu,reply_address,identifier,result,raw,name,value,confirmed_on_car"

    fun text(results: List<ScanResult>, confirmed: Set<String>): String = buildString {
        append(HEADER).append("\r\n")
        for (r in results) {
            val known = r.known
            val kind = r.kind.label + (r.code?.let { " (code %02X)".format(it) } ?: "")
            val status = if (known == null) "" else if (known.key in confirmed) "yes" else "no"
            append(listOf(r.ecu.request, r.ecu.reply, r.idText, kind, r.raw, known?.name.orEmpty(), r.value.orEmpty(), status).joinToString(",", transform = ::cell)).append("\r\n")
        }
    }

    private fun cell(text: String) = if (text.any { it in ",\"\r\n" }) "\"" + text.replace("\"", "\"\"") + "\"" else text
}
