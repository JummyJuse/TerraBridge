package dev.terrabridge;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
    public TerraBridge() {
        NeoForge.EVENT_BUS.addListener(this::register);
    }
    private void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("terrabridge")
            .requires(source -> source.hasPermission(2))
            .then(Commands.literal("status").executes(ctx -> status(ctx.getSource()))));
    }
    private int status(CommandSourceStack source) {
        if (!busy.compareAndSet(false, true)) {
            source.sendFailure(Component.literal("TerraBridge: request already running"));
            return 0;
        }
        CompletableFuture.runAsync(() -> {
            String message;
            try {
                JsonObject data = JsonParser.parseString(SnapshotClient.read()).getAsJsonObject();
                if (data.get("v").getAsInt() != 1) throw new IllegalArgumentException("Protocol version mismatch");
                if (!data.get("ready").getAsBoolean()) {
                    message = "TerraBridge: not ready (" + data.get("error").getAsString() + ")";
                } else {
                    message = String.format(java.util.Locale.ROOT,
                        "TerraVoxel XYZ %.2f, %.2f, %.2f | block [%d,%d,%d] = %s",
                        data.get("x").getAsDouble(), data.get("y").getAsDouble(), data.get("z").getAsDouble(),
                        data.get("sampleX").getAsInt(), data.get("sampleY").getAsInt(), data.get("sampleZ").getAsInt(),
                        data.get("loaded").getAsBoolean() ? data.get("block").getAsInt() : "unloaded");
                }
            } catch (Exception e) {
                message = "TerraBridge: unable to read local snapshot (" + e.getClass().getSimpleName() + "). Start the Terraria bridge first.";
            } finally {
                busy.set(false);
            }
            String result = message;
            source.getServer().execute(() -> source.sendSuccess(() -> Component.literal(result), false));
        });
        return 1;
    }
}
