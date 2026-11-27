package dev.aemil.launcher

import com.google.gson.JsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith

class MinecraftProcessLauncherTest {
    @Test
    fun buildsLegacyArgumentsForSelectedInstanceAndOverridesLibraries() {
        requireNotNull(System.getProperty("aemil.minecraftRoot")) { "Tests require an isolated Minecraft root" }
        val root = AemilPaths.minecraftRoot
        val versionDirectory = root.resolve("versions/1.5.2")
        Files.createDirectories(versionDirectory)
        Files.writeString(versionDirectory.resolve("1.5.2.json"), """{
            "assetIndex":{"id":"pre-1.6"},"mainClass":"vanilla.Main",
            "minecraftArguments":"${'$'}{auth_player_name} ${'$'}{auth_session} --gameDir ${'$'}{game_directory} --assetsDir ${'$'}{game_assets}",
            "libraries":[{"name":"example:library:1.0"}]
        }""")
        val fabric = versionDirectory.resolve("fabric.json")
        Files.writeString(fabric, """{"mainClass":"fabric.Main","libraries":[{"name":"example:library:2.0"}]}""")
        val library = root.resolve("libraries/example/library/2.0/library-2.0.jar")
        Files.createDirectories(library.parent)
        Files.write(library, byteArrayOf())
        val client = versionDirectory.resolve("1.5.2.jar")
        Files.write(client, byteArrayOf())
        val profile = InstalledProfile("1.5.2", "release", "0.20.1", "aemil-loader-0.20.1-1.5.2", fabric, client, JsonObject(), null, emptyList())
        val session = MicrosoftAuthentication.MinecraftSession("Player", "player-id", "dummy-token", Instant.now().plusSeconds(60))
        val instance = root.resolve("aemil/imported-profiles/test/game")
        val command = MinecraftProcessLauncher.createCommand(profile, session, Path.of("fake-java"), root.resolve("natives"), instance)
        assertContains(command, "fabric.Main")
        assertContains(command, "Player")
        assertContains(command, "token:dummy-token:player-id")
        assertContains(command, instance.toString())
        assertContains(command, root.resolve("assets/virtual/pre-1.6").toString())
        val classpath = command[command.indexOf("-cp") + 1]
        assertContains(classpath, library.toString())
        assertFalse(classpath.contains("library-1.0.jar"))
        assertFalse(command.any { it.contains("${'$'}{") })

        val expired = MicrosoftAuthentication.MinecraftSession("Player", "player-id", "dummy-token", Instant.now().minusSeconds(1))
        assertFailsWith<IllegalStateException> {
            MinecraftProcessLauncher.createCommand(profile, expired, Path.of("fake-java"), root.resolve("natives"), instance)
        }
    }

    @Test
    fun buildsModernArgumentsAndAppliesDisabledFeatureRules() {
        requireNotNull(System.getProperty("aemil.minecraftRoot")) { "Tests require an isolated Minecraft root" }
        val root = AemilPaths.minecraftRoot
        val versionDirectory = root.resolve("versions/26.3")
        Files.createDirectories(versionDirectory)
        Files.writeString(versionDirectory.resolve("26.3.json"), """{
            "assetIndex":{"id":"26.3"},"mainClass":"vanilla.Main",
            "arguments":{
              "jvm":["-Djava.library.path=${'$'}{natives_directory}","-cp","${'$'}{classpath}",
                {"rules":[{"action":"allow","features":{"is_demo_user":true}}],"value":"-Ddemo=true"},
                {"rules":[{"action":"allow"},{"action":"disallow","features":{"is_demo_user":true}}],"value":"-Dnormal=true"}],
              "game":["--username","${'$'}{auth_player_name}","--accessToken","${'$'}{auth_access_token}"]
            },"libraries":[]
        }""")
        val fabric = versionDirectory.resolve("fabric.json")
        Files.writeString(fabric, """{"mainClass":"fabric.Main","libraries":[]}""")
        val client = versionDirectory.resolve("26.3.jar")
        Files.write(client, byteArrayOf())
        val profile = InstalledProfile("26.3", "release", "0.20.1", "aemil-loader-0.20.1-26.3", fabric, client, JsonObject(), null, emptyList())
        val session = MicrosoftAuthentication.MinecraftSession("Player", "player-id", "dummy-token", Instant.now().plusSeconds(60))
        val command = MinecraftProcessLauncher.createCommand(profile, session, Path.of("fake-java"), root.resolve("natives"), root.resolve("game"))
        assertContains(command, "-Dnormal=true")
        assertFalse(command.contains("-Ddemo=true"))
        assertContains(command, "fabric.Main")
        assertContains(command, "dummy-token")
        assertFalse(command.any { it.contains("${'$'}{") })
    }
}
