# Aemil 2.1

A Fabric-based Minecraft client and desktop launcher. The initial development target is Minecraft Java Edition 26.3 on macOS and Windows.

## Modules

- `launcher`: Kotlin + Compose Desktop launcher UI.
- `client`: Fabric Loom client mod, compiled for Java 25 and Minecraft 26.3.

Built-in Aemil features are part of the client and are not user-toggleable as separate mods. The normal Fabric `mods` directory is reserved for user-added mods; the launcher can enable or disable those files. Fabric API and Fabric Language Kotlin are packaged as runtime dependencies for compatibility and Kotlin entrypoints.

This is the initial integration stage, not the completed port of all requested feature areas. Aemil's Zoom is implemented in the client. Dynamic FPS, Mod Menu, Cloth Config, FerriteCore, Lithium, Krypton, Continuity, Architectury API, Forge Config API Port, Sodium, and Iris are pinned as bundled Fabric components for Minecraft 26.3. Dynamic FPS, Continuity, Sodium, and Iris retain their in-game settings screens; built-in features cannot be toggled from the launcher. Phosphor 0.8.1 is installed only for its supported Minecraft 1.19.x versions, not 26.3.

## Build

Use a JDK 25 or newer and run:

```sh
./gradlew build
```

Run the launcher:

```sh
./gradlew :launcher:run
```

Build a macOS `.dmg` installer on macOS or a Windows `.exe` installer on Windows (these formats cannot be cross-built):

```sh
./gradlew :launcher:packageDmg
./gradlew :launcher:packageExe
```

The native installer includes a Java runtime, so users do not need to install Java separately. Native release builds run on their target operating system; GitHub release tags build an Apple Silicon macOS DMG and a Windows x64 EXE. The initial installers are not signed or notarized; macOS may block a downloaded app until the user approves it in Privacy & Security, and Windows may show SmartScreen. A runnable launcher JAR remains available for development:

```sh
./gradlew :launcher:uberJar
```

The JAR is written to `launcher/build/libs/aemil-launcher-2.1-all.jar` and includes the current OS's Compose Desktop runtime. Native C/C++/Rust/ASM work will be considered for measured performance hot spots after the packaged launcher is stable.

The launcher uses the standard Minecraft data root for user-facing game data and stores only Aemil-managed data in its `aemil` subdirectory:

- macOS: `~/Library/Application Support/minecraft/aemil`
- Windows: `%APPDATA%\.minecraft\aemil`

Minecraft versions, libraries, and Aemil Profile installations use the standard `.minecraft` layout. User-facing folders such as `mods`, `config`, `saves`, `resourcepacks`, `shaderpacks`, `screenshots`, and `logs` are shared directly from `.minecraft`; Aemil's settings, profile records, migration backups, and built-in source mods remain under `.minecraft/aemil`. Fabric API is nested inside the Aemil Profile client JAR, while the Aemil Profile source JAR is managed in `.minecraft/aemil/mods` and synchronized to the runtime `.minecraft/mods` folder before launch. Existing per-version folders are migrated without overwriting files, with collisions backed up. The runnable JAR registers an `Aemil Profile <version>` installation in the official Minecraft Launcher. Fabric Loader remains profile/runtime infrastructure. For Minecraft 26.3, the launcher places the integrated Aemil client module in the shared runtime `mods` folder and hides Aemil's built-in components from Mod Menu. Penetra and Baritone remain visible as user-added mods. Users do not install the Aemil module separately.

The launcher settings store the English/Korean language choice in `launcher.properties`. Aemil's zoom settings are configured in-game and stored in the Fabric config directory.

The current development build also contains an experimental direct launch and Microsoft device-code login flow. It requires an Aemil Microsoft application client ID with access to the necessary Xbox and Minecraft services, supplied through `AEMIL_MICROSOFT_CLIENT_ID` or the `aemil.microsoft.clientId` JVM property. Tokens are kept only in memory for the current session. Direct launch needs the Java major version specified by the selected Minecraft release; `AEMIL_JAVA_8_HOME`, `AEMIL_JAVA_17_HOME`, and similar variables can select an installed runtime. This flow has not yet been verified with a real Microsoft account or actual game launch.

## Current scope

- Initial client target: Minecraft 26.3.
- The launcher version selector searches Mojang's release list. Install downloads Minecraft and loader metadata, assets, and libraries into the standard `.minecraft` directory, resolves the best published Fabric API build for the selected game version, then registers an isolated Aemil game directory in `launcher_profiles.json`.
- Legacy Fabric support is under development. For older versions, the installer assembles the published API aggregator and its Maven modules into a runtime JAR. Isolated profile installation has succeeded for 1.5.2, 1.7.10, 1.8.9, and 1.12.2; actual game launch and other legacy versions still require validation.
- Minecraft 1.13.2 has Legacy Fabric Loader metadata, but the current Legacy Fabric API aggregator metadata contains no exact `+1.13.2` artifact. Its API modules need a separate resolution strategy before the version can be prepared by Aemil.
- When using the profile-installer JAR, close Minecraft Launcher during installation so it does not overwrite profile registration. Reopen it and choose `Aemil Profile <version>` to sign in and play.
- Aemil Profile's integrated feature module currently targets Minecraft 26.3. Other selected versions receive an Aemil Profile profile, matching Fabric API, and user mods, without the 26.3 Aemil feature bundle.
- Launcher language choices: English and Korean.
- Zoom: listed in Minecraft `Options → Controls`; hold `C`, scroll while held to adjust magnification, release and press again to return to the configured default. Default/minimum/maximum values are stored in the Aemil config.
- Dynamic FPS uses its upstream 26.3 build and original configuration UI through Mod Menu and Cloth Config. These components are bundled and are not listed as user-toggleable mods. Mod Menu's update checker is disabled by default; Aemil has no Modrinth catalog or integration.
- FerriteCore, Lithium, and Krypton provide built-in memory, game logic, and networking optimizations. Hydrogen is excluded because it is archived and its upstream recommends FerriteCore as a replacement; its old patches are not copied into the current FerriteCore code.
- Continuity provides connected textures with its upstream configuration screen. It is enabled as a built-in component and is not a user-toggleable mod.
- Architectury API and Forge Config API Port are bundled as compatibility libraries for user-added mods.
- Sodium 0.9.2 and Iris 1.11.7 are bundled for Minecraft 26.3 and retain their in-game settings screens. Phosphor 0.8.1 is installed on Minecraft 1.19.x only. Hydrogen is excluded per project direction.
- Phosphor's lighting optimization logic will be preserved and adapted for every Minecraft version Aemil supports, including 26.3; the current 1.19.x artifact is a compatibility bridge while those version-specific ports are developed.
- Launcher settings hold language, Minecraft version, built-in feature information, and per-version user Fabric mod management. Fabric mod JARs can be imported into the selected version; existing `.minecraft/mods` jars remain available as shared imports.
- The desktop app can import a local MultiMC or Prism instance ZIP or folder into a separate Aemil profile. Game files are copied, and the original is preserved. Only vanilla/Fabric-style components are supported; custom launch commands, patches, JAR mods, and custom libraries are rejected. Preparing an imported Fabric profile requests its recorded Loader version; the source launcher's Java and memory settings are not transferred.
- Aemil targets broad compatibility with ordinary Fabric mods by using Fabric Loader and Fabric API builds matched to the selected Minecraft version. No launcher can guarantee every Fabric mod: mods may require a different game version, Java release, loader/API level, client/server side, or other dependencies, or conflict with each other. Loader errors identify unmet requirements when a mod declares them.
- The HUD stays visible during play and remains configurable through Minecraft's in-game settings. Aemil-owned settings are placed in existing Minecraft settings screens; upstream components retain their original screens and navigation.
