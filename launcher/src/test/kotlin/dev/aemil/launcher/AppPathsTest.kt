package dev.aemil.launcher

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import java.nio.file.Files

class AppPathsTest {
    @Test
    fun userFacingFoldersResolveToMinecraftRoot() {
        assertEquals(AemilPaths.minecraftRoot.resolve("mods"), AemilPaths.userFacingDirectory("mods"))
        assertEquals(AemilPaths.minecraftRoot.resolve("saves"), AemilPaths.userFacingDirectory("saves"))
        assertEquals(AemilPaths.minecraftRoot.resolve("resourcepacks"), AemilPaths.userFacingDirectory("resourcepacks"))
    }

    @Test
    fun ensureLayoutCreatesInternalAndSharedFolders() {
        AemilPaths.ensureLayout()
        assertTrue(Files.isDirectory(AemilPaths.root.resolve("state")))
        assertTrue(Files.isDirectory(AemilPaths.minecraftRoot.resolve("mods")))
        assertTrue(Files.isDirectory(AemilPaths.minecraftRoot.resolve("saves")))
        assertTrue(Files.isDirectory(AemilPaths.minecraftRoot.resolve("resourcepacks")))
    }
}
