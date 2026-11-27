package dev.aemil.launcher

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.zip.ZipFile

internal data class UserMod(val path: Path, val enabled: Boolean) {
    val displayName: String
        get() = path.fileName.toString().removeSuffix(".disabled").removeSuffix(".jar")
}

internal object UserModsRepository {
    fun list(version: String? = null, gameDirectory: Path? = null): List<UserMod> {
        AemilPaths.ensureLayout()
        val directory = gameDirectory?.resolve("mods") ?: AemilPaths.userFacingDirectory("mods")
        Files.createDirectories(directory)
        return Files.list(directory).use { files ->
            files.filter { path ->
                val name = path.fileName.toString()
                Files.isRegularFile(path) && name !in setOf("aemil-profile.jar", "aemil-loader.jar", "aemil-client.jar", "aemil-phosphor-fabric-1.19.x.jar", "fabric-api.jar", "aemil-runtime-fabric-api.jar", "aemil-runtime-loader.jar", "aemil-runtime-phosphor.jar") &&
                    (name.endsWith(".jar") || name.endsWith(".jar.disabled"))
            }.map { path -> UserMod(path, path.fileName.toString().endsWith(".jar")) }
                .sorted(compareBy(String.CASE_INSENSITIVE_ORDER) { it.path.fileName.toString() })
                .toList()
        }
    }

    fun setEnabled(mod: UserMod, enabled: Boolean) {
        if (mod.enabled == enabled) return
        val source = mod.path
        val target = if (enabled) source.resolveSibling(source.fileName.toString().removeSuffix(".disabled"))
        else source.resolveSibling("${source.fileName}.disabled")
        if (Files.exists(target)) return
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(source, target)
        }
    }

    fun importFiles(version: String, sources: List<Path>, gameDirectory: Path? = null) {
        val directory = gameDirectory?.resolve("mods") ?: AemilPaths.userFacingDirectory("mods")
        Files.createDirectories(directory)
        val files = sources.distinct()
        require(files.map { it.fileName.toString().lowercase() }.distinct().size == files.size) {
            "Selected JARs contain duplicate filenames"
        }
        files.forEach { source ->
            val name = source.fileName.toString()
            require(Files.isRegularFile(source) && name.endsWith(".jar", ignoreCase = true)) { "Select Fabric mod JAR files" }
            require(Files.notExists(directory.resolve(name)) && Files.notExists(directory.resolve("$name.disabled"))) {
                "A mod named $name already exists in this profile"
            }
            ZipFile(source.toFile()).use { archive ->
                require(archive.getEntry("fabric.mod.json") != null) { "$name does not contain Fabric mod metadata" }
            }
        }
        files.forEach { source ->
            val temporary = Files.createTempFile(directory, ".aemil-import-", ".tmp")
            try {
                Files.copy(source, temporary, StandardCopyOption.REPLACE_EXISTING)
                Files.move(temporary, directory.resolve(source.fileName))
            } finally {
                Files.deleteIfExists(temporary)
            }
        }
    }
}
