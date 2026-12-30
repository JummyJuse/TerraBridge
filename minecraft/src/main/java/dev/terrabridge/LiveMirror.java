package dev.terrabridge;

import com.google.gson.JsonParser;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

final class LiveMirror {
    private static final int SIDE = 7, MAX_VISITED = 8192, MAX_OFFSET = 24;
    private static final BlockState SOLID = Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState();
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private static final BlockState[] COLORS = { Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState(), Blocks.GRAY_CONCRETE.defaultBlockState(), Blocks.BROWN_CONCRETE.defaultBlockState(), Blocks.GREEN_CONCRETE.defaultBlockState(), Blocks.BLUE_CONCRETE.defaultBlockState(), Blocks.YELLOW_CONCRETE.defaultBlockState(), Blocks.RED_CONCRETE.defaultBlockState(), Blocks.WHITE_CONCRETE.defaultBlockState() };
    private Session session;
    private record Frame(RegionSnapshot region, double x, double y, double z, String peerState, String editState, int dirtId) {}

    private static final class Session {
        final ServerLevel level;
        final BlockPos origin;
        final CommandSourceStack owner;
        final Map<BlockPos, BlockState> placed = new HashMap<>();
        final Map<BlockPos, Integer> rawIds = new HashMap<>();
        final Set<BlockPos> visited = new HashSet<>();
        final boolean aligned, wide, avatarMode, linked, editMode;
        boolean received;
        String editState = "idle";
        int dirtId = -1;
        CompletableFuture<String> editPending;
        String peerState = "waiting";
        RemoteAvatar avatar;
        final int side;
        RegionSnapshot first;
        CompletableFuture<Frame> pending;
        int ticks, failures;
        Session(CommandSourceStack s, BlockPos p, boolean aligned, boolean wide, boolean avatarMode, boolean linked, boolean editMode) { owner = s; level = s.getLevel(); origin = p; this.aligned = aligned; this.wide = wide; this.avatarMode = avatarMode; this.linked = linked; this.editMode = editMode; side = wide ? 15 : SIDE; }
        boolean inside(BlockPos p) {
            if (aligned) return visited.contains(p);
            int x = p.getX() - origin.getX(), y = p.getY() - origin.getY(), z = p.getZ() - origin.getZ();
            return x >= 0 && x < SIDE && y >= 0 && y < SIDE && z >= 0 && z < SIDE;
        }
    }

    void register() {
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::shutdown);
        NeoForge.EVENT_BUS.addListener(this::protectBreak);
        NeoForge.EVENT_BUS.addListener(this::protectPlace);
    }

    LiteralArgumentBuilder<CommandSourceStack> commands() {
        return Commands.literal("mirror").requires(s -> s.hasPermission(2))
            .then(Commands.literal("start").executes(c -> start(c.getSource(), false, false, false, false, false)))
            .then(Commands.literal("aligned").executes(c -> start(c.getSource(), true, false, false, false, false)))
            .then(Commands.literal("wide").executes(c -> start(c.getSource(), true, true, false, false, false)))
            .then(Commands.literal("avatar").executes(c -> start(c.getSource(), true, true, true, false, false)))
            .then(Commands.literal("linked").executes(c -> start(c.getSource(), true, true, true, true, false)))
            .then(Commands.literal("edit").executes(c -> start(c.getSource(), true, true, true, true, true)))
            .then(Commands.literal("stop").executes(c -> {
                if (session == null) { c.getSource().sendFailure(Component.literal("No live mirror")); return 0; }
                clear("Mirror stopped");
                return 1;
            }))
            .then(Commands.literal("status").executes(c -> {
                String status = session == null ? "Mirror off" : "Mirror " + (session.editMode ? "edit" : session.linked ? "linked" : session.avatarMode ? "avatar" : session.wide ? "wide" : session.aligned ? "aligned" : "follow") + "; solid cells: " + session.placed.size() + ", visited: " + session.visited.size() + (session.linked ? "; Terraria peer: " + session.peerState : "") + (session.editMode ? "; edit: " + session.editState : "") + (!session.received ? "; waiting for first usable sample" : "");
                c.getSource().sendSuccess(() -> Component.literal(status), false);
                return 1;
            }));
    }

    private boolean available(ServerLevel level, BlockPos p) {
        return !level.isOutsideBuildHeight(p) && level.hasChunkAt(p);
    }

    private int start(CommandSourceStack source, boolean aligned, boolean wide, boolean avatarMode, boolean linked, boolean editMode) {
        if (session != null) { source.sendFailure(Component.literal("Stop the current mirror first")); return 0; }
        if (!(source.getEntity() instanceof ServerPlayer) || !source.getServer().isSingleplayer()) {
            source.sendFailure(Component.literal("Use a disposable single-player world for this test")); return 0;
        }
        int side = wide ? 15 : SIDE;
        BlockPos p = BlockPos.containing(source.getPosition()).offset(5, 3, -side / 2);
        Session next = new Session(source, p, aligned, wide, avatarMode, linked, editMode);
        for (int y = 0; y < side; y++) for (int z = 0; z < side; z++) for (int x = 0; x < side; x++) {
            BlockPos at = p.offset(x, y, z);
            if (!available(next.level, at) || !next.level.getBlockState(at).equals(AIR)) {
                source.sendFailure(Component.literal("Mirror area must be loaded and completely empty. Move to open sky, then retry."));
                return 0;
            }
        }
        session = next;
        source.sendSuccess(() -> Component.literal((editMode ? "Edit test started (dirt only; confirm in Terraria with F9)" : linked ? "Linked mirror started" : avatarMode ? "Avatar mirror started" : wide ? "Wide mirror started" : aligned ? "Aligned mirror started" : "Live mirror started") + ", look east and up. Stop before leaving the world."), false);
        return 1;
    }

    private static Frame fetch(boolean wide, double[] peer) {
        try {
            var data = JsonParser.parseString(peer != null ? SnapshotClient.readLinked(peer) : wide ? SnapshotClient.readWide() : SnapshotClient.read()).getAsJsonObject();
            if (data.get("v").getAsInt() != 1 || !data.get("ready").getAsBoolean()
                || !data.has("region") || data.get("region").isJsonNull()) return null;
            var region = RegionSnapshot.parse(data.getAsJsonObject("region"));
            double x = data.get("x").getAsDouble(), y = data.get("y").getAsDouble(), z = data.get("z").getAsDouble();
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return null;
            if (Math.abs(x - region.originX()) > region.size() || Math.abs(y - region.originY()) > region.size() || Math.abs(z - region.originZ()) > region.size()) return null;
            String peerState = data.has("peerState") && !data.get("peerState").isJsonNull() ? data.get("peerState").getAsString() : "unsupported";
            if (!Set.of("waiting", "emitting", "outside_range", "unloaded", "unsupported", "failed").contains(peerState)) peerState = "unsupported";
            String editState = data.has("editState") && !data.get("editState").isJsonNull() ? data.get("editState").getAsString() : "unsupported";
            if (!Set.of("idle", "queued", "confirm_f9", "applied", "rejected", "expired", "failed", "unsupported").contains(editState)) editState = "unsupported";
            int dirtId = data.has("editDirtId") && !data.get("editDirtId").isJsonNull() ? data.get("editDirtId").getAsInt() : -1;
            return new Frame(region, x, y, z, peerState, editState, dirtId >= 0 && dirtId <= 255 ? dirtId : -1);
        } catch (Exception e) { return null; }
    }

    private void tick(ServerTickEvent.Post event) {
        Session s = session;
        if (s == null || s.level.getServer() != event.getServer()) return;
        if (!(s.owner.getEntity() instanceof ServerPlayer owner) || owner.level() != s.level ||
            event.getServer().getPlayerList().getPlayer(owner.getUUID()) != owner) {
            clear("Mirror stopped: player left or changed dimension"); return;
        }
        if (s.editPending != null && s.editPending.isDone()) {
            String reply = s.editPending.getNow("request_failed");
            s.editPending = null;
            s.owner.sendSuccess(() -> Component.literal("Edit request: " + reply + ("queued".equals(reply) ? "; check Terraria, then F9 to confirm one dirt removal." : "")), false);
        }
        if (s.pending != null && s.pending.isDone()) {
            Frame frame = s.pending.getNow(null);
            s.pending = null;
            if (frame != null) {
                RegionSnapshot region = frame.region();
                if (region.size() != s.side) { clear("Mirror stopped: region size mismatch, update both mods"); return; }
                s.failures = 0;
                s.peerState = frame.peerState();
                s.editState = frame.editState();
                s.dirtId = frame.dirtId();
                if (s.received || hasKnownCells(region)) {
                    s.received = true;
                    if (!(s.aligned ? applyAligned(s, frame) : apply(s, region))) { clear("Mirror stopped: area changed, unloaded, or test bounds reached"); return; }
                }
            } else if (++s.failures >= (s.received ? 5 : 30)) { clear("Mirror stopped: Terraria connection not ready; check F8 and loaded terrain"); return; }
        }
        if (s.avatar != null) {
            if (!available(s.level, BlockPos.containing(s.avatar.position()))) {
                clear("Mirror stopped: avatar area unloaded"); return;
            }
            s.avatar.tick();
        }
        if (++s.ticks % 10 == 0 && s.pending == null) {
            // Invert the same fixed terrain offset; read owner coordinates only on the server thread.
            final double[] peer = s.linked && s.first != null ? new double[] {
                owner.getX() - s.origin.getX() + s.first.originX(),
                owner.getY() - s.origin.getY() + s.first.originY(),
                owner.getZ() - s.origin.getZ() + s.first.originZ()
            } : null;
            s.pending = CompletableFuture.supplyAsync(() -> fetch(s.wide, peer));
        }
    }

    private static boolean hasKnownCells(RegionSnapshot data) {
        for (int y=0; y<data.size(); y++) for (int z=0; z<data.size(); z++) for (int x=0; x<data.size(); x++)
            if (data.knownAt(x,y,z)) return true;
        return false;
    }

    private boolean apply(Session s, RegionSnapshot data) {
        // Validate the entire window before modifying it. Never overwrite anyone else's blocks.
        for (int y = 0; y < SIDE; y++) for (int z = 0; z < SIDE; z++) for (int x = 0; x < SIDE; x++) {
            BlockPos p = s.origin.offset(x, y, z);
            if (!available(s.level, p)) return false;
            var expected = s.placed.getOrDefault(p, AIR);
            if (!s.level.getBlockState(p).equals(expected)) return false;
        }
        for (int y = 0; y < SIDE; y++) for (int z = 0; z < SIDE; z++) for (int x = 0; x < SIDE; x++) {
            BlockPos p = s.origin.offset(x, y, z);
            boolean wanted = data.solidAt(x, y, z), had = s.placed.containsKey(p);
            if (wanted == had) continue;
            if (!s.level.setBlock(p, wanted ? SOLID : AIR, Block.UPDATE_CLIENTS)) return false;
            if (wanted) s.placed.put(p, SOLID); else s.placed.remove(p);
        }
        return true;
    }

    private boolean applyAligned(Session s, Frame frame) {
        RegionSnapshot data = frame.region();
        int side = data.size(), maxOffset = s.wide ? 48 : MAX_OFFSET, maxVisited = s.wide ? 32768 : MAX_VISITED;
        if (s.first == null) s.first = data;
        // Lock one translation for this session. Long differences protect against integer wraparound.
        long dx = (long)data.originX() - s.first.originX();
        long dy = (long)data.originY() - s.first.originY();
        long dz = (long)data.originZ() - s.first.originZ();
        if (Math.abs(dx) > maxOffset || Math.abs(dy) > maxOffset || Math.abs(dz) > maxOffset) return false;
        BlockPos sample = s.origin.offset((int)dx, (int)dy, (int)dz);

        // Keep past known cells; never treat unloaded cells as air. Only edit previously empty space.
        Map<BlockPos, BlockState> desired = new HashMap<>();
        int newCells = 0;
        for (int y = 0; y < side; y++) for (int z = 0; z < side; z++) for (int x = 0; x < side; x++) {
            if (!data.knownAt(x,y,z)) continue;
            BlockPos p = sample.offset(x,y,z);
            if (!available(s.level,p) || !s.level.getBlockState(p).equals(s.placed.getOrDefault(p,AIR))) return false;
            if (!s.visited.contains(p)) newCells++;
            desired.put(p, data.solidAt(x,y,z) ? (s.editMode && data.rawIdAt(x,y,z) == s.dirtId ? Blocks.ORANGE_CONCRETE.defaultBlockState() : COLORS[data.rawIdAt(x,y,z) % COLORS.length]) : AIR);
        }
        if (s.visited.size() + newCells > maxVisited) return false;

        // Abort on changes to old owned cells too; an external edit is never repaired over.
        for (var e : s.placed.entrySet())
            if (!available(s.level,e.getKey()) || !s.level.getBlockState(e.getKey()).equals(e.getValue())) return false;

        for (var e : desired.entrySet()) {
            BlockPos p = e.getKey();
            BlockState next = e.getValue(), prev = s.placed.getOrDefault(p,AIR);
            if (!next.equals(prev)) {
                if (!s.level.setBlock(p,next,Block.UPDATE_CLIENTS)) return false;
                if (next.equals(AIR)) s.placed.remove(p); else s.placed.put(p,next);
            }
            s.visited.add(p);
            if (s.editMode) s.rawIds.put(p, data.rawIdAt(p.getX()-sample.getX(), p.getY()-sample.getY(), p.getZ()-sample.getZ()));
        }
        // Transform fractional player position using the same fixed offset as terrain.
        double px = s.origin.getX() + frame.x() - s.first.originX();
        double py = s.origin.getY() + frame.y() - s.first.originY();
        double pz = s.origin.getZ() + frame.z() - s.first.originZ();
        if (s.avatarMode) {
            var point = new net.minecraft.world.phys.Vec3(px, py, pz);
            if (!available(s.level, BlockPos.containing(point))) return false;
            if (s.avatar == null) s.avatar = new RemoteAvatar((ServerPlayer)s.owner.getEntity(), point);
            else s.avatar.target(point);
        } else s.level.sendParticles(ParticleTypes.FLAME, px, py, pz, 1, 0, 0, 0, 0);
        return true;
    }

    private void clear(String reason) {
        Session s = session;
        session = null;
        if (s == null) return;
        if (s.avatar != null) s.avatar.close();
        int left = 0;
        for (var e : s.placed.entrySet()) {
            BlockPos p = e.getKey();
            if (available(s.level, p) && s.level.getBlockState(p).equals(e.getValue())) {
                if (!s.level.setBlock(p, AIR, Block.UPDATE_CLIENTS)) left++;
            } else if (!available(s.level, p)) left++;
        }
        String message = reason + (left == 0 ? "; cleared temporary cells." : "; " + left + " cells could not be checked/cleared.");
        s.owner.sendSuccess(() -> Component.literal(message), false);
    }

    private void shutdown(ServerStoppingEvent event) { clear("Server stopping"); }
    private void protectBreak(BlockEvent.BreakEvent event) {
        Session s = session;
        if (s == null || event.getLevel() != s.level || !s.inside(event.getPos())) return;
        event.setCanceled(true);
        if (!s.editMode || s.first == null || event.getPlayer() != s.owner.getEntity()) return;
        BlockPos p = event.getPos();
        Integer raw = s.rawIds.get(p);
        if (raw == null || !s.placed.containsKey(p) || s.editPending != null) return;
        if (raw != s.dirtId) { s.owner.sendFailure(Component.literal("Only orange dirt placeholders are eligible for this test.")); return; }
        int x = s.first.originX() + p.getX() - s.origin.getX();
        int y = s.first.originY() + p.getY() - s.origin.getY();
        int z = s.first.originZ() + p.getZ() - s.origin.getZ();
        s.editPending = CompletableFuture.supplyAsync(() -> {
            try {
                var reply = JsonParser.parseString(SnapshotClient.requestBreak(x,y,z,raw)).getAsJsonObject();
                String status = reply.get("edit").getAsString();
                return Set.of("queued","busy","rejected","unsupported").contains(status) ? status : "request_failed";
            } catch (Exception e) { return "request_failed"; }
        });
    }
    private void protectPlace(BlockEvent.EntityPlaceEvent event) {
        Session s = session;
        if (s == null || event.getLevel() != s.level) return;
        if (s.inside(event.getPos()) || (event instanceof BlockEvent.EntityMultiPlaceEvent multi &&
                multi.getReplacedBlockSnapshots().stream().anyMatch(b -> s.inside(b.getPos())))) event.setCanceled(true);
    }
}
