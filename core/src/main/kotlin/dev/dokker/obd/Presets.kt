package dev.dokker.obd

/** A fixed request on the debug screen. */
data class Preset(val request: String, val label: String)

object Presets {
    val all: List<Preset> by lazy { resourceRows("/presets.csv", 2).map { Preset(it[0], it[1]) } }
}
