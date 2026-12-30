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
2. Press **F8** while Terraria is focused to start the bridge (or type `/terrabridge start` if chat works).
3. Launch Minecraft with TerraBridge installed and enter a disposable single-player world with commands enabled.
4. Run `/terrabridge status`. It should display TerraVoxel's raw XYZ and a nearby raw block ID.
5. Move in Terraria, run the Minecraft command again, and compare the coordinates.
6. Press **F8** again in Terraria to stop, or type `/terrabridge stop`. Leaving the world also closes the listener.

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

## Strict-content test mode

Strict policy is opt-in per world. It starts with an empty allowlist, so populate it before enabling it. No existing items, mobs, registries, or terrain are deleted. This is an early server-side guard, not full content stripping or crossplay.

- `/terrabridge strict status`
- `/terrabridge strict allow block minecraft:stone` (example only; verify actual mapping first)
- `/terrabridge strict allow item minecraft:stone` (block and item are independent)
- `/terrabridge strict allow entity <namespace:id>`
- `/terrabridge strict deny block <namespace:id>` (other categories supported)
- `/terrabridge strict on` / `/terrabridge strict off`
- `/terrabridge strict reload` after editing `terrabridge-strict.json` at the root of that world.

Operator permission level 4 required. Applies in all dimensions of the selected world when enabled. Blocks ordinary placement, item use, interaction with unmapped blocks/entities, attacking with unmapped items or against unmapped entities, pickup of disallowed items, and mob spawn position checks. Empty hands, air, and player entities remain usable. Existing blocks may be mined with allowed tools; items on the ground are not removed. No automatic matching, terrain replacement, recipe/trade/loot table filtering, creative-tab filtering, inventory cleanup, or comprehensive bypass protection yet. Use disposable test worlds. Strict off restores normal behavior, except legitimate gameplay changes performed while enabled remain.

F8 is a fixed physical toggle for the local single-player diagnostic, with a status message in Terraria and its log. It bypasses the normal chat input.

## Terrain scan test

Both updated adapters are required. F8 in a TerraVoxel single-player world, then `/terrabridge scan` in Minecraft to see counts for a 7×7×7 neighborhood. `/terrabridge preview` displays temporary white particles for the solid cells and a flame at the sample center, six blocks east and four above the command origin. No permanent world changes, assets, or block mapping. Repeat after walking or digging in Terraria. This verifies data flow and approximate axis orientation, not a playable shared terrain yet. Confluence is not needed for these tests; the plan is a standalone bridge using explicit semantic mappings and original or permissioned assets.

## Temporary live block mirror

Use a disposable Minecraft single-player world with cheats enabled and ample empty air. With Terraria bridge running (F8), run `/terrabridge mirror start`; look east/up. A 7×7×7 window of neutral placeholder blocks updates roughly twice per second from Terraria's current player-centered sample. The window stays at the same Minecraft position; it is not world-coordinate-aligned yet. `/terrabridge mirror status` reports current temporary blocks; `/terrabridge mirror stop` removes the blocks the mirror placed. It refuses nonempty/unloaded space, blocks ordinary place/break in the reserved region, stops on conflicting changes or connection loss, and attempts cleanup on graceful shutdown. Crashes or chunk unloading may leave placeholders behind: use a throwaway world and stop before exiting. No two-way edits, full terrain streaming, materials, exact collision shapes, entities, or gameplay sync yet. Keep Strict Mode off for this diagnostic.

## Coordinate-aligned accumulating test

Run `/terrabridge mirror aligned` instead of `mirror start`. The first sample fixes the coordinate offset between worlds. Known cells stay at the same Minecraft coordinates as the Terraria player walks; newly observed cells accumulate, and subsequent samples update only changed cells. Unknown/unloaded cells do not erase earlier data. Placeholder colors are raw-ID modulo eight (not real material mappings); a flame marks the sampled player cell. The session is bounded to 24 cells of displacement per axis and 8192 observed cells. It stops rather than overwrite conflicting Minecraft blocks or exceed bounds. `mirror stop` attempts cleanup of its own temporary cells; crashes/unloaded chunks can leave leftovers. Use a disposable world/free space, keep Strict Mode off, and stop before leaving. The old centered mode remains available with `mirror start`. This is still sampled one-way streaming, not multiplayer or full chunk/world streaming.


## Wider stream test

Update both TerraBridge adapters, start Terraria in single-player and press F8. In Minecraft, run `/terrabridge mirror wide` from a disposable, open-air test world. This streams a 15×15×15 cube (3375 cells), with a 32768-cell cache and 48-cell displacement limit per axis. Both aligned modes now place a flame at the fractional player position transformed with the terrain offset, not just the center cell. The marker is diagnostic, not an avatar. The same conflict and cleanup rules apply; the bigger region needs more empty space and may cost more performance. Stop with `/terrabridge mirror stop`. The 7-cell modes remain unchanged in size. No Confluence needed.


## Remote avatar test

With the wide-compatible Terraria adapter running, install the new Minecraft build and run `/terrabridge mirror avatar` in a disposable single-player world with cheats enabled and empty space. The wide terrain stream now has a named, client-only Minecraft mannequin at the remote player's translated position. Its motion is interpolated over ten Minecraft ticks and its heading is estimated from horizontal movement. It does not represent actual TerraVoxel models, look direction, equipment or animations. It is not a server entity, so it cannot be attacked or saved; stop removes it from the client. The older `/terrabridge mirror wide` remains the flame-marker test. Stop before leaving the world. The Terraria adapter is unchanged for this milestone.


## Linked player-position test

Update both TerraBridge adapters. In Minecraft, use `/terrabridge mirror linked` instead of `avatar`. It sends the Minecraft player's coordinates back using the inverse of the same fixed terrain offset. TerraVoxel receives them on localhost and, when within 64 voxel units of its local player and in a loaded cell, emits three short-lived cyan particles via the installed TerraVoxel public particle interface. This is a diagnostic, not a second playable avatar or multiplayer. Walk into the mirrored area in Minecraft and face that location in Terraria. `/terrabridge mirror status` shows `Terraria peer: emitting`, `waiting`, `outside_range`, `unloaded`, `unsupported` or `failed` (emitting means the API accepted particles, not verified visibility). The marker expires within two seconds of the last packet plus particle lifetime. F8 and `mirror stop` still end the tests. No game-state mutations are sent to Terraria; no assets or animations are exported. Existing avatar orientation remains movement-inferred.


## Confirmed dirt-break test

**Use fresh disposable worlds on both sides; confirmed F9 edits may persist in TerraVoxel's save.** Update both adapters, start F8, then `/terrabridge mirror edit` in Minecraft. Allow the first loaded sample to arrive (startup tolerates longer connection warmup now). Break an orange mirrored dirt placeholder using normal Minecraft controls (other colors are not eligible). The local Minecraft break is canceled, and a request sends the exact raw ID and translated cell to Terraria. Only plain dirt within reach of the mirrored Minecraft player and 12 cells of the Terraria player, not directly underneath them, is eligible. If the Terraria notification says to confirm, press F9 while Terraria is focused within 15 seconds; otherwise it expires. Only this explicit approval calls the installed world SetBlock method, with a final check of the cell, objects, chest support, extra data and liquid. No drops, inventory transfer, arbitrary block IDs or placement yet. `/terrabridge mirror status` exposes the edit state. Wait for the terrain stream to reflect the change; no optimistic Minecraft edit. Existing modes still reject breaks and do not send requests. F8 stops the bridge and discards pending requests.
