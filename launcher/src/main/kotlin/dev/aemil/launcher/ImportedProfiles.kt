package dev.aemil.launcher

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.UUID
import java.util.zip.ZipFile

internal data class ImportedProfile(val id: String, val name: String, val gameVersion: String, val gameDirectory: Path, val loaderVersion: String?)

/** Imports MultiMC/Prism instance data without modifying the original installation. */
internal object ImportedProfiles {
    private val directory get() = AemilPaths.root.resolve("imported-profiles")
    private const val MAX_BYTES = 4L * 1024 * 1024 * 1024
    private const val MAX_FILES = 100_000

    fun list(): List<ImportedProfile> {
        if (Files.notExists(directory)) return emptyList()
        return Files.list(directory).use { paths ->
            paths.filter { Files.isDirectory(it) && !Files.isSymbolicLink(it) && !it.fileName.toString().startsWith(".") }.map { path ->
                runCatching {
                    val data = Files.newBufferedReader(path.resolve("aemil-profile.json")).use { JsonParser.parseReader(it).asJsonObject }
                    ImportedProfile(path.fileName.toString(), data.get("name").asString, data.get("gameVersion").asString, path.resolve("game"), data.get("loaderVersion")?.takeUnless { it.isJsonNull }?.asString)
                }.getOrNull()
            }.filter { it != null }.map { it!! }.toList()
        }
    }

    fun import(source: Path): ImportedProfile {
        Files.createDirectories(directory)
        val id = UUID.randomUUID().toString()
        val staging = Files.createDirectory(directory.resolve(".$id.tmp"))
        try {
            if (Files.isDirectory(source)) copyFolder(source, staging) else copyZip(source, staging)
            val packPath = staging.resolve("mmc-pack.json")
            val pack = Files.newBufferedReader(packPath).use { JsonParser.parseReader(it).asJsonObject }
            val components = pack.getAsJsonArray("components") ?: error("Profile has no component list")
            val game = components.map { it.asJsonObject }.firstOrNull { it.get("uid")?.asString == "net.minecraft" }
                ?: error("Profile does not specify a Minecraft version")
            val gameVersion = game.get("version")?.asString ?: error("Profile does not specify a Minecraft version")
            require(gameVersion.matches(Regex("\\d+\\.\\d+(\\.\\d+)?"))) { "Only Minecraft release versions are supported" }
            val supported = setOf("net.minecraft", "net.fabricmc.fabric-loader", "net.fabricmc.intermediary", "net.legacyfabric.fabric-loader", "org.lwjgl", "org.lwjgl3")
            val unsupported = components.mapNotNull { it.asJsonObject.get("uid")?.asString }.filterNot { it in supported }
            require(unsupported.isEmpty()) { "This profile uses unsupported components: ${unsupported.joinToString()}" }
            val loader = components.map { it.asJsonObject }.firstOrNull {
                it.get("uid")?.asString in setOf("net.fabricmc.fabric-loader", "net.legacyfabric.fabric-loader")
            }
            val loaderVersion = loader?.get("version")?.asString
            require(loader == null || !loaderVersion.isNullOrBlank()) { "Fabric Loader version is missing from the imported profile" }
            require(loaderVersion == null || loaderVersion.matches(Regex("[A-Za-z0-9._+\\-]+"))) { "Invalid Fabric Loader version in imported profile" }
            val config = Properties()
            val configPath = staging.resolve("instance.cfg")
            if (Files.exists(configPath)) Files.newBufferedReader(configPath).use(config::load)
            if (config.getProperty("OverrideCommands")?.equals("true", true) == true) {
                val commands = listOf("PreLaunchCommand", "WrapperCommand", "PostExitCommand")
                require(commands.none { !config.getProperty(it).isNullOrBlank() }) {
                    "Profiles with custom launch commands are not supported yet"
                }
            }
            val displayName = config.getProperty("name")?.trim()?.takeIf { it.isNotEmpty() } ?: source.fileName.toString().removeSuffix(".zip")
            val record = JsonObject().apply {
                addProperty("name", displayName.filterNot(Char::isISOControl).take(120))
                addProperty("gameVersion", gameVersion)
                if (loaderVersion != null) addProperty("loaderVersion", loaderVersion)
            }
            Files.writeString(staging.resolve("aemil-profile.json"), GsonBuilder().setPrettyPrinting().create().toJson(record))
            val target = directory.resolve(id)
            Files.move(staging, target)
            return ImportedProfile(id, record.get("name").asString, gameVersion, target.resolve("game"), loaderVersion)
        } catch (failure: Exception) {
            Files.walk(staging).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists) }
            throw failure
        }
    }

    fun prepareRuntime(profile: ImportedProfile, installedLoaderVersion: String) {
        require(profile.loaderVersion == null || profile.loaderVersion == installedLoaderVersion) {
            "Imported profile requires Fabric Loader ${profile.loaderVersion}, but Aemil has $installedLoaderVersion for Minecraft ${profile.gameVersion}"
        }
        val defaultMods = AemilPaths.gameDirectory(profile.gameVersion).resolve("mods")
        val targetMods = profile.gameDirectory.resolve("mods")
        Files.createDirectories(targetMods)
        val legacy = profile.gameVersion.startsWith("1.") && (profile.gameVersion.split('.').getOrNull(1)?.toIntOrNull() ?: 99) < 14
        val required = mutableListOf(Triple(if (legacy) "legacy-fabric-api" else "fabric-api", "fabric-api.jar", "aemil-runtime-fabric-api.jar"))
        if (profile.gameVersion == "26.3") required.add(Triple("aemil-profile", "aemil-profile.jar", "aemil-runtime-profile.jar"))
        if (profile.gameVersion in setOf("1.19", "1.19.1", "1.19.2", "1.19.3", "1.19.4")) {
            required.add(Triple("phosphor", "aemil-phosphor-fabric-1.19.x.jar", "aemil-runtime-phosphor.jar"))
        }
        required.forEach { (id, sourceName, targetName) ->
            val present = Files.list(targetMods).use { paths -> paths.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar", true) }.anyMatch { modId(it) == id } }
            if (!present) {
                val source = defaultMods.resolve(sourceName)
                require(Files.isRegularFile(source) && modId(source) == id) { "Install the Aemil profile for Minecraft ${profile.gameVersion} first" }
                val target = targetMods.resolve(targetName)
                require(Files.notExists(target)) { "Cannot add required runtime: $target already exists" }
                Files.copy(source, target)
            }
        }
        val minor = profile.gameVersion.split('.').getOrNull(1)?.toIntOrNull()
        if (profile.gameVersion.startsWith("1.") && minor != null && minor < 6) {
            val sourceResources = AemilPaths.gameDirectory(profile.gameVersion).resolve("resources")
            if (Files.isDirectory(sourceResources)) Files.walk(sourceResources).use { paths -> paths.forEach { source ->
                require(!Files.isSymbolicLink(source)) { "Aemil resources contain a symbolic link" }
                val target = profile.gameDirectory.resolve("resources").resolve(sourceResources.relativize(source))
                if (Files.isDirectory(source)) Files.createDirectories(target)
                else if (Files.notExists(target)) {
                    Files.createDirectories(target.parent)
                    Files.copy(source, target)
                }
            } }
        }
    }

    private fun modId(path: Path): String? = runCatching {
        ZipFile(path.toFile()).use { zip ->
            val entry = zip.getEntry("fabric.mod.json") ?: return@use null
            zip.getInputStream(entry).use { JsonParser.parseReader(it.reader()).asJsonObject.get("id")?.asString }
        }
    }.getOrNull()

    private fun copyZip(source: Path, staging: Path) {
        require(Files.isRegularFile(source) && source.fileName.toString().endsWith(".zip", true)) { "Select a MultiMC/Prism instance folder or ZIP" }
        ZipFile(source.toFile()).use { zip ->
            val entries = zip.entries().asSequence().toList()
            require(entries.size <= MAX_FILES) { "Profile contains too many files" }
            val packs = entries.filter { !it.isDirectory && (it.name == "mmc-pack.json" || it.name.endsWith("/mmc-pack.json")) }
            require(packs.size == 1) { "Profile ZIP must contain exactly one mmc-pack.json" }
            val prefix = packs.single().name.removeSuffix("mmc-pack.json")
            var total = 0L
            var hasGame = entries.any { it.name.startsWith(prefix + ".minecraft/") || it.name.startsWith(prefix + "minecraft/") }
            entries.filter { !it.isDirectory && it.name.startsWith(prefix) }.forEach { entry ->
                val relative = entry.name.removePrefix(prefix)
                val path = when {
                    relative == "mmc-pack.json" || relative == "instance.cfg" -> relative
                    relative.startsWith(".minecraft/") -> { hasGame = true; "game/" + relative.removePrefix(".minecraft/") }
                    relative.startsWith("minecraft/") -> { hasGame = true; "game/" + relative.removePrefix("minecraft/") }
                    relative.startsWith("jarmods/") || relative.startsWith("patches/") || relative.startsWith("instMods/") || relative.startsWith("libraries/") -> error("Profiles with custom libraries, patches or JAR mods are not supported yet")
                    else -> return@forEach
                }
                val target = safeTarget(staging, path)
                Files.createDirectories(target.parent)
                zip.getInputStream(entry).use { input ->
                    Files.newOutputStream(target, java.nio.file.StandardOpenOption.CREATE_NEW).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var entryBytes = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            entryBytes += count
                            require(total <= MAX_BYTES) { "Profile exceeds the 4 GiB import limit" }
                            if (relative == "mmc-pack.json" || relative == "instance.cfg") {
                                require(entryBytes <= 4L * 1024 * 1024) { "Profile metadata is too large" }
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
            require(hasGame) { "Profile ZIP has no Minecraft game files" }
        }
    }

    private fun copyFolder(source: Path, staging: Path) {
        require(Files.isRegularFile(source.resolve("mmc-pack.json"))) { "Folder has no mmc-pack.json" }
        require(Files.size(source.resolve("mmc-pack.json")) <= 4L * 1024 * 1024) { "Profile metadata is too large" }
        if (Files.exists(source.resolve("instance.cfg"))) require(Files.size(source.resolve("instance.cfg")) <= 4L * 1024 * 1024) { "Profile metadata is too large" }
        listOf("patches", "jarmods", "instMods", "libraries").forEach { name ->
            val path = source.resolve(name)
            if (Files.isDirectory(path)) Files.list(path).use { require(!it.findAny().isPresent) { "Profiles with custom patches or JAR mods are not supported yet" } }
        }
        Files.copy(source.resolve("mmc-pack.json"), staging.resolve("mmc-pack.json"))
        if (Files.isRegularFile(source.resolve("instance.cfg"))) Files.copy(source.resolve("instance.cfg"), staging.resolve("instance.cfg"))
        val game = listOf(source.resolve(".minecraft"), source.resolve("minecraft")).firstOrNull(Files::isDirectory)
            ?: error("Profile folder has no Minecraft game directory")
        var count = 0
        var total = 0L
        Files.walk(game).use { paths -> paths.forEach { path ->
            require(!Files.isSymbolicLink(path)) { "Profile contains a symbolic link: $path" }
            val target = safeTarget(staging.resolve("game"), game.relativize(path).joinToString("/") { it.toString() })
            if (Files.isDirectory(path)) Files.createDirectories(target) else {
                require(Files.isRegularFile(path)) { "Profile contains an unsupported file: $path" }
                count++
                total += Files.size(path)
                require(count <= MAX_FILES && total <= MAX_BYTES) { "Profile exceeds the import limits" }
                Files.createDirectories(target.parent)
                Files.copy(path, target, StandardCopyOption.COPY_ATTRIBUTES)
            }
        } }
    }

    private fun safeTarget(root: Path, relative: String): Path {
        require(!relative.contains('\\') && !relative.startsWith('/') && relative.split('/').none { it == ".." || it.contains(':') }) { "Profile contains an unsafe path" }
        val target = root.resolve(relative).normalize()
        require(target.startsWith(root.normalize())) { "Profile contains an unsafe path" }
        return target
    }
}
