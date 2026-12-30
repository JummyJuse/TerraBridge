package dev.terrabridge;

import com.google.gson.JsonParser;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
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
import java.util.Map;
import java.util.concurrent.CompletableFuture;

final class LiveMirror {
    private static final int SIDE = 7;
    private static final BlockState SOLID = Blocks.LIGHT_GRAY_CONCRETE.defaultBlockState();
    private static final BlockState AIR = Blocks.AIR.defaultBlockState();
    private Session session;

    private static final class Session {
        final ServerLevel level;
        final BlockPos origin;
        final CommandSourceStack owner;
        final Map<BlockPos, BlockState> placed = new HashMap<>();
        CompletableFuture<RegionSnapshot> pending;
        int ticks, failures;
        Session(CommandSourceStack s, BlockPos p) { owner = s; level = s.getLevel(); origin = p; }
        boolean inside(BlockPos p) {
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
            .then(Commands.literal("start").executes(c -> start(c.getSource())))
            .then(Commands.literal("stop").executes(c -> {
                if (session == null) { c.getSource().sendFailure(Component.literal("No live mirror")); return 0; }
                clear("Mirror stopped");
                return 1;
            }))
            .then(Commands.literal("status").executes(c -> {
                String status = session == null ? "Mirror off" : "Mirror on; temporary cells: " + session.placed.size();
                c.getSource().sendSuccess(() -> Component.literal(status), false);
                return 1;
            }));
    }

    private boolean available(ServerLevel level, BlockPos p) {
        return !level.isOutsideBuildHeight(p) && level.hasChunkAt(p);
    }

    private int start(CommandSourceStack source) {
        if (session != null) { source.sendFailure(Component.literal("Stop the current mirror first")); return 0; }
        if (source.getEntity() == null || !source.getServer().isSingleplayer()) {
            source.sendFailure(Component.literal("Use a disposable single-player world for this test")); return 0;
        }
        BlockPos p = BlockPos.containing(source.getPosition()).offset(5, 3, -3);
        Session next = new Session(source, p);
        for (int y = 0; y < SIDE; y++) for (int z = 0; z < SIDE; z++) for (int x = 0; x < SIDE; x++) {
            BlockPos at = p.offset(x, y, z);
            if (!available(next.level, at) || !next.level.getBlockState(at).equals(AIR)) {
                source.sendFailure(Component.literal("Mirror area must be loaded and completely empty. Move to open sky, then retry."));
                return 0;
            }
        }
        session = next;
        source.sendSuccess(() -> Component.literal("Live mirror started, look east and up. Stop before leaving the world."), false);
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
                if (!apply(s, region)) { clear("Mirror stopped: area changed or unloaded"); return; }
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
