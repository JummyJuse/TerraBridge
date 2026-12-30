package dev.terrabridge;

import com.google.gson.JsonParser;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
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

    private static final class Session {
        final ServerLevel level;
        final BlockPos origin;
        final CommandSourceStack owner;
        final Map<BlockPos, BlockState> placed = new HashMap<>();
        final Set<BlockPos> visited = new HashSet<>();
        final boolean aligned;
        RegionSnapshot first;
        CompletableFuture<RegionSnapshot> pending;
        int ticks, failures;
        Session(CommandSourceStack s, BlockPos p, boolean aligned) { owner = s; level = s.getLevel(); origin = p; this.aligned = aligned; }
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
            .then(Commands.literal("start").executes(c -> start(c.getSource(), false)))
            .then(Commands.literal("aligned").executes(c -> start(c.getSource(), true)))
            .then(Commands.literal("stop").executes(c -> {
                if (session == null) { c.getSource().sendFailure(Component.literal("No live mirror")); return 0; }
                clear("Mirror stopped");
                return 1;
            }))
            .then(Commands.literal("status").executes(c -> {
                String status = session == null ? "Mirror off" : "Mirror " + (session.aligned ? "aligned" : "follow") + "; solid cells: " + session.placed.size() + ", visited: " + session.visited.size();
                c.getSource().sendSuccess(() -> Component.literal(status), false);
                return 1;
            }));
    }

    private boolean available(ServerLevel level, BlockPos p) {
        return !level.isOutsideBuildHeight(p) && level.hasChunkAt(p);
    }

    private int start(CommandSourceStack source, boolean aligned) {
        if (session != null) { source.sendFailure(Component.literal("Stop the current mirror first")); return 0; }
        if (source.getEntity() == null || !source.getServer().isSingleplayer()) {
            source.sendFailure(Component.literal("Use a disposable single-player world for this test")); return 0;
        }
        BlockPos p = BlockPos.containing(source.getPosition()).offset(5, 3, -3);
        Session next = new Session(source, p, aligned);
        for (int y = 0; y < SIDE; y++) for (int z = 0; z < SIDE; z++) for (int x = 0; x < SIDE; x++) {
            BlockPos at = p.offset(x, y, z);
            if (!available(next.level, at) || !next.level.getBlockState(at).equals(AIR)) {
                source.sendFailure(Component.literal("Mirror area must be loaded and completely empty. Move to open sky, then retry."));
                return 0;
            }
        }
        session = next;
        source.sendSuccess(() -> Component.literal((aligned ? "Aligned mirror started" : "Live mirror started") + ", look east and up. Stop before leaving the world."), false);
        return 1;
    }

    private static RegionSnapshot fetch() {
        try {
            var data = JsonParser.parseString(SnapshotClient.read()).getAsJsonObject();
            if (data.get("v").getAsInt() != 1 || !data.get("ready").getAsBoolean()
                || !data.has("region") || data.get("region").isJsonNull()) return null;
            return RegionSnapshot.parse(data.getAsJsonObject("region"));
        } catch (Exception e) { return null; }
    }

    private void tick(ServerTickEvent.Post event) {
        Session s = session;
        if (s == null || s.level.getServer() != event.getServer()) return;
        if (s.pending != null && s.pending.isDone()) {
            RegionSnapshot region = s.pending.getNow(null);
            s.pending = null;
            if (region != null) {
                s.failures = 0;
                if (!(s.aligned ? applyAligned(s, region) : apply(s, region))) { clear("Mirror stopped: area changed, unloaded, or test bounds reached"); return; }
            } else if (++s.failures >= 5) { clear("Mirror stopped: Terraria connection lost"); return; }
        }
        if (++s.ticks % 10 == 0 && s.pending == null) s.pending = CompletableFuture.supplyAsync(LiveMirror::fetch);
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

    private boolean applyAligned(Session s, RegionSnapshot data) {
        if (s.first == null) s.first = data;
        // Lock one translation for this session. Long differences protect against integer wraparound.
        long dx = (long)data.originX() - s.first.originX();
        long dy = (long)data.originY() - s.first.originY();
        long dz = (long)data.originZ() - s.first.originZ();
        if (Math.abs(dx) > MAX_OFFSET || Math.abs(dy) > MAX_OFFSET || Math.abs(dz) > MAX_OFFSET) return false;
        BlockPos sample = s.origin.offset((int)dx, (int)dy, (int)dz);

        // Keep past known cells; never treat unloaded cells as air. Only edit previously empty space.
        Map<BlockPos, BlockState> desired = new HashMap<>();
        int newCells = 0;
        for (int y = 0; y < SIDE; y++) for (int z = 0; z < SIDE; z++) for (int x = 0; x < SIDE; x++) {
            if (!data.knownAt(x,y,z)) continue;
            BlockPos p = sample.offset(x,y,z);
            if (!available(s.level,p) || !s.level.getBlockState(p).equals(s.placed.getOrDefault(p,AIR))) return false;
            if (!s.visited.contains(p)) newCells++;
            desired.put(p, data.solidAt(x,y,z) ? COLORS[data.rawIdAt(x,y,z) % COLORS.length] : AIR);
        }
        if (s.visited.size() + newCells > MAX_VISITED) return false;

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
        }
        // The center is the sampled player's cell, not yet their precise rendered model.
        s.level.sendParticles(ParticleTypes.FLAME,sample.getX()+3.5,sample.getY()+3.5,sample.getZ()+3.5,4,0.1,0.1,0.1,0);
        return true;
    }

    private void clear(String reason) {
        Session s = session;
        session = null;
        if (s == null) return;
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
        if (s != null && event.getLevel() == s.level && s.inside(event.getPos())) event.setCanceled(true);
    }
    private void protectPlace(BlockEvent.EntityPlaceEvent event) {
        Session s = session;
        if (s == null || event.getLevel() != s.level) return;
        if (s.inside(event.getPos()) || (event instanceof BlockEvent.EntityMultiPlaceEvent multi &&
                multi.getReplacedBlockSnapshots().stream().anyMatch(b -> s.inside(b.getPos())))) event.setCanceled(true);
    }
}
