# GitHub Issues Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Apply the current Aemil issue decisions: shared user-facing Minecraft folders, hidden built-in Aemil client metadata, text-only loading screen, independent gamma control, and white video-settings text.

**Architecture:** Keep `.minecraft/aemil` for Aemil-owned settings, profiles, state, backups, and cached built-ins. Use the standard Minecraft root for user-facing game data and make migration idempotent. Implement client behavior inside the Fabric client module with safe fallbacks where upstream screens or render paths differ.

**Tech Stack:** Kotlin, Java, Gradle, Fabric Loom, Minecraft 26.3, Compose Desktop launcher, JUnit.

**Spec:** User-approved decisions in the conversation and GitHub issues #2–#6.

## Global Constraints

- `mods`, `config`, `saves`, `resourcepacks`, `shaderpacks`, `screenshots`, `logs`, and crash reports use the standard Minecraft root.
- Aemil built-in mods are hidden from Mod Menu; Penetra and Baritone remain visible as user-added mods.
- The loading screen displays `AEMIL` text without adding a logo asset.
- Gamma control is independent of vanilla gamma and is intended to reach approximately night-vision brightness.
- The custom font remains deferred for copyright reasons.
- Only `shield.json` and `shield_blocking.json` from VanillaTweaks are embedded as client resources.
- Existing user changes must be preserved.

## Review Focus

- Existing `.minecraft/aemil/instances/<version>` data is migrated without overwriting user files; test in the path/migration task.
- Shared `mods` synchronization never deletes unowned user jars; test in the path/synchronization task.
- Built-in filtering does not hide Penetra or Baritone; test in the metadata task.
- Gamma remains bounded and persists independently of vanilla options; test in the client config task.
- Missing/early client resources fall back without preventing Minecraft startup; test or manually verify in client tasks.

### Task 1: Shared Minecraft data paths and migration

**Files:**
- Modify: `launcher/src/main/kotlin/dev/aemil/launcher/AppPaths.kt`
- Modify: `launcher/src/main/kotlin/dev/aemil/launcher/UserModsRepository.kt`
- Modify: `launcher/src/main/kotlin/dev/aemil/launcher/MinecraftInstaller.kt`
- Modify: `launcher/src/main/kotlin/dev/aemil/launcher/ImportedProfiles.kt`
- Test: `launcher/src/test/kotlin/dev/aemil/launcher/AppPathsTest.kt`

**Interfaces:**
- `AemilPaths.gameDirectory(version)` continues to provide the launch directory abstraction, but shared user folders resolve to `minecraftRoot`.
- Migration is idempotent and backs up collisions under `aemil/backups`.

- [ ] Write failing tests for shared folder resolution, collision backup, and preservation of unrelated user mods.
- [ ] Run the focused launcher tests and confirm they fail for the missing shared-path behavior.
- [ ] Implement shared-folder resolution and one-time/idempotent migration.
- [ ] Update installer, import, log, and user-mod flows to use the shared folders.
- [ ] Run focused tests, then the complete launcher test suite.

### Task 2: Built-in Aemil client metadata and Mod Menu hiding

**Files:**
- Modify: `launcher/src/main/kotlin/dev/aemil/launcher/AppPaths.kt`
- Modify: `launcher/src/main/kotlin/dev/aemil/launcher/UserModsRepository.kt`
- Modify: `client/src/main/resources/fabric.mod.json`
- Test: launcher metadata/path tests as appropriate.

- [ ] Add a failing test for the built-in component set and the explicit exception for Penetra/Baritone.
- [ ] Implement the single Aemil client identity/description and hidden-mod configuration.
- [ ] Verify generated/runtime metadata and launcher synchronization behavior.

### Task 3: Independent gamma control

**Files:**
- Create or modify: `client/src/client/kotlin/dev/aemil/client/brightness/`
- Modify: `client/src/client/kotlin/dev/aemil/client/AemilClient.kt`
- Modify: `client/src/client/kotlin/dev/aemil/client/screen/ZoomControlsScreen.kt` or the relevant video-settings integration.
- Modify: `client/src/client/resources/assets/aemil/lang/en_us.json`
- Modify: `client/src/client/resources/assets/aemil/lang/ko_kr.json`
- Test: `client/src/test/` if the client test harness supports the pure config logic.

- [ ] Add failing tests for independent persistence, bounds, and default gamma.
- [ ] Implement a pure gamma configuration controller first, then connect it to the client render path.
- [ ] Apply a bounded post-lighting brightness multiplier that is compatible with Sodium/Iris where possible.
- [ ] Add English/Korean settings labels and verify the in-game behavior manually.

### Task 4: Text-only AEMIL loading screen

**Files:**
- Modify: `client/src/client/kotlin/dev/aemil/client/AemilClient.kt`
- Create or modify: client loading-screen mixin/class and `client/src/client/resources/aemil.mixins.json`
- Modify: language resources if loading text is translatable.

- [ ] Add the smallest available client-side test or compile-time integration check.
- [ ] Implement an `AEMIL` text splash with no logo asset and a vanilla fallback.
- [ ] Build the client and manually verify first launch and resource-loading fallback.

### Task 5: Video-settings white text cleanup

**Files:**
- Modify: relevant client mixin/screen classes discovered during implementation.
- Modify: `client/src/client/resources/assets/aemil/lang/en_us.json`
- Modify: `client/src/client/resources/assets/aemil/lang/ko_kr.json`

- [ ] Identify the Aemil-owned video-settings elements and add a focused visual/manual verification checklist.
- [ ] Change only the targeted unnecessary text to white, leaving upstream functionality intact.
- [ ] Build and manually verify video settings with and without Sodium/Iris.

### Task 6: Documentation and full verification

**Files:**
- Modify: `README.md`
- Modify: `docs/ARCHITECTURE.md`
- Modify: related superpowers spec/plan docs if their assumptions are now stale.

- [ ] Update folder layout, migration, built-in mod, gamma, loading, and deferred-font documentation.
- [ ] Run `./gradlew build`.
- [ ] Review `git diff` and report any platform-dependent manual checks that remain.
