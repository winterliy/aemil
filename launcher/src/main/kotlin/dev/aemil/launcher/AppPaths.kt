package dev.aemil.launcher

import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

internal object AemilPaths {
    private val os = System.getProperty("os.name").lowercase()
    private val home = Path.of(System.getProperty("user.home"))

    val minecraftRoot: Path = System.getProperty("aemil.minecraftRoot")?.let(Path::of) ?: when {
        os.contains("mac") -> home.resolve("Library/Application Support/minecraft")
        os.contains("win") -> Path.of(System.getenv("APPDATA") ?: home.resolve("AppData/Roaming").toString()).resolve(".minecraft")
        else -> home.resolve(".minecraft")
    }
    val root: Path = minecraftRoot.resolve("aemil")
    val mods = root.resolve("mods")
    private val userFacingFolders = listOf(
        "mods", "config", "saves", "resourcepacks", "shaderpacks", "screenshots", "logs", "crash-reports",
    )

    fun userFacingDirectory(name: String): Path {
        require(name in userFacingFolders) { "Unsupported Minecraft user-facing folder: $name" }
        return minecraftRoot.resolve(name)
    }

    fun ensureLayout() {
        listOf("updates", "profiles", "mods", "config", "logs", "state", "backups", "builtin-mods")
            .forEach { Files.createDirectories(root.resolve(it)) }

        userFacingFolders.forEach { Files.createDirectories(userFacingDirectory(it)) }
        migrateLegacyUserFolders()

        val modMenuConfig = root.resolve("config/modmenu.json")
        if (Files.notExists(modMenuConfig)) {
            Files.writeString(modMenuConfig, "{\"update_checker\":false}\n")
        }
    }

    private fun migrateLegacyUserFolders() {
        val instances = root.resolve("instances")
        if (!Files.isDirectory(instances)) return
        val legacyFolders = userFacingFolders
        Files.list(instances).use { versions ->
            versions.filter(Files::isDirectory).forEach { instance ->
                legacyFolders.forEach { name ->
                    val source = instance.resolve(name)
                    if (!Files.exists(source)) return@forEach
                    val target = userFacingDirectory(name)
                    Files.walk(source).use { paths ->
                        paths.forEach { path ->
                            val relative = source.relativize(path)
                            val destination = target.resolve(relative)
                            if (Files.isDirectory(path)) {
                                Files.createDirectories(destination)
                            } else if (Files.isRegularFile(path)) {
                                Files.createDirectories(destination.parent)
                                if (Files.exists(destination)) {
                                    val backup = root.resolve("backups/legacy/${instance.fileName}/$name").resolve(relative)
                                    Files.createDirectories(backup.parent)
                                    Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING)
                                } else {
                                    Files.move(path, destination, StandardCopyOption.REPLACE_EXISTING)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun gameDirectory(version: String): Path = root.resolve("instances").resolve(version)

    fun ensureGameLayout(version: String) {
        val gameDirectory = gameDirectory(version)
        listOf("resources").forEach { Files.createDirectories(gameDirectory.resolve(it)) }
        val modMenuConfig = userFacingDirectory("config").resolve("modmenu.json")
        val config = if (Files.exists(modMenuConfig)) {
            Files.newBufferedReader(modMenuConfig).use { com.google.gson.JsonParser.parseReader(it).asJsonObject }
        } else {
            com.google.gson.JsonObject()
        }
        config.addProperty("update_checker", false)
        val hiddenMods = config.getAsJsonArray("hidden_mods") ?: com.google.gson.JsonArray().also { config.add("hidden_mods", it) }
        setOf(
            "aemil-profile", "fabric-api", "fabric-language-kotlin", "dynamic-fps", "cloth-config",
            "ferritecore", "lithium", "krypton", "continuity", "sodium", "iris", "architectury",
            "forgeconfigapiport",
        ).forEach { id -> if (hiddenMods.none { it.asString == id }) hiddenMods.add(id) }
        Files.createDirectories(modMenuConfig.parent)
        Files.writeString(modMenuConfig, com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(config))
    }

    fun installAemilLoader(version: String): Path? {
        if (version != "26.3") return null
        val loaderJar = root.resolve("mods/aemil-profile.jar")
        Files.createDirectories(loaderJar.parent)
        val resource = AemilPaths::class.java.getResourceAsStream("/builtin/aemil-profile.jar")
            ?: error("The built-in Aemil Profile JAR is missing from the launcher")
        val temporary = loaderJar.resolveSibling("${loaderJar.fileName}.tmp")
        resource.use { input -> Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING) }
        try {
            Files.move(temporary, loaderJar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary, loaderJar, StandardCopyOption.REPLACE_EXISTING)
        }
        return loaderJar
    }

    private fun installPhosphor(version: String): Path? {
        if (version !in setOf("1.19", "1.19.1", "1.19.2", "1.19.3", "1.19.4")) {
            return null
        }
        val phosphorJar = root.resolve("mods/aemil-phosphor-fabric-1.19.x.jar")
        Files.createDirectories(phosphorJar.parent)
        val resource = AemilPaths::class.java.getResourceAsStream("/builtin/phosphor-fabric-1.19.x.jar")
            ?: error("The built-in Phosphor JAR is missing from the launcher")
        val temporary = phosphorJar.resolveSibling("${phosphorJar.fileName}.tmp")
        resource.use { input -> Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING) }
        try {
            Files.move(temporary, phosphorJar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary, phosphorJar, StandardCopyOption.REPLACE_EXISTING)
        }
        return phosphorJar
    }

    fun synchronizeUserMods(version: String) {
        val instanceMods = userFacingDirectory("mods")
        Files.createDirectories(instanceMods)
        val managedList = root.resolve("state/managed-mods-$version.txt")
        val previouslyManaged = if (Files.exists(managedList)) {
            Files.readAllLines(managedList).filter { name ->
                name.isNotBlank() && Path.of(name).fileName.toString() == name && name.endsWith(".jar", ignoreCase = true)
            }.toSet()
        } else emptySet()
        val legacyManagedList = root.resolve("state/managed-mods.txt")
        if (Files.exists(legacyManagedList)) {
            val legacyManaged = Files.readAllLines(legacyManagedList).toSet()
            setOf("aemil-profile.jar", "aemil-client.jar", "aemil-phosphor-fabric-1.19.x.jar")
                .filter(legacyManaged::contains)
                .forEach { Files.deleteIfExists(minecraftRoot.resolve("mods").resolve(it)) }
        }
        val desired = linkedMapOf<String, Path>()
        UserModsRepository.list().filter { mod ->
            mod.enabled && Files.notExists(instanceMods.resolve("${mod.path.fileName}.disabled"))
        }.forEach { mod ->
            val name = mod.path.fileName.toString().removeSuffix(".disabled")
            require(name !in setOf("aemil-profile.jar", "aemil-client.jar", "aemil-phosphor-fabric-1.19.x.jar")) {
                "The filename $name is reserved for an Aemil built-in component"
            }
            desired[name] = mod.path
        }
        installAemilLoader(version)?.let { desired[it.fileName.toString()] = it }
        installPhosphor(version)?.let { desired[it.fileName.toString()] = it }
        Files.list(instanceMods).use { files ->
            files.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar", true) }
                .forEach { source ->
                    val name = source.fileName.toString()
                    if (Files.notExists(instanceMods.resolve("$name.disabled"))) desired.putIfAbsent(name, source)
                }
        }

        previouslyManaged.filterNot(desired::containsKey).forEach { name ->
            Files.deleteIfExists(instanceMods.resolve(name))
        }
        desired.forEach { (name, source) ->
            val target = instanceMods.resolve(name)
            if (source != target) {
                require(!Files.exists(target) || name in previouslyManaged) {
                    "Cannot install $name because a file with that name already exists in ${instanceMods}. Move or rename the existing file first."
                }
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        Files.createDirectories(managedList.parent)
        val temporary = managedList.resolveSibling("${managedList.fileName}.tmp")
        Files.write(temporary, desired.keys.sorted())
        try {
            Files.move(temporary, managedList, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary, managedList, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun openModsFolder() {
        ensureLayout()
        if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(mods.toFile())
    }

    fun openModsFolder(version: String, selectedGameDirectory: Path? = null) {
        val target = if (selectedGameDirectory != null) selectedGameDirectory.resolve("mods") else userFacingDirectory("mods")
        Files.createDirectories(target)
        if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(target.toFile())
    }

    fun openSharedMinecraftModsFolder() {
        val shared = minecraftRoot.resolve("mods")
        Files.createDirectories(shared)
        if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(shared.toFile())
    }

    fun openLogsFolder(version: String) {
        ensureGameLayout(version)
        if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(userFacingDirectory("logs").toFile())
    }
}
