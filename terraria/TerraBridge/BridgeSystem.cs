using System;
using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Text;
using System.Text.Json;
using System.Threading;
using System.Threading.Tasks;
using Microsoft.Xna.Framework;
using Microsoft.Xna.Framework.Input;
using Terraria;
using Terraria.ID;
using Terraria.ModLoader;

namespace TerraBridge;

public sealed class BridgeSystem : ModSystem
{
    private const string NotReady = "{\"v\":1,\"ready\":false,\"error\":\"not_active\"}";
    private TcpListener? listener;
    private CancellationTokenSource? cancellation;
    private volatile string snapshot = NotReady, wideSnapshot = NotReady;
    private volatile bool wideRequested;
    private sealed record Peer(Vector3 Position, long Received);
    private volatile Peer? peer;
    private RemoteMarker? marker;
    private string peerState = "waiting";
    private int ticks;
    private bool hotkeyWasDown, confirmWasDown;
    private readonly object editLock = new();
    private sealed record PendingEdit(int X, int Y, int Z, byte Expected, long Received);
    private PendingEdit? pendingEdit;
    private string editState = "idle";
    private MethodInfo? setBlock, objectAt, holdsUpChest, liquidLevel, getExtra;
    private byte dirtId, airId;
    private PropertyInfo? activeProperty, gameProperty;
    private FieldInfo? worldField, playerField, positionField;
    private MethodInfo? getBlock, isLoaded;
    private FieldInfo? tileTypeField, dropField, solidField;

    public string Status => listener == null ? "TerraBridge stopped." : snapshot;

    public string StartBridge()
    {
        if (listener != null) return "TerraBridge already started.";
        if (!ModLoader.TryGetMod("TerraVoxel", out var mod)) return "TerraVoxel is not loaded.";
        try
        {
            var assembly = mod.GetType().Assembly;
            var system = assembly.GetType("TerraVoxel.Core.VoxelSystem", true)!;
            var game = assembly.GetType("TerraVoxel.Core.VoxelGame", true)!;
            var world = assembly.GetType("TerraVoxel.World.VoxelWorld", true)!;
            var player = assembly.GetType("TerraVoxel.Physics.PlayerController", true)!;
            activeProperty = system.GetProperty("Active");
            gameProperty = system.GetProperty("Game");
            worldField = game.GetField("World");
            playerField = game.GetField("Player");
            positionField = player.GetField("Position");
            marker = RemoteMarker.TryCreate(assembly, game);
            Type[] coordinates = { typeof(int), typeof(int), typeof(int) };
            getBlock = world.GetMethod("GetBlock", coordinates);
            isLoaded = world.GetMethod("IsLoaded", coordinates);
            var blockIds = assembly.GetType("TerraVoxel.World.BlockId");
            setBlock = world.GetMethod("SetBlock", new[] { typeof(int), typeof(int), typeof(int), typeof(byte) });
            objectAt = world.GetMethod("ObjectAt", coordinates);
            holdsUpChest = world.GetMethod("HoldsUpChest", coordinates);
            liquidLevel = world.GetMethod("LiquidLevel", coordinates);
            getExtra = world.GetMethod("GetExtra", coordinates);
            if (blockIds?.GetField("Dirt")?.GetRawConstantValue() is byte dirt &&
                blockIds.GetField("Air")?.GetRawConstantValue() is byte air && dirt != air &&
                objectAt != null && holdsUpChest != null && liquidLevel != null && getExtra != null)
            { dirtId = dirt; airId = air; }
            else setBlock = null;
            var blocks = assembly.GetType("TerraVoxel.World.Blocks");
            tileTypeField = blocks?.GetField("TileType", BindingFlags.Public | BindingFlags.Static);
            dropField = blocks?.GetField("Drop", BindingFlags.Public | BindingFlags.Static);
            solidField = blocks?.GetField("Solid", BindingFlags.Public | BindingFlags.Static);
            if (activeProperty == null || gameProperty == null || worldField == null || playerField == null ||
                positionField == null || getBlock == null || isLoaded == null)
                return "TerraVoxel public interface has changed.";
            if (activeProperty.GetValue(null) is not true) return "Enter an active TerraVoxel world first.";
            var local = new TcpListener(IPAddress.Loopback, 37651);
            local.Start(4);
            listener = local;
            cancellation = new CancellationTokenSource();
            var token = cancellation.Token;
            Capture();
            _ = Task.Run(() => Serve(local, token));
            return "TerraBridge started on 127.0.0.1:37651. Read-only unless you confirm a dirt test with F9.";
        }
        catch (Exception e)
        {
            StopBridge();
            return "TerraBridge start failed: " + e.GetType().Name;
        }
    }

    // TerraVoxel can intercept normal chat; use a separate physical key.
    public override void PostUpdateInput() => PollHotkey();

    private void PollHotkey()
    {
        if (Main.dedServ) return;
        var keys = Keyboard.GetState();
        bool down = keys.IsKeyDown(Keys.F8), confirm = keys.IsKeyDown(Keys.F9);
        bool pressed = down && !hotkeyWasDown, confirmPressed = confirm && !confirmWasDown;
        hotkeyWasDown = down;
        confirmWasDown = confirm;
        if (Main.gameMenu || Main.netMode != NetmodeID.SinglePlayer || Main.instance == null || !Main.instance.IsActive) return;
        if (confirmPressed && !pressed && listener != null) ConfirmEdit();
        if (!pressed) return;
        string message;
        if (listener == null) message = StartBridge();
        else { StopBridge(); message = "TerraBridge stopped."; }
        Main.NewText(message);
        Mod.Logger.Info(message);
    }

    public override void PostUpdateEverything()
    {
        PollHotkey();
        if (listener == null) return;
        if (Main.netMode != NetmodeID.SinglePlayer) { StopBridge(); return; }
        if (++ticks % 10 == 0) Capture();
    }

    private void Capture()
    {
        try
        {
            if (activeProperty?.GetValue(null) is not true) { snapshot = wideSnapshot = NotReady; return; }
            object? game = gameProperty?.GetValue(null);
            if (game == null) { snapshot = wideSnapshot = NotReady; return; }
            object? world = worldField?.GetValue(game);
            object? player = playerField?.GetValue(game);
            if (world == null || player == null || positionField?.GetValue(player) is not Vector3 pos ||
                !float.IsFinite(pos.X) || !float.IsFinite(pos.Y) || !float.IsFinite(pos.Z))
            { snapshot = wideSnapshot = NotReady; return; }
            UpdatePeer(game, world, pos);
            ReviewEdit(world, pos);
            int x = (int)Math.Floor(pos.X), y = (int)Math.Floor(pos.Y) - 1, z = (int)Math.Floor(pos.Z);
            object[] args = { x, y, z };
            bool loaded = isLoaded?.Invoke(world, args) is true;
            byte? block = loaded ? (byte?)getBlock!.Invoke(world, args) : null;
            int? tileId = ReadPaletteEntry(tileTypeField, block);
            int? dropId = ReadPaletteEntry(dropField, block);
            snapshot = JsonSerializer.Serialize(new { v = 1, ready = true, x = pos.X, y = pos.Y, z = pos.Z,
                sampleX = x, sampleY = y, sampleZ = z, loaded, block, tileId, dropId, peerState, editState, editDirtId = setBlock != null ? (int?)dirtId : null,
                region = ReadRegion(world, x - 3, y - 2, z - 3, 7) });
            if (wideRequested && (ticks % 30 == 0 || wideSnapshot == NotReady))
                wideSnapshot = JsonSerializer.Serialize(new { v = 1, ready = true, x = pos.X, y = pos.Y, z = pos.Z,
                    sampleX = x, sampleY = y, sampleZ = z, loaded, block, tileId, dropId, peerState, editState, editDirtId = setBlock != null ? (int?)dirtId : null,
                    region = ReadRegion(world, x - 7, y - 6, z - 7, 15) });
        }
        catch { wideSnapshot = NotReady; snapshot = "{\"v\":1,\"ready\":false,\"error\":\"capture_failed\"}"; }
    }

    private void EditNotice(string message)
    {
        Main.NewText(message);
        Mod.Logger.Info(message);
    }

    // No terrain writes occur on the socket thread. F9 is the explicit local approval.
    private string QueueBreak(int x, int y, int z, byte expected)
    {
        lock (editLock)
        {
            if (setBlock == null) return "unsupported";
            if (expected != dirtId || Math.Abs((long)x) > 10000000 || Math.Abs((long)y) > 10000000 || Math.Abs((long)z) > 10000000)
                return "rejected";
            if (pendingEdit != null) return "busy";
            Peer? recent = peer;
            if (recent == null || Environment.TickCount64 - recent.Received > 3000 ||
                Vector3.DistanceSquared(recent.Position, new Vector3(x + .5f, y + .5f, z + .5f)) > 64)
                return "rejected";
            pendingEdit = new PendingEdit(x, y, z, expected, Environment.TickCount64);
            editState = "queued";
            return "queued";
        }
    }

    private bool SafeDirt(object world, Vector3 local, PendingEdit edit)
    {
        if (!float.IsFinite(local.X) || !float.IsFinite(local.Y) || !float.IsFinite(local.Z)) return false;
        var at = new Vector3(edit.X + .5f, edit.Y + .5f, edit.Z + .5f);
        float dx = at.X - local.X, dz = at.Z - local.Z;
        if (Vector3.DistanceSquared(local, at) > 144 || dx * dx + dz * dz < 2.25f) return false;
        object[] args = { edit.X, edit.Y, edit.Z };
        object[] above = { edit.X, edit.Y + 1, edit.Z };
        return isLoaded?.Invoke(world, args) is true &&
            getBlock?.Invoke(world, args) is byte current && current == edit.Expected && current == dirtId &&
            objectAt?.Invoke(world, args) is false && objectAt?.Invoke(world, above) is false &&
            holdsUpChest?.Invoke(world, args) is false &&
            getExtra?.Invoke(world, args) is ushort extra && extra == 0 &&
            liquidLevel?.Invoke(world, args) is int liquid && liquid == 0;
    }

    private void ReviewEdit(object world, Vector3 local)
    {
        lock (editLock)
        {
            PendingEdit? edit = pendingEdit;
            if (edit == null) return;
            if (Environment.TickCount64 - edit.Received > 15000)
            { pendingEdit = null; editState = "expired"; return; }
            if (editState != "queued") return;
            try
            {
                if (!SafeDirt(world, local, edit))
                { pendingEdit = null; editState = "rejected"; EditNotice("TerraBridge: test break rejected; choose plain dirt nearby, not under you."); return; }
                editState = "confirm_f9";
                EditNotice($"TerraBridge: remove ONE dirt block at {edit.X},{edit.Y},{edit.Z}? F9 within 15s confirms. Disposable worlds only.");
            }
            catch { pendingEdit = null; editState = "failed"; }
        }
    }

    private void ConfirmEdit()
    {
        lock (editLock)
        {
            PendingEdit? edit = pendingEdit;
            if (edit == null || editState != "confirm_f9") return;
            pendingEdit = null; // consume before attempting, never replay a confirmed request
            try
            {
                if (Environment.TickCount64 - edit.Received > 15000)
                { editState = "expired"; return; }
                object? game = gameProperty?.GetValue(null);
                object? world = game == null ? null : worldField?.GetValue(game);
                object? player = game == null ? null : playerField?.GetValue(game);
                if (activeProperty?.GetValue(null) is not true || world == null || player == null ||
                    positionField?.GetValue(player) is not Vector3 local || !SafeDirt(world, local, edit))
                { editState = "rejected"; EditNotice("TerraBridge: test break no longer valid."); return; }
                object[] args = { edit.X, edit.Y, edit.Z, airId };
                bool changed = setBlock?.Invoke(world, args) is true;
                editState = changed && getBlock?.Invoke(world, new object[] { edit.X, edit.Y, edit.Z }) is byte actual && actual == airId
                    ? "applied" : "failed";
                EditNotice("TerraBridge: test break " + editState + ".");
            }
            catch { editState = "failed"; EditNotice("TerraBridge: test break failed."); }
        }
    }

    private void UpdatePeer(object game, object world, Vector3 local)
    {
        Peer? current = peer;
        if (current == null || Environment.TickCount64 - current.Received > 2000)
        { peerState = "waiting"; return; }
        if (marker == null) { peerState = "unsupported"; return; }
        Vector3 at = current.Position;
        if (Vector3.DistanceSquared(at, local) > 64 * 64) { peerState = "outside_range"; return; }
        try
        {
            if (isLoaded?.Invoke(world, new object[] { (int)Math.Floor(at.X), (int)Math.Floor(at.Y), (int)Math.Floor(at.Z) }) is not true)
            { peerState = "unloaded"; return; }
            peerState = marker.Emit(game, at) ? "emitting" : "failed";
        }
        catch { peerState = "failed"; }
    }

    // Bounded 7 or 15 cell cube, sampled on the game thread; unloaded cells remain unknown.
    private object? ReadRegion(object world, int ox, int oy, int oz, int size)
    {
        try
        {
            var loadedAt = (Func<int, int, int, bool>)isLoaded!.CreateDelegate(typeof(Func<int, int, int, bool>), world);
            var blockAt = (Func<int, int, int, byte>)getBlock!.CreateDelegate(typeof(Func<int, int, int, byte>), world);
            var solid = solidField?.GetValue(null) as bool[];
            byte[] ids = new byte[size * size * size], flags = new byte[ids.Length];
            int i = 0;
            for (int dy = 0; dy < size; dy++)
                for (int dz = 0; dz < size; dz++)
                    for (int dx = 0; dx < size; dx++, i++)
                    {
                        if (!loadedAt(ox + dx, oy + dy, oz + dz)) continue;
                        byte id = blockAt(ox + dx, oy + dy, oz + dz);
                        ids[i] = id;
                        flags[i] = solid != null && id < solid.Length
                            ? (byte)(solid[id] ? 2 : 1) : (byte)3;
                    }
            return new { ox, oy, oz, size, ids, flags };
        }
        catch { return null; }
    }

    // The published runtime palette is optional; never assume a missing ID means air.
    private static int? ReadPaletteEntry(FieldInfo? field, byte? index)
    {
        if (index == null || field == null) return null;
        try
        {
            return field.GetValue(null) is int[] values && index.Value < values.Length
                ? values[index.Value] : null;
        }
        catch { return null; }
    }

    private async Task Serve(TcpListener local, CancellationToken token)
    {
        while (!token.IsCancellationRequested)
        {
            try
            {
                using var client = await local.AcceptTcpClientAsync(token);
                using var stream = client.GetStream();
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(token);
                timeout.CancelAfter(1000);
                // Legacy clients send nothing. A single W byte requests the larger sample.
                for (int i = 0; i < 10 && client.Available == 0; i++) await Task.Delay(10, timeout.Token);
                bool wide = false;
                if (client.Available > 0)
                {
                    byte[] request = new byte[1];
                    if (await stream.ReadAsync(request.AsMemory(), timeout.Token) == 1)
                    {
                        wide = request[0] == (byte)'W' || request[0] == (byte)'P';
                        if (request[0] == (byte)'B')
                        {
                            byte[] payload = new byte[13];
                            await stream.ReadExactlyAsync(payload.AsMemory(), timeout.Token);
                            string result = token.IsCancellationRequested ? "rejected" :
                                QueueBreak(BinaryPrimitives.ReadInt32BigEndian(payload.AsSpan(0, 4)),
                                    BinaryPrimitives.ReadInt32BigEndian(payload.AsSpan(4, 4)),
                                    BinaryPrimitives.ReadInt32BigEndian(payload.AsSpan(8, 4)), payload[12]);
                            await stream.WriteAsync(Encoding.UTF8.GetBytes(JsonSerializer.Serialize(new { v = 1, edit = result }) + "\n"), timeout.Token);
                            continue;
                        }
                        if (request[0] == (byte)'P')
                        {
                            byte[] payload = new byte[24];
                            await stream.ReadExactlyAsync(payload.AsMemory(), timeout.Token);
                            double x = BitConverter.Int64BitsToDouble(BinaryPrimitives.ReadInt64BigEndian(payload.AsSpan(0, 8)));
                            double y = BitConverter.Int64BitsToDouble(BinaryPrimitives.ReadInt64BigEndian(payload.AsSpan(8, 8)));
                            double z = BitConverter.Int64BitsToDouble(BinaryPrimitives.ReadInt64BigEndian(payload.AsSpan(16, 8)));
                            if (double.IsFinite(x) && double.IsFinite(y) && double.IsFinite(z) &&
                                Math.Abs(x) <= 1e7 && Math.Abs(y) <= 1e7 && Math.Abs(z) <= 1e7 && !token.IsCancellationRequested)
                                peer = new Peer(new Vector3((float)x, (float)y, (float)z), Environment.TickCount64);
                        }
                        if (wide) wideRequested = true;
                    }
                }
                byte[] bytes = Encoding.UTF8.GetBytes((wide ? wideSnapshot : snapshot) + "\n");
                await stream.WriteAsync(bytes, timeout.Token);
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { break; }
            catch (ObjectDisposedException) { break; }
            catch (SocketException) when (token.IsCancellationRequested) { break; }
            catch (Exception) { if (token.IsCancellationRequested) break; await Task.Delay(100); }
        }
    }

    public void StopBridge()
    {
        cancellation?.Cancel();
        listener?.Stop();
        cancellation?.Dispose();
        cancellation = null;
        listener = null;
        snapshot = wideSnapshot = NotReady;
        wideRequested = false;
        peer = null;
        marker = null;
        peerState = "waiting";
        lock (editLock) { pendingEdit = null; editState = "idle"; }
        setBlock = null;
        ticks = 0;
    }

    public override void OnWorldUnload() => StopBridge();
    public override void Unload() => StopBridge();
}
