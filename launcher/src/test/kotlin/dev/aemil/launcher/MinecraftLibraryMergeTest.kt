package dev.aemil.launcher

import com.google.gson.JsonParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MinecraftLibraryMergeTest {
    @Test
    fun loaderOverridesMatchingVanillaLibraryButPreservesClassifiers() {
        val vanilla = JsonParser.parseString("""[
            {"name":"org.lwjgl.lwjgl:lwjgl-platform:2.9.2","natives":{"osx":"natives-osx"}},
            {"name":"example:library:1.0"},
            {"name":"example:library:1.0:extra"}
        ]""").asJsonArray
        val loader = JsonParser.parseString("""[
            {"name":"org.lwjgl.lwjgl:lwjgl-platform:2.9.4+legacyfabric.17","natives":{"osx":"natives-osx"}},
            {"name":"example:library:2.0","rules":[{"action":"disallow"}]}
        ]""").asJsonArray
        val selected = MinecraftInstaller.mergeLibraries(vanilla, loader).map { it.get("name").asString }
        assertEquals(listOf("org.lwjgl.lwjgl:lwjgl-platform:2.9.4+legacyfabric.17", "example:library:1.0", "example:library:1.0:extra"), selected)
    }

    @Test
    fun rejectsMalformedCoordinates() {
        val invalid = JsonParser.parseString("""[{"name":"not-a-coordinate"}]""").asJsonArray
        assertFailsWith<IllegalArgumentException> { MinecraftInstaller.mergeLibraries(invalid) }
    }

    @Test
    fun featureRulesUseDisabledFeaturesAndRespectRuleOrder() {
        fun rule(json: String) = JsonParser.parseString(json).asJsonObject
        assertTrue(MinecraftInstaller.isLibraryAllowed(rule("""{"rules":[{"action":"allow"},{"action":"disallow","features":{"is_demo_user":true}}]}""")))
        assertFalse(MinecraftInstaller.isLibraryAllowed(rule("""{"rules":[{"action":"allow","features":{"is_demo_user":true}}]}""")))
        assertTrue(MinecraftInstaller.isLibraryAllowed(rule("""{"rules":[{"action":"allow","features":{"is_demo_user":false}}]}""")))
        assertFalse(MinecraftInstaller.isLibraryAllowed(rule("""{"rules":[{"action":"allow"},{"action":"disallow","features":{"is_demo_user":false}}]}""")))
    }
}
