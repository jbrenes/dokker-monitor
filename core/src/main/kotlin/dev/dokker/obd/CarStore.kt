package dev.dokker.obd

import java.io.File
import java.util.Properties

/**
 * Small facts that belong to one car, kept between connections: one file per VIN. Without a
 * folder (in tests), they last as long as this object.
 */
class CarStore(private val folder: File? = null) {
    private val open = mutableMapOf<String, CarFile>()
    private val journals = mutableMapOf<String, ScanJournal>()

    /** A car that does not report a VIN gets a file of its own, shared by all such cars. */
    @Synchronized
    fun car(vin: String?): CarFile {
        val name = fileName(vin)
        return open.getOrPut(name) { CarFile(folder?.let { File(it, "$name.properties") }) }
    }

    @Synchronized
    fun journal(vin: String?, ecu: EcuAddress): ScanJournal {
        val name = fileName(vin) + "-" + ecu.request
        return journals.getOrPut(name) { ScanJournal(ecu, folder?.let { File(it, "$name.scan") }) }
    }

    companion object {
        fun fileName(vin: String?) = vin?.filter { it.isLetterOrDigit() }?.takeIf { it.length >= 5 } ?: "unknown-car"
    }
}

class CarFile(private val file: File?) {
    private val values = Properties().apply {
        if (file?.exists() == true) runCatching { file.inputStream().use { load(it) } }
    }

    @Synchronized
    operator fun get(key: String): String? = values.getProperty(key)

    @Synchronized
    operator fun set(key: String, value: String?) = update(mapOf(key to value))

    /** Writes a new file and then swaps it in, so a crash cannot leave half a file. */
    @Synchronized
    fun update(changes: Map<String, String?>) {
        for ((key, value) in changes) if (value == null) values.remove(key) else values.setProperty(key, value)
        if (file == null) return
        file.parentFile?.mkdirs()
        val temporary = File(file.path + ".new")
        temporary.outputStream().use { values.store(it, null) }
        if (!temporary.renameTo(file)) {
            file.delete()
            temporary.renameTo(file)
        }
    }
}
