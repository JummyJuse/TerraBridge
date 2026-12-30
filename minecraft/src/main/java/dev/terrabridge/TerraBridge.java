package dev.terrabridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.core.registries.BuiltInRegistries;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

@Mod("terrabridge")
public final class TerraBridge {
    private final AtomicBoolean busy = new AtomicBoolean();
    private final StrictMode strict = new StrictMode();
    private final LiveMirror mirror = new LiveMirror();
    public TerraBridge() {
        NeoForge.EVENT_BUS.addListener(this::register);
        strict.register();
        mirror.register();
    }
    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("terrabridge")
            .requires(source -> source.hasPermission(2))
            .then(Commands.literal("status").executes(ctx -> request(ctx.getSource(), "status")))
            .then(Commands.literal("scan").executes(ctx -> request(ctx.getSource(), "scan")))
            .then(Commands.literal("preview").executes(ctx -> request(ctx.getSource(), "preview")))
            .then(strict.commands())
            .then(mirror.commands())
            .then(Commands.literal("registry").then(Commands.argument("term", StringArgumentType.greedyString())
                .executes(ctx -> registry(ctx.getSource(), StringArgumentType.getString(ctx, "term"))))));
    }
    private int registry(CommandSourceStack source, String query) {
        String term = query.strip().toLowerCase(Locale.ROOT);
        if (term.isEmpty()) return 0;
        List<String> matches = Stream.of(
            BuiltInRegistries.BLOCK.keySet().stream().map(id -> "block " + id),
            BuiltInRegistries.ITEM.keySet().stream().map(id -> "item " + id),
            BuiltInRegistries.ENTITY_TYPE.keySet().stream().map(id -> "entity " + id))
            .flatMap(s -> s)
            .filter(id -> id.contains(term))
            .sorted().limit(25).toList();
        source.sendSuccess(() -> Component.literal("Registry matches (up to 25): " + matches.size()), false);
        for (String match : matches)
            source.sendSuccess(() -> Component.literal(match), false);
        return matches.size();
    }

    private static String optionalId(JsonObject data, String name) {
        return data.has(name) && !data.get(name).isJsonNull() ? data.get(name).getAsString() : "unknown";
    }

    private int request(CommandSourceStack source, String mode) {
        if (!busy.compareAndSet(false, true)) {
            source.sendFailure(Component.literal("TerraBridge: request already running"));
            return 0;
        }
        CompletableFuture.runAsync(() -> {
            String message;
            RegionSnapshot preview = null;
            try {
                JsonObject data = JsonParser.parseString(SnapshotClient.read()).getAsJsonObject();
                if (data.get("v").getAsInt() != 1) throw new IllegalArgumentException("Protocol version mismatch");
                if (!data.get("ready").getAsBoolean()) {
                    message = "TerraBridge: not ready (" + data.get("error").getAsString() + ")";
                } else if (!mode.equals("status")) {
                    if (!data.has("region") || data.get("region").isJsonNull()) {
                        message = "No terrain sample. Update Terraria adapter, press F8, try again.";
                    } else {
                        RegionSnapshot region = RegionSnapshot.parse(data.getAsJsonObject("region"));
                        message = region.summary();
                        if (mode.equals("preview")) preview = region;
                    }
                } else {
                    message = String.format(java.util.Locale.ROOT,
                        "TerraVoxel XYZ %.2f, %.2f, %.2f | block [%d,%d,%d] = %s",
                        data.get("x").getAsDouble(), data.get("y").getAsDouble(), data.get("z").getAsDouble(),
                        data.get("sampleX").getAsInt(), data.get("sampleY").getAsInt(), data.get("sampleZ").getAsInt(),
                        data.get("loaded").getAsBoolean() ? data.get("block").getAsInt() : "unloaded");
                    message += " | Terraria tile=" + optionalId(data, "tileId") + ", drop=" + optionalId(data, "dropId");
                }
            } catch (Exception e) {
                message = "TerraBridge: unable to read local snapshot (" + e.getClass().getSimpleName() + "). Start the Terraria bridge first.";
            } finally {
                busy.set(false);
            }
            String result = message;
            RegionSnapshot render = preview;
            source.getServer().execute(() -> {
                source.sendSuccess(() -> Component.literal(result), false);
                if (render != null) {
                    render.preview(source);
                    source.sendSuccess(() -> Component.literal("White particles: solid cells, flame: sample center. Look east and up."), false);
                }
            });
        });
        return 1;
    }
}
