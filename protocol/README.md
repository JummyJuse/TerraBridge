# Local snapshot protocol v1

Transport: TCP IPv4 127.0.0.1:37651 only. A client connects and reads one UTF-8 JSON line, then the server closes the connection. Legacy clients send no request bytes; optionally send ASCII `W` immediately on connect to request a 15-cell cube. The server waits up to about 100 ms for this optional byte. Max line: 4096 bytes (legacy) or 16384 bytes (wide); client timeouts: 1500 ms. First wide response may be not-ready until the game thread captures the region. No commands, credentials, or game assets are transmitted. No remote access or game writes.

Ready example:
```json
{"v":1,"ready":true,"x":12.5,"y":42.0,"z":-2.0,"sampleX":12,"sampleY":41,"sampleZ":-2,"loaded":true,"block":7}
```
Values are raw TerraVoxel positions, not yet converted to Minecraft coordinates. Sample is floor(X), floor(Y)-1, floor(Z). `block` is a raw TerraVoxel byte ID when loaded, otherwise null. Do not assume a palette value matches a Minecraft item/block ID. Error state: {"v":1,"ready":false,"error":"not_active"}.

The listener is opt-in and single-player only, with no persistent data. A future writable protocol requires authentication, coordinate conversion, ownership, replay protection, rate limits and validated mutations.

Optional v1 sample fields `tileId` and `dropId` are raw Terraria registry values read from TerraVoxel's public block palette, or null when unavailable. Negative values are preserved as reported; do not infer semantics. They are hints for an explicit mapping, not Minecraft registry IDs.

Optional `region` snapshot: `ox`, `oy`, `oz` are raw integer origin coordinates; `size` is 7; `ids` and `flags` are base64-encoded arrays of exactly 343 bytes, indexed as `(dy * 7 + dz) * 7 + dx`. Flag 0 = unloaded (ID meaningless), 1 = loaded nonsolid, 2 = loaded solid, 3 = loaded but solidity unknown. A missing or null region is supported by old readers. It is a bounded game-thread sample, not an exact collision mesh. All raw IDs are version-dependent.


Wide region: `size` is 15 and both arrays have 3375 bytes. Index is `(dy * size + dz) * size + dx`. The server samples it about twice per second after a wide request; coordinates and region come from the same capture. Legacy region remains size 7.


Optional linked test: ASCII `P` followed by exactly three big-endian IEEE 754 doubles (raw TerraVoxel X, Y, Z, 24 bytes). This requests the wide snapshot and publishes an ephemeral peer position; nonfinite or out-of-range values are ignored. `peerState` is the last game-thread marker status, not an immediate acknowledgment. The receiver expires the position after two seconds. Only a visual marker may be emitted; no authoritative game state is changed.


Confirmed test break: ASCII `B` followed by three signed big-endian 32-bit coordinates and one expected raw byte ID (13 bytes). Response is a short JSON line with `v` and `edit`: queued/busy/rejected/unsupported. A queued request is not authorization; only a physical F9 press on the active local Terraria client can consume one pending plain-dirt edit, within 15 seconds, after game-thread validation. No automatic writes from the wire. The wide snapshot includes `editState` as a later diagnostic. This is not a general-purpose writable protocol.
