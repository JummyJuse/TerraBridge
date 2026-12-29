# TerraBridge

Experimental interoperability between separately installed Terraria/TerraVoxel and Minecraft/Confluence. No third-party assets or binaries are included.

## Milestone 0.1: local read-only connection

- TerraVoxel 0.1.137, tModLoader 2026.10.3.1 (Terraria 1.4.4).
- Minecraft Java 1.21.1, NeoForge 21.1.268, Java 21. Confluence is an optional installed dependency for this first diagnostic; content mapping is not implemented yet.
- This version exposes a local snapshot of the active TerraVoxel player and one block near their feet. It does not change either world, render remote players, sync inventories, or grant playable crossplay.
- Load both games on the same PC, using disposable worlds. Do not expose the diagnostic listener over a network.

## Build

Minecraft: `cd minecraft && gradle build` with Gradle 8.12.1 and Java 21. Install the resulting JAR from `build/libs` into the Minecraft mods folder.

Terraria: copy the entire `terraria/TerraBridge` directory into tModLoader's ModSources folder and use Workshop > Develop Mods > Build + Reload. Alternatively use the tModLoader command-line `-build /absolute/path/to/TerraBridge`. Enable TerraVoxel and TerraBridge. The adapter uses reflection against public runtime interfaces, so no third-party assembly is needed to compile it.

The GitHub Actions build is experimental and has not been validated in a running game. Artifacts are on the Actions run page, if the corresponding jobs succeed.

## Test in game

1. Launch Terraria, enter a fresh **single-player** TerraVoxel 3D world.
2. In Terraria chat, type `/terrabridge start`.
3. Launch Minecraft with TerraBridge installed and enter a disposable single-player world with commands enabled.
4. Run `/terrabridge status`. It should display TerraVoxel's raw XYZ and a nearby raw block ID.
5. Move in Terraria, run the Minecraft command again, and compare the coordinates.
6. In Terraria, type `/terrabridge stop` when finished. Leaving the world also closes the listener.

The listener binds only to IPv4 loopback port 37651. Minecraft reads data asynchronously; no game-state access occurs on network threads. See protocol/README.md for the wire contract.

## Roadmap

1. Verify coordinate convention, block palette, runtime availability and world loading.
2. Add authenticated sessions, bounded region snapshots and explicit mapping of supported block IDs to already installed content.
3. Render remote players and reconcile movement.
4. Mirror terrain edits with server validation and explicit authoritative ownership.
5. Add item transfers, entity synchronization, then combat and progression.

Proposed authority for later milestones: TerraVoxel for world and mob logic, with a Minecraft server as a mirror. This is subject to runtime verification.

## Mapping diagnostics

`/terrabridge status` now includes raw Terraria tile and drop IDs when the palette is available. In Minecraft, `/terrabridge registry <term>` searches the actually installed block, item and entity registries (first 25 matches). These are read-only diagnostics, not automatic mappings. See [the rendering audit](docs/rendering.md).
