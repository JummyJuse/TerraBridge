# Rendering audit (TerraVoxel 0.1.137)

Static inspection of the user-provided mod package. No assets, textures, geometry, animations or third-party implementation code are included in this repository.

Findings:
- Only one standalone Blockbench model was packaged; its manifest describes an optional tile/style-level model override. The model has four elements, one embedded texture and two animation entries.
- The assembly references native Terraria texture tables for NPCs, projectiles, equipment, players, armor, walls and liquids. This is evidence it uses base-game resources, not evidence that every object is directly sprite-derived.
- Separate rendering types for creature geometry, sprite bodies, furniture, held items, tree and block meshes, atlas building, and player poses indicate mixed procedural geometry and texture-driven rendering. Some imported furniture overrides are also possible.
- A visual override for Minecraft cannot be assumed to follow from unpacking a resource folder: much of the geometry is computed by the runtime.
- Individual algorithms, coordinate conventions, animation fidelity and lighting have not been tested in game.

## TerraBridge direction

Use existing installed Confluence registry entries, IDs and their renderers with an explicit mapping maintained by TerraBridge. Use original or permissioned assets for any new visual additions; do not reconstruct or redistribute third-party meshes, textures or proprietary animations. Preserve actual game state and animation intent over the wire rather than copying rendering code.

Mapping diagnostics in this update:
- Inspect raw tile/drop identifiers alongside the sampled block.
- Search installed Minecraft registries by term, including Confluence entries where installed.
- Treat a missing or ambiguous mapping as unsupported, never silently choose an unrelated item or entity.

Future: explicit semantic mapping, shared animation state (idle/move/attack), independent visual adapters, and test scenes for consistency.
