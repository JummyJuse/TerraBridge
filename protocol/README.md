# Local snapshot protocol v1

Transport: TCP IPv4 127.0.0.1:37651 only. A client connects and reads one UTF-8 JSON line, then the server closes the connection. No request bytes, commands, credentials, or game assets are transmitted. Max line: 4096 bytes; timeouts: 1500 ms. No remote access or game writes.

Ready example:
```json
{"v":1,"ready":true,"x":12.5,"y":42.0,"z":-2.0,"sampleX":12,"sampleY":41,"sampleZ":-2,"loaded":true,"block":7}
```
Values are raw TerraVoxel positions, not yet converted to Minecraft coordinates. Sample is floor(X), floor(Y)-1, floor(Z). `block` is a raw TerraVoxel byte ID when loaded, otherwise null. Do not assume a palette value matches a Minecraft item/block ID. Error state: {"v":1,"ready":false,"error":"not_active"}.

The listener is opt-in and single-player only, with no persistent data. A future writable protocol requires authentication, coordinate conversion, ownership, replay protection, rate limits and validated mutations.

Optional v1 sample fields `tileId` and `dropId` are raw Terraria registry values read from TerraVoxel's public block palette, or null when unavailable. Negative values are preserved as reported; do not infer semantics. They are hints for an explicit mapping, not Minecraft registry IDs.
