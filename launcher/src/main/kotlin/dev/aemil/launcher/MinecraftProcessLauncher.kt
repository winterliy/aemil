package dev.aemil.launcher

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant

/** Starts an installed Aemil profile using an authenticated in-memory session. */
internal object MinecraftProcessLauncher {
    fun launch(profile: InstalledProfile, account: MicrosoftAuthentication.MinecraftSession, gameDirectory: Path = AemilPaths.minecraftRoot): Process {
        check(Instant.now().isBefore(account.expiresAt)) { "Minecraft session expired; sign in again" }
        val vanillaPath = AemilPaths.minecraftRoot.resolve("versions/${profile.gameVersion}/${profile.gameVersion}.json")
        val vanilla = Files.newBufferedReader(vanillaPath).use { JsonParser.parseReader(it).asJsonObject }
        val requiredJava = vanilla.getAsJsonObject("javaVersion")?.get("majorVersion")?.asInt ?: 8
        val javaExecutable = findJava(requiredJava)
        val nativeDir = MinecraftInstaller.extractNatives(profile)
        val command = createCommand(profile, account, javaExecutable, nativeDir, gameDirectory)
        Files.createDirectories(gameDirectory.resolve("logs"))
        return ProcessBuilder(command).directory(gameDirectory.toFile()).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(gameDirectory.resolve("logs/aemil-launch.log").toFile())).start()
    }

    internal fun createCommand(profile: InstalledProfile, account: MicrosoftAuthentication.MinecraftSession, javaExecutable: Path, nativeDir: Path, gameDir: Path): List<String> {
        check(Instant.now().isBefore(account.expiresAt)) { "Minecraft session expired; sign in again" }
        val vanillaPath = AemilPaths.minecraftRoot.resolve("versions/${profile.gameVersion}/${profile.gameVersion}.json")
        val vanilla = Files.newBufferedReader(vanillaPath).use { JsonParser.parseReader(it).asJsonObject }
        val fabric = Files.newBufferedReader(profile.versionJson).use { JsonParser.parseReader(it).asJsonObject }
        val libraries = MinecraftInstaller.mergeLibraries(vanilla.getAsJsonArray("libraries"), fabric.getAsJsonArray("libraries"))
        val classpath = libraries.mapNotNull { library ->
            val downloads = library.getAsJsonObject("downloads")
            if (downloads?.getAsJsonObject("artifact") == null && (downloads != null || library.has("natives"))) return@mapNotNull null
            MinecraftInstaller.libraryPath(library)?.also { check(Files.isRegularFile(it)) { "Missing Minecraft library: $it" } }
        } + profile.clientJar
        val values = mapOf(
            "auth_player_name" to account.playerName,
            "auth_uuid" to account.playerId,
            "auth_access_token" to account.accessToken,
            "auth_session" to "token:${account.accessToken}:${account.playerId}",
            "user_type" to "msa",
            "user_properties" to "{}",
            "version_name" to profile.profileId,
            "version_type" to profile.versionType,
            "game_directory" to gameDir.toString(),
            "assets_root" to AemilPaths.minecraftRoot.resolve("assets").toString(),
            "game_assets" to AemilPaths.minecraftRoot.resolve("assets/virtual/${vanilla.getAsJsonObject("assetIndex").get("id").asString}").toString(),
            "assets_index_name" to vanilla.getAsJsonObject("assetIndex").get("id").asString,
            "natives_directory" to nativeDir.toString(),
            "library_directory" to AemilPaths.minecraftRoot.resolve("libraries").toString(),
            "classpath" to classpath.joinToString(java.io.File.pathSeparator),
            "classpath_separator" to java.io.File.pathSeparator,
            "launcher_name" to "Aemil",
            "launcher_version" to "0.1.0",
            "auth_xuid" to "",
            "clientid" to "",
        )
        fun expand(value: String): String {
            var result = value
            values.forEach { (name, replacement) -> result = result.replace("\${$name}", replacement) }
            check(!result.contains("\${")) { "Unsupported Minecraft launch argument: ${result.substringBefore('=')}" }
            return result
        }
        val jvmArguments = buildList {
            listOf(vanilla, fabric).forEach { version -> addAll(arguments(version.getAsJsonObject("arguments")?.getAsJsonArray("jvm"))) }
        }
        val gameArguments = buildList {
            val modern = vanilla.getAsJsonObject("arguments")?.getAsJsonArray("game")
            if (modern == null) addAll(vanilla.get("minecraftArguments")?.asString?.trim()?.split(Regex("\\s+"))?.filter(String::isNotEmpty).orEmpty())
            else addAll(arguments(modern))
            addAll(arguments(fabric.getAsJsonObject("arguments")?.getAsJsonArray("game")))
        }
        return buildList {
            add(javaExecutable.toString())
            add("-Xmx2G")
            if (jvmArguments.isEmpty()) {
                add("-Djava.library.path=$nativeDir")
                add("-cp")
                add(classpath.joinToString(java.io.File.pathSeparator))
            } else addAll(jvmArguments.map(::expand))
            add(fabric.get("mainClass")?.asString ?: vanilla.get("mainClass").asString)
            addAll(gameArguments.map(::expand))
        }
    }

    private fun arguments(entries: JsonArray?): List<String> = entries?.flatMap { entry ->
        if (entry.isJsonPrimitive) listOf(entry.asString)
        else {
            val item = entry.asJsonObject
            val allowed = MinecraftInstaller.isLibraryAllowed(item)
            if (!allowed) emptyList() else argumentValues(item.get("value"))
        }
    }.orEmpty()

    private fun argumentValues(value: JsonElement): List<String> =
        if (value.isJsonArray) value.asJsonArray.map { it.asString } else listOf(value.asString)

    private fun findJava(required: Int): Path {
        val name = if (MinecraftInstaller.operatingSystem == "windows") "java.exe" else "java"
        val macJava = if (MinecraftInstaller.operatingSystem == "osx" && Files.isExecutable(Path.of("/usr/libexec/java_home"))) runCatching {
            val process = ProcessBuilder("/usr/libexec/java_home", "-v", if (required == 8) "1.8" else required.toString())
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().use { it.readText().trim() }
            if (process.waitFor() == 0) output else null
        }.getOrNull() else null
        val candidates = listOfNotNull(System.getenv("AEMIL_JAVA_${required}_HOME"), System.getenv("JAVA_HOME"), System.getProperty("java.home"), macJava)
            .distinct().map { Path.of(it).resolve("bin").resolve(name) }
        return candidates.firstOrNull { candidate ->
            if (!Files.isRegularFile(candidate)) false else runCatching {
                val process = ProcessBuilder(candidate.toString(), "-version").redirectErrorStream(true).start()
                val text = process.inputStream.bufferedReader().use { it.readText() }
                process.waitFor()
                val version = Regex("version \\\"(1\\.)?(\\d+)").find(text)?.groupValues?.get(2)?.toIntOrNull()
                process.exitValue() == 0 && version == required
            }.getOrDefault(false)
        } ?: error("Minecraft ${required}-compatible Java is required. Set AEMIL_JAVA_${required}_HOME to a Java $required installation.")
    }
}
