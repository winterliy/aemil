package dev.aemil.launcher

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.BeforeClass

class ImportedProfilesTest {
    companion object {
        private lateinit var root: Path

        @JvmStatic
        @BeforeClass
        fun configureRoot() {
            requireNotNull(System.getProperty("aemil.minecraftRoot")) { "Tests require an isolated Minecraft root" }
            root = AemilPaths.minecraftRoot
            Files.createDirectories(root)
        }

        private fun archive(entries: Map<String, String>): Path {
            val zip = Files.createTempFile(root, "profile-", ".zip")
            ZipOutputStream(Files.newOutputStream(zip)).use { out ->
                entries.forEach { (name, content) ->
                    out.putNextEntry(ZipEntry(name))
                    out.write(content.toByteArray())
                    out.closeEntry()
                }
            }
            return zip
        }

        private fun pack(loader: String = "net.fabricmc.fabric-loader") =
            """{"components":[{"uid":"net.minecraft","version":"1.12.2"},{"uid":"$loader","version":"0.20.1"}]}"""
    }

    @Test
    fun importsIsolatedZipAndPreparesRuntime() {
        val source = archive(mapOf(
            "instance/mmc-pack.json" to pack(),
            "instance/instance.cfg" to "name=Example\n",
            "instance/.minecraft/saves/world/level.dat" to "world-data",
        ))
        val original = Files.readAllBytes(source)
        val imported = ImportedProfiles.import(source)
        assertEquals("Example", imported.name)
        assertEquals("1.12.2", imported.gameVersion)
        assertEquals("0.20.1", imported.loaderVersion)
        assertEquals("world-data", Files.readString(imported.gameDirectory.resolve("saves/world/level.dat")))
        assertTrue(original.contentEquals(Files.readAllBytes(source)))

        assertFailsWith<IllegalArgumentException> { ImportedProfiles.prepareRuntime(imported, "0.19.0") }
        val defaultMods = AemilPaths.gameDirectory("1.12.2").resolve("mods")
        Files.createDirectories(defaultMods)
        val api = defaultMods.resolve("fabric-api.jar")
        ZipOutputStream(Files.newOutputStream(api)).use { out ->
            out.putNextEntry(ZipEntry("fabric.mod.json"))
            out.write("""{"id":"legacy-fabric-api"}""".toByteArray())
            out.closeEntry()
        }
        ImportedProfiles.prepareRuntime(imported, "0.20.1")
        assertTrue(Files.isRegularFile(imported.gameDirectory.resolve("mods/aemil-runtime-fabric-api.jar")))
        assertTrue(ImportedProfiles.list().any { it.id == imported.id })
    }

    @Test
    fun rejectsUnsafeAndUnsupportedArchives() {
        val unsafe = archive(mapOf("mmc-pack.json" to pack(), ".minecraft/../../outside" to "bad"))
        assertFailsWith<IllegalArgumentException> { ImportedProfiles.import(unsafe) }
        assertTrue(Files.notExists(root.resolve("outside")))

        val forge = archive(mapOf("mmc-pack.json" to pack("net.minecraftforge"), ".minecraft/options.txt" to ""))
        assertFailsWith<IllegalArgumentException> { ImportedProfiles.import(forge) }

        val commands = archive(mapOf("mmc-pack.json" to pack(), "instance.cfg" to "OverrideCommands=true\nPreLaunchCommand=echo test\n", ".minecraft/options.txt" to ""))
        assertFailsWith<IllegalArgumentException> { ImportedProfiles.import(commands) }
    }

    @Test
    fun importsInstanceFolderWithoutChangingSource() {
        val source = Files.createTempDirectory(root, "instance-")
        Files.writeString(source.resolve("mmc-pack.json"), pack())
        Files.writeString(source.resolve("instance.cfg"), "name=Folder profile\n")
        val sourceSave = source.resolve("minecraft/saves/world/level.dat")
        Files.createDirectories(sourceSave.parent)
        Files.writeString(sourceSave, "original")
        val imported = ImportedProfiles.import(source)
        Files.writeString(imported.gameDirectory.resolve("saves/world/level.dat"), "copy")
        assertEquals("original", Files.readString(sourceSave))
        assertEquals("Folder profile", imported.name)
    }
}
