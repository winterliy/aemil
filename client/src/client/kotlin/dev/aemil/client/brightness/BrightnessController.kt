package dev.aemil.client.brightness

import net.fabricmc.loader.api.FabricLoader
import java.nio.file.Files
import java.util.Properties

object BrightnessController {
    private const val DEFAULT = 0.0
    private const val MAXIMUM = 1.0
    private val path = FabricLoader.getInstance().configDir.resolve("aemil.properties")
    private var value = DEFAULT

    fun load() {
        if (Files.exists(path)) {
            val props = Properties()
            Files.newBufferedReader(path).use { props.load(it) }
            value = (props.getProperty("brightness")?.toDoubleOrNull() ?: DEFAULT).coerceIn(0.0, MAXIMUM)
        }
    }

    fun value(): Double = value
    fun maximum(): Double = MAXIMUM

    fun set(next: Double) {
        value = next.coerceIn(0.0, MAXIMUM)
        Files.createDirectories(path.parent)
        val props = Properties()
        if (Files.exists(path)) Files.newBufferedReader(path).use(props::load)
        props.setProperty("brightness", value.toString())
        Files.newBufferedWriter(path).use { writer -> props.store(writer, "Aemil brightness") }
    }

    fun apply(base: Float): Float = (base + value.toFloat()).coerceAtMost(1.0f)
}
