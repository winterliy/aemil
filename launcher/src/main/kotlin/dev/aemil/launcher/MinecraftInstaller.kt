package dev.aemil.launcher

import com.google.gson.JsonElement
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.GsonBuilder
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.imageio.ImageIO

internal data class InstalledProfile(
    val gameVersion: String,
    val versionType: String,
    val fabricVersion: String,
    val profileId: String,
    val versionJson: Path,
    val clientJar: Path,
    val assetIndex: JsonObject,
    val loggingConfigPath: Path?,
    val nativeJars: List<NativeLibrary>,
)

internal data class NativeLibrary(val jar: Path, val exclusions: Set<String>)

internal object MinecraftInstaller {
    const val AEMIL_LOADER_VERSION = "2.1"
    private const val MANIFEST_URL = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
    private const val FABRIC_META_URL = "https://meta.fabricmc.net/v2/versions/loader"
    private const val LEGACY_FABRIC_META_URL = "https://meta.legacyfabric.net/v2/versions/loader"
    private const val FABRIC_MAVEN = "https://maven.fabricmc.net"
    private val http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
    internal val operatingSystem: String by lazy {
        val name = System.getProperty("os.name").lowercase(Locale.ROOT)
        when {
            name.contains("win") -> "windows"
            name.contains("mac") || name.contains("darwin") -> "osx"
            name.contains("linux") -> "linux"
            else -> error("Unsupported operating system: $name")
        }
    }

    @JvmOverloads
    fun install(gameVersion: String, progress: (String, Int, Int) -> Unit, registerVanillaProfile: Boolean = true, requestedLoaderVersion: String? = null): InstalledProfile {
        AemilPaths.ensureLayout()
        progress("Fetching Minecraft $gameVersion metadata", 0, 1)
        val manifest = getJson(URI.create(MANIFEST_URL))
        val versionEntry = manifest.getAsJsonArray("versions").firstOrNull { entry ->
            entry.asJsonObject.get("id")?.asString == gameVersion
        }?.asJsonObject ?: error("Minecraft version $gameVersion was not found in Mojang's version manifest")
        val vanilla = getJson(URI.create(versionEntry.get("url").asString), versionEntry.get("sha1")?.asString)
        val vanillaDir = AemilPaths.minecraftRoot.resolve("versions").resolve(gameVersion)
        Files.createDirectories(vanillaDir)
        val vanillaJsonPath = vanillaDir.resolve("$gameVersion.json")
        writeJson(vanillaJsonPath, vanilla)

        val client = vanilla.getAsJsonObject("downloads")?.getAsJsonObject("client")
            ?: error("Minecraft $gameVersion has no client download")
        val clientPath = vanillaDir.resolve("$gameVersion.jar")

        progress("Finding a stable Aemil Profile for $gameVersion", 0, 1)
        val legacyFabric = isLegacyFabricVersion(gameVersion)
        val loaderMetaUrl = if (legacyFabric) LEGACY_FABRIC_META_URL else FABRIC_META_URL
        val loaders = getJsonArray(URI.create("$loaderMetaUrl/$gameVersion"))
        val loader = loaders.firstOrNull {
            val candidate = it.asJsonObject.getAsJsonObject("loader")
            if (requestedLoaderVersion == null) candidate.get("stable")?.asBoolean == true
            else candidate.get("version")?.asString == requestedLoaderVersion
        }
            ?.asJsonObject?.getAsJsonObject("loader")?.get("version")?.asString
            ?: error("Fabric Loader ${requestedLoaderVersion ?: "stable"} is unavailable for Minecraft $gameVersion")
        val fabricProfile = getJson(URI.create("$loaderMetaUrl/$gameVersion/$loader/profile/json"))
        installFabricLoaderResource(gameVersion, loader)
        val fabricProfileId = fabricProfile.get("id")?.asString ?: error("Loader profile did not include an ID")
        val profileId = "aemil-profile-$AEMIL_LOADER_VERSION-$gameVersion"
        fabricProfile.addProperty("id", profileId)
        val fabricDir = AemilPaths.minecraftRoot.resolve("versions").resolve(profileId)
        Files.createDirectories(fabricDir)
        val profilePath = fabricDir.resolve("$profileId.json")
        writeJson(profilePath, fabricProfile)

        val assetIndexInfo = vanilla.getAsJsonObject("assetIndex") ?: error("Minecraft $gameVersion has no asset index")
        val assetIndexName = assetIndexInfo.get("id").asString
        val assetIndexPath = AemilPaths.minecraftRoot.resolve("assets/indexes/$assetIndexName.json")
        val assetIndex = downloadJson(
            URI.create(assetIndexInfo.get("url").asString),
            assetIndexPath,
            assetIndexInfo.get("sha1")?.asString,
        )
        val loggingFile = vanilla.getAsJsonObject("logging")?.getAsJsonObject("client")?.getAsJsonObject("file")
        val loggingConfigPath = loggingFile?.let { AemilPaths.minecraftRoot.resolve("assets/log_configs/${it.get("id").asString}") }

        val libraries = mergeLibraries(vanilla.getAsJsonArray("libraries"), fabricProfile.getAsJsonArray("libraries"))
        val artifacts = libraries.mapNotNull(::artifactFor)
        val natives = libraries.mapNotNull { library -> nativeFor(library) }
        val objects = assetIndex.getAsJsonObject("objects").entrySet().map { it.value.asJsonObject }
        val allDownloads = buildList {
            add(Download(client.get("url").asString, clientPath, client.get("sha1")?.asString))
            if (loggingFile != null && loggingConfigPath != null) {
                add(Download(loggingFile.get("url").asString, loggingConfigPath, loggingFile.get("sha1")?.asString))
            }
            addAll(artifacts)
            natives.forEach { (download, _) -> add(download) }
            objects.forEach { asset ->
                val hash = asset.get("hash").asString
                val objectPath = AemilPaths.minecraftRoot.resolve("assets/objects/${hash.take(2)}/$hash")
                add(Download("https://resources.download.minecraft.net/${hash.take(2)}/$hash", objectPath, hash))
            }
        }.distinctBy { it.target }

        val finished = AtomicInteger(0)
        val total = allDownloads.size
        progress("Downloading Minecraft files (0/$total)", 0, total)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures = allDownloads.map { download ->
                pool.submit {
                    download(download)
                    val completed = finished.incrementAndGet()
                    progress("Downloading Minecraft files ($completed/$total)", completed, total)
                }
            }
            futures.forEach { it.get() }
        } catch (failure: Exception) {
            throw (failure.cause ?: failure)
        } finally {
            pool.shutdownNow()
        }

        materializeLegacyAssets(assetIndex, assetIndexName, gameVersion, assetIndexInfo.get("map_to_resources")?.asBoolean == true)

        val installedNatives = natives.map { (download, exclusions) -> NativeLibrary(download.target, exclusions) }
        AemilPaths.ensureGameLayout(gameVersion)
        if (gameVersion != "26.3") installFabricApi(gameVersion)
        AemilPaths.synchronizeUserMods(gameVersion)
        writeOwnProfile(gameVersion, loader, profileId)
        if (requestedLoaderVersion == null) writeOwnProfile(gameVersion, null, profileId)
        if (registerVanillaProfile) registerLauncherProfile(gameVersion, profileId, assetIndex, clientPath)
        return InstalledProfile(gameVersion, versionEntry.get("type").asString, loader, profileId, profilePath, clientPath, assetIndex, loggingConfigPath, installedNatives)
    }

    @JvmOverloads
    fun findInstalled(gameVersion: String, loaderVersion: String? = null): InstalledProfile? {
        val ownProfile = ownProfilePath(gameVersion, loaderVersion)
        val profileId = if (Files.exists(ownProfile)) {
            Files.newBufferedReader(ownProfile).use { JsonParser.parseReader(it).asJsonObject.get("profileId")?.asString }
        } else {
            val profilesPath = AemilPaths.minecraftRoot.resolve("launcher_profiles.json")
            if (Files.notExists(profilesPath)) return null
            val profiles = Files.newBufferedReader(profilesPath).use { JsonParser.parseReader(it).asJsonObject }.getAsJsonObject("profiles")
            profiles?.getAsJsonObject("Aemil Profile $gameVersion")?.get("lastVersionId")?.asString
        } ?: return null
        if (!profileId.startsWith("aemil-profile-$AEMIL_LOADER_VERSION-") || Path.of(profileId).fileName.toString() != profileId) return null
        if (loaderVersion != null && profileId != "aemil-profile-$AEMIL_LOADER_VERSION-$gameVersion") return null
        val profilePath = AemilPaths.minecraftRoot.resolve("versions/$profileId/$profileId.json")
        val vanillaPath = AemilPaths.minecraftRoot.resolve("versions/$gameVersion/$gameVersion.json")
        val clientPath = AemilPaths.minecraftRoot.resolve("versions/$gameVersion/$gameVersion.jar")
        if (listOf(profilePath, vanillaPath, clientPath).any(Files::notExists)) return null
        val vanilla = Files.newBufferedReader(vanillaPath).use { JsonParser.parseReader(it).asJsonObject }
        val fabric = Files.newBufferedReader(profilePath).use { JsonParser.parseReader(it).asJsonObject }
        val assetIndexInfo = vanilla.getAsJsonObject("assetIndex") ?: return null
        val assetIndexPath = AemilPaths.minecraftRoot.resolve("assets/indexes/${assetIndexInfo.get("id").asString}.json")
        if (Files.notExists(assetIndexPath)) return null
        val assetIndex = Files.newBufferedReader(assetIndexPath).use { JsonParser.parseReader(it).asJsonObject }
        val natives = mergeLibraries(vanilla.getAsJsonArray("libraries"), fabric.getAsJsonArray("libraries"))
            .mapNotNull(::nativeFor).map { (download, exclusions) -> NativeLibrary(download.target, exclusions) }
        if (natives.any { Files.notExists(it.jar) }) return null
        val loggingFile = vanilla.getAsJsonObject("logging")?.getAsJsonObject("client")?.getAsJsonObject("file")
        val loggingPath = loggingFile?.let { AemilPaths.minecraftRoot.resolve("assets/log_configs/${it.get("id").asString}") }
        val loader = AEMIL_LOADER_VERSION
        return InstalledProfile(gameVersion, vanilla.get("type")?.asString ?: "release", loader, profileId,
            profilePath, clientPath, assetIndex, loggingPath, natives)
    }

    private fun ownProfilePath(gameVersion: String, loaderVersion: String?): Path {
        require(gameVersion.matches(Regex("[A-Za-z0-9._+\\-]+")) && (loaderVersion == null || loaderVersion.matches(Regex("[A-Za-z0-9._+\\-]+")))) { "Invalid profile version" }
        return if (loaderVersion == null) AemilPaths.root.resolve("profiles/$gameVersion.json")
        else AemilPaths.root.resolve("profiles/$gameVersion/$loaderVersion.json")
    }

    private fun writeOwnProfile(gameVersion: String, loaderVersion: String?, profileId: String) {
        val target = ownProfilePath(gameVersion, loaderVersion)
        Files.createDirectories(target.parent)
        val temporary = target.resolveSibling("${target.fileName}.tmp")
        Files.writeString(temporary, JsonObject().apply { addProperty("profileId", profileId) }.toString())
        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun registerLauncherProfile(gameVersion: String, profileId: String, assetIndex: JsonObject, clientPath: Path) {
        val launcherProfiles = AemilPaths.minecraftRoot.resolve("launcher_profiles.json")
        val root = if (Files.exists(launcherProfiles)) {
            Files.newBufferedReader(launcherProfiles).use { JsonParser.parseReader(it).asJsonObject }
        } else {
            JsonObject()
        }
        val profiles = root.getAsJsonObject("profiles") ?: JsonObject().also { root.add("profiles", it) }
        val profileName = "Aemil Profile $gameVersion"
        val legacyProfile = profiles.remove("Aemil Fabric $gameVersion")?.asJsonObject
        val profile = profiles.getAsJsonObject(profileName) ?: legacyProfile ?: JsonObject().also { created ->
            val now = Instant.now().toString()
            created.addProperty("name", profileName)
            created.addProperty("type", "custom")
            created.addProperty("created", now)
        }
        profile.addProperty("name", profileName)
        profiles.add(profileName, profile)
        profile.addProperty("lastVersionId", profileId)
        profile.addProperty("gameDir", AemilPaths.minecraftRoot.toAbsolutePath().toString())
        profile.addProperty("lastUsed", Instant.now().toString())
        wheatIcon(assetIndex, clientPath)?.let { profile.addProperty("icon", it) }
        val temporary = launcherProfiles.resolveSibling("${launcherProfiles.fileName}.tmp")
        Files.writeString(temporary, GsonBuilder().setPrettyPrinting().create().toJson(root))
        try {
            Files.move(temporary, launcherProfiles, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary, launcherProfiles, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun installFabricLoaderResource(gameVersion: String, loaderVersion: String) {
        val embedded = MinecraftInstaller::class.java.getResourceAsStream("/builtin/fabric/$gameVersion/fabric-loader.jar")
            ?: return
        val destination = AemilPaths.minecraftRoot.resolve("libraries/net/fabricmc/fabric-loader/$loaderVersion/fabric-loader-$loaderVersion.jar")
        Files.createDirectories(destination.parent)
        val temporary = destination.resolveSibling("${destination.fileName}.embedded")
        embedded.use { input -> Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING) }
        val embeddedVersion = ZipFile(temporary.toFile()).use { archive ->
            val metadata = archive.getEntry("fabric.mod.json")
            if (metadata == null) null else archive.getInputStream(metadata).use { input ->
                JsonParser.parseReader(input.reader()).asJsonObject.get("version")?.asString
            }
        }
        if (embeddedVersion != loaderVersion) {
            Files.deleteIfExists(temporary)
            return
        }
        try {
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun installFabricApi(gameVersion: String) {
        val destinationDir = AemilPaths.root.resolve("mods")
        Files.createDirectories(destinationDir)
        val destination = destinationDir.resolve("fabric-api.jar")
        val embedded = MinecraftInstaller::class.java.getResourceAsStream("/builtin/fabric/$gameVersion/fabric-api.jar")
        if (embedded != null) {
            embedded.use { input -> Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING) }
            return
        }

        val legacy = isLegacyFabricVersion(gameVersion)
        val maven = if (legacy) "https://maven.legacyfabric.net" else FABRIC_MAVEN
        val apiPath = if (legacy) "net/legacyfabric/legacy-fabric-api/legacy-fabric-api" else "net/fabricmc/fabric-api/fabric-api"
        val artifactName = if (legacy) "legacy-fabric-api" else "fabric-api"
        val metadataRequest = HttpRequest.newBuilder(URI.create("$maven/$apiPath/maven-metadata.xml")).GET().build()
        val metadataResponse = http.send(metadataRequest, HttpResponse.BodyHandlers.ofString())
        check(metadataResponse.statusCode() in 200..299) { "Could not find Fabric API versions (${metadataResponse.statusCode()})" }
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        }
        val document = factory.newDocumentBuilder().parse(ByteArrayInputStream(metadataResponse.body().toByteArray()))
        val versions = document.getElementsByTagName("version")
        val compatible = (0 until versions.length).map { versions.item(it).textContent }
            .filter { it.substringAfter('+', "") == gameVersion }
        val apiVersion = compatible.maxWithOrNull { left, right -> compareFabricApiVersions(left, right) }
            ?: error("No Fabric API build is published for Minecraft $gameVersion")
        val relativePath = "$apiPath/$apiVersion/$artifactName-$apiVersion.jar"
        val artifactUri = URI.create("$maven/$relativePath")
        val checksumRequest = HttpRequest.newBuilder(URI.create("$maven/$relativePath.sha1")).GET().build()
        val checksumResponse = http.send(checksumRequest, HttpResponse.BodyHandlers.ofString())
        check(checksumResponse.statusCode() in 200..299) { "Could not verify Fabric API $apiVersion checksum (${checksumResponse.statusCode()})" }
        val checksum = checksumResponse.body().trim().split(Regex("\\s+")).firstOrNull().orEmpty()
        check(checksum.matches(Regex("[0-9a-fA-F]{40}"))) { "Fabric API $apiVersion returned an invalid SHA-1 checksum" }
        val temporary = destination.resolveSibling("${destination.fileName}.tmp")
        download(Download(artifactUri.toString(), temporary, checksum))
        if (legacy) bundleLegacyApiModules(maven, apiPath, apiVersion, temporary, factory)
        try {
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun bundleLegacyApiModules(maven: String, apiPath: String, apiVersion: String, apiJar: Path, factory: DocumentBuilderFactory) {
        val pomUrl = "$maven/$apiPath/$apiVersion/legacy-fabric-api-$apiVersion.pom"
        val response = http.send(HttpRequest.newBuilder(URI.create(pomUrl)).GET().build(), HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() in 200..299) { "Could not download Legacy Fabric API dependency metadata (${response.statusCode()})" }
        val pom = factory.newDocumentBuilder().parse(ByteArrayInputStream(response.body().toByteArray()))
        val dependencies = pom.getElementsByTagName("dependency")
        val modules = (0 until dependencies.length).map { dependencies.item(it) as org.w3c.dom.Element }.map { dependency ->
            fun field(name: String) = dependency.getElementsByTagName(name).item(0)?.textContent.orEmpty()
            val group = field("groupId")
            val name = field("artifactId")
            val version = field("version")
            require(group == "net.legacyfabric.legacy-fabric-api" && name.matches(Regex("[a-zA-Z0-9_.-]+")) && version.matches(Regex("[a-zA-Z0-9_.+\\-]+"))) {
                "Unsupported Legacy Fabric API dependency: $group:$name:$version"
            }
            Triple(group, name, version)
        }
        check(modules.isNotEmpty()) { "Legacy Fabric API has no published module dependencies" }
        val cache = AemilPaths.root.resolve("builtin-mods/legacy-api-cache")
        Files.createDirectories(cache)
        val executor = Executors.newFixedThreadPool(8)
        val downloaded = try {
            modules.map { (group, name, version) -> executor.submit<Pair<String, Path>> {
                val file = "$name-$version.jar"
                val relative = "${group.replace('.', '/')}/$name/$version/$file"
                val checksumResponse = http.send(HttpRequest.newBuilder(URI.create("$maven/$relative.sha1")).GET().build(), HttpResponse.BodyHandlers.ofString())
                check(checksumResponse.statusCode() in 200..299) { "Cannot verify Legacy Fabric module $name" }
                val sha1 = checksumResponse.body().trim().split(Regex("\\s+")).firstOrNull().orEmpty()
                check(sha1.matches(Regex("[0-9a-fA-F]{40}"))) { "Invalid checksum for Legacy Fabric module $name" }
                val target = cache.resolve(file)
                download(Download("$maven/$relative", target, sha1))
                file to target
            } }.map { it.get() }
        } finally {
            executor.shutdownNow()
        }
        val bundled = apiJar.resolveSibling("${apiJar.fileName}.bundled")
        ZipFile(apiJar.toFile()).use { original ->
            val metadataEntry = original.getEntry("fabric.mod.json") ?: error("Legacy Fabric API has no mod metadata")
            val metadata = original.getInputStream(metadataEntry).use { JsonParser.parseReader(it.reader()).asJsonObject }
            val nested = metadata.getAsJsonArray("jars") ?: JsonArray().also { metadata.add("jars", it) }
            ZipOutputStream(Files.newOutputStream(bundled)).use { output ->
                original.entries().asSequence().filterNot { it.name == "fabric.mod.json" }.forEach { entry ->
                    output.putNextEntry(ZipEntry(entry.name))
                    if (!entry.isDirectory) original.getInputStream(entry).use { it.copyTo(output) }
                    output.closeEntry()
                }
                downloaded.forEach { (name, path) ->
                    val nestedPath = "META-INF/jars/$name"
                    nested.add(JsonObject().also { it.addProperty("file", nestedPath) })
                    output.putNextEntry(ZipEntry(nestedPath))
                    Files.newInputStream(path).use { it.copyTo(output) }
                    output.closeEntry()
                }
                output.putNextEntry(ZipEntry("fabric.mod.json"))
                output.write(metadata.toString().toByteArray(Charsets.UTF_8))
                output.closeEntry()
            }
        }
        Files.move(bundled, apiJar, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun isLegacyFabricVersion(version: String): Boolean {
        val parts = version.split('.')
        return parts.size >= 2 && parts[0] == "1" && (parts[1].toIntOrNull() ?: Int.MAX_VALUE) < 14
    }

    private fun compareFabricApiVersions(left: String, right: String): Int {
        val leftParts = left.substringBefore('+').split('.').map { it.toIntOrNull() ?: 0 }
        val rightParts = right.substringBefore('+').split('.').map { it.toIntOrNull() ?: 0 }
        for (index in 0 until maxOf(leftParts.size, rightParts.size)) {
            val difference = leftParts.getOrElse(index) { 0 }.compareTo(rightParts.getOrElse(index) { 0 })
            if (difference != 0) return difference
        }
        return left.compareTo(right)
    }

    fun extractNatives(profile: InstalledProfile): Path {
        val directory = AemilPaths.minecraftRoot.resolve("versions/${profile.profileId}/natives")
        Files.createDirectories(directory)
        profile.nativeJars.forEach { native ->
            ZipFile(native.jar.toFile()).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || entry.name.startsWith("META-INF/") || native.exclusions.any(entry.name::startsWith)) continue
                    val output = directory.resolve(entry.name).normalize()
                    require(output.startsWith(directory)) { "Native archive contains an unsafe entry" }
                    Files.createDirectories(output.parent)
                    zip.getInputStream(entry).use { input -> Files.copy(input, output, StandardCopyOption.REPLACE_EXISTING) }
                }
            }
        }
        return directory
    }

    private fun artifactFor(library: JsonObject): Download? {
        if (!allowed(library)) return null
        val downloads = library.getAsJsonObject("downloads")
        val artifact = downloads?.getAsJsonObject("artifact")
        if (artifact != null) {
            return Download(
                artifact.get("url").asString,
                AemilPaths.minecraftRoot.resolve("libraries/${artifact.get("path").asString}"),
                artifact.get("sha1")?.asString,
            )
        }
        // Libraries that only publish native classifiers have no base JAR to download.
        if (downloads != null || library.has("natives")) return null
        val name = library.get("name")?.asString ?: return null
        val (path, _) = mavenPath(name)
        val base = library.get("url")?.asString ?: "https://libraries.minecraft.net/"
        return Download(base.trimEnd('/') + "/" + path, AemilPaths.minecraftRoot.resolve("libraries/$path"), library.get("sha1")?.asString)
    }

    internal fun isLibraryAllowed(library: JsonObject): Boolean = allowed(library)

    internal fun mergeLibraries(vararg groups: JsonArray?): List<JsonObject> {
        val selected = linkedMapOf<String, JsonObject>()
        groups.filterNotNull().forEach { libraries -> libraries.forEach libraryLoop@ { entry ->
            val library = entry.asJsonObject
            if (!allowed(library)) return@libraryLoop
            val coordinate = library.get("name")?.asString ?: return@libraryLoop
            val parts = coordinate.substringBefore('@').split(':')
            require(parts.size >= 3) { "Invalid Maven coordinate: $coordinate" }
            val classifier = parts.getOrNull(3).orEmpty()
            val extension = coordinate.substringAfter('@', "jar")
            val key = "${parts[0]}:${parts[1]}:$classifier@$extension"
            selected[key] = library
        } }
        return selected.values.toList()
    }

    internal fun libraryPath(library: JsonObject): Path? {
        val artifact = library.getAsJsonObject("downloads")?.getAsJsonObject("artifact")
        if (artifact != null) return AemilPaths.minecraftRoot.resolve("libraries/${artifact.get("path").asString}")
        val name = library.get("name")?.asString ?: return null
        val (path, _) = mavenPath(name)
        return AemilPaths.minecraftRoot.resolve("libraries/$path")
    }

    private fun nativeFor(library: JsonObject): Pair<Download, Set<String>>? {
        if (!allowed(library)) return null
        val classifierTemplate = library.getAsJsonObject("natives")?.get(operatingSystem)?.asString ?: return null
        val classifier = classifierTemplate.replace("\${arch}", if (System.getProperty("os.arch").contains("64")) "64" else "32")
        val nativeArtifact = library.getAsJsonObject("downloads")?.getAsJsonObject("classifiers")?.getAsJsonObject(classifier)
        if (nativeArtifact != null) {
            val path = nativeArtifact.get("path").asString
            val url = nativeArtifact.get("url").asString
            val exclusions = library.getAsJsonObject("extract")?.getAsJsonArray("exclude")
                ?.map { it.asString }?.toSet().orEmpty()
            return Download(url, AemilPaths.minecraftRoot.resolve("libraries/$path"), nativeArtifact.get("sha1")?.asString) to exclusions
        }
        val name = library.get("name")?.asString ?: return null
        val (path, _) = mavenPath(name.substringBefore('@') + ":$classifier")
        val base = library.get("url")?.asString ?: "https://libraries.minecraft.net/"
        val target = AemilPaths.minecraftRoot.resolve("libraries/$path")
        return Download(base.trimEnd('/') + "/" + path, target, null) to emptySet()
    }

    private fun mavenPath(coordinate: String): Pair<String, String> {
        val nameAndExtension = coordinate.substringAfter('@', "jar")
        val parts = coordinate.substringBefore('@').split(':')
        require(parts.size >= 3) { "Invalid Maven coordinate: $coordinate" }
        val group = parts[0].replace('.', '/')
        val artifact = parts[1]
        val version = parts[2]
        val classifier = parts.getOrNull(3)?.let { "-$it" }.orEmpty()
        val file = "$artifact-$version$classifier.$nameAndExtension"
        return "$group/$artifact/$version/$file" to nameAndExtension
    }

    private fun allowed(library: JsonObject): Boolean {
        val rules = library.getAsJsonArray("rules") ?: return true
        var result = false
        rules.forEach { element ->
            val rule = element.asJsonObject
            val os = rule.getAsJsonObject("os")
            val osMatches = os == null || (
                (os.get("name") == null || os.get("name").asString == operatingSystem) &&
                    (os.get("arch") == null || os.get("arch").asString.toRegex().containsMatchIn(System.getProperty("os.arch"))) &&
                    (os.get("version") == null || os.get("version").asString.toRegex().containsMatchIn(System.getProperty("os.version")))
                )
            // Aemil currently enables no optional launcher features (demo, quick play, custom resolution).
            val featuresMatch = rule.getAsJsonObject("features")?.entrySet()?.all { !it.value.asBoolean } ?: true
            if (osMatches && featuresMatch) result = rule.get("action")?.asString == "allow"
        }
        return result
    }

    private fun downloadJson(uri: URI, target: Path, sha1: String?): JsonObject {
        download(Download(uri.toString(), target, sha1))
        return Files.newBufferedReader(target).use { JsonParser.parseReader(it).asJsonObject }
    }

    private fun materializeLegacyAssets(assetIndex: JsonObject, assetIndexName: String, gameVersion: String, mapToResources: Boolean) {
        val mapAssetsToResources = mapToResources || assetIndex.get("map_to_resources")?.asBoolean == true
        val virtualName = if (assetIndex.get("virtual")?.asBoolean == true || mapAssetsToResources) assetIndexName else null
        if (virtualName == null && !mapAssetsToResources) return
        assetIndex.getAsJsonObject("objects").entrySet().forEach { (name, assetElement) ->
            val hash = assetElement.asJsonObject.get("hash").asString
            val source = AemilPaths.minecraftRoot.resolve("assets/objects/${hash.take(2)}/$hash")
            val targets = buildList {
                if (virtualName != null) add(AemilPaths.minecraftRoot.resolve("assets/virtual/$virtualName/$name"))
                if (mapAssetsToResources) add(AemilPaths.minecraftRoot.resolve("resources/$name"))
            }
            targets.forEach { target ->
                val normalized = target.normalize()
                val base = if (target.startsWith(AemilPaths.minecraftRoot.resolve("assets/"))) AemilPaths.minecraftRoot.resolve("assets")
                else AemilPaths.minecraftRoot
                require(normalized.startsWith(base)) { "Asset index contains an unsafe path" }
                Files.createDirectories(normalized.parent)
                if (Files.notExists(normalized)) {
                    runCatching { Files.createLink(normalized, source) }
                        .getOrElse { Files.copy(source, normalized) }
                }
            }
        }
    }

    private fun getJson(uri: URI, expectedSha1: String? = null): JsonObject {
        return getJsonElement(uri, expectedSha1).asJsonObject
    }

    private fun getJsonArray(uri: URI, expectedSha1: String? = null): JsonArray {
        return getJsonElement(uri, expectedSha1).asJsonArray
    }

    private fun getJsonElement(uri: URI, expectedSha1: String? = null): JsonElement {
        val request = HttpRequest.newBuilder(uri).header("User-Agent", "AemilLauncher/0.1").GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofByteArray())
        check(response.statusCode() in 200..299) { "Request failed (${response.statusCode()}): $uri" }
        val body = response.body()
        if (expectedSha1 != null) {
            val actual = MessageDigest.getInstance("SHA-1").digest(body).joinToString("") { "%02x".format(it) }
            check(actual.equals(expectedSha1, ignoreCase = true)) { "SHA-1 mismatch for metadata at $uri" }
        }
        return JsonParser.parseString(body.toString(Charsets.UTF_8))
    }

    private fun wheatIcon(assetIndex: JsonObject, clientPath: Path): String? {
        val hash = assetIndex.getAsJsonObject("objects")
            ?.get("minecraft/textures/item/wheat.png")
            ?.asJsonObject?.get("hash")?.asString
        if (hash != null) {
            val icon = AemilPaths.minecraftRoot.resolve("assets/objects/${hash.take(2)}/$hash")
            if (Files.exists(icon)) return profileIconDataUri(Files.readAllBytes(icon))
        }
        return wheatIconFromClientJar(clientPath)
    }

    private fun wheatIconFromClientJar(clientPath: Path): String? = ZipFile(clientPath.toFile()).use { jar ->
        val entry = jar.getEntry("assets/minecraft/textures/item/wheat.png") ?: return@use null
        jar.getInputStream(entry).use { input ->
            profileIconDataUri(input.readBytes())
        }
    }

    private fun profileIconDataUri(png: ByteArray): String {
        val source = ImageIO.read(ByteArrayInputStream(png)) ?: error("Minecraft wheat texture is not a valid PNG")
        val scaled = BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB)
        val graphics = scaled.createGraphics()
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
            graphics.drawImage(source, 0, 0, scaled.width, scaled.height, null)
        } finally {
            graphics.dispose()
        }
        val encoded = ByteArrayOutputStream().use { output ->
            check(ImageIO.write(scaled, "png", output)) { "Could not encode the Aemil profile icon" }
            java.util.Base64.getEncoder().encodeToString(output.toByteArray())
        }
        return "data:image/png;base64,$encoded"
    }

    private fun writeJson(path: Path, json: JsonObject) {
        Files.createDirectories(path.parent)
        Files.writeString(path, json.toString())
    }

    private data class Download(val url: String, val target: Path, val sha1: String?)

    private fun download(download: Download) {
        Files.createDirectories(download.target.parent)
        if (Files.exists(download.target) && validSha1(download.target, download.sha1)) return
        val temporary = download.target.resolveSibling("${download.target.fileName}.part")
        Files.deleteIfExists(temporary)
        val request = HttpRequest.newBuilder(URI.create(download.url)).header("User-Agent", "AemilLauncher/0.1").GET().build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofFile(temporary))
        if (response.statusCode() !in 200..299) {
            Files.deleteIfExists(temporary)
            error("Download failed (${response.statusCode()}): ${download.url}")
        }
        check(validSha1(temporary, download.sha1)) { "SHA-1 mismatch for ${download.target.fileName}" }
        try {
            Files.move(temporary, download.target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(temporary, download.target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun validSha1(path: Path, expected: String?): Boolean {
        if (expected == null) return Files.exists(path)
        val digest = MessageDigest.getInstance("SHA-1")
        Files.newInputStream(path).use { input: InputStream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.equals(expected, ignoreCase = true)
    }
}
