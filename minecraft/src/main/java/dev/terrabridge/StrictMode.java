package dev.terrabridge;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.living.MobSpawnEvent;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

public final class StrictMode {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private record Rules(boolean enabled, Set<String> blocks, Set<String> items, Set<String> entities) {
        Rules {
            blocks = Set.copyOf(blocks);
            items = Set.copyOf(items);
            entities = Set.copyOf(entities);
        }
        static Rules empty() { return new Rules(false, Set.of(), Set.of(), Set.of()); }
        Rules enabled(boolean value) { return new Rules(value, blocks, items, entities); }
        Set<String> entries(String kind) {
            return switch (kind) { case "block" -> blocks; case "item" -> items; case "entity" -> entities; default -> throw new IllegalArgumentException(kind); };
        }
        Rules change(String kind, String id, boolean allow) {
            Set<String> next = new TreeSet<>(entries(kind));
            if (allow) next.add(id); else next.remove(id);
            return switch (kind) {
                case "block" -> new Rules(enabled, next, items, entities);
                case "item" -> new Rules(enabled, blocks, next, entities);
                case "entity" -> new Rules(enabled, blocks, items, next);
                default -> throw new IllegalArgumentException(kind);
            };
        }
    }
    private volatile Rules rules = Rules.empty();
    private Path path;
    private String configProblem;

    public void register() {
        NeoForge.EVENT_BUS.addListener(this::starting);
        NeoForge.EVENT_BUS.addListener(this::stopped);
        NeoForge.EVENT_BUS.addListener(this::place);
        NeoForge.EVENT_BUS.addListener(this::breakBlock);
        NeoForge.EVENT_BUS.addListener(this::rightClickBlock);
        NeoForge.EVENT_BUS.addListener(this::rightClickItem);
        NeoForge.EVENT_BUS.addListener(this::interact);
        NeoForge.EVENT_BUS.addListener(this::interactSpecific);
        NeoForge.EVENT_BUS.addListener(this::attack);
        NeoForge.EVENT_BUS.addListener(this::pickup);
        NeoForge.EVENT_BUS.addListener(this::spawn);
    }

    private void starting(ServerAboutToStartEvent event) {
        path = event.getServer().getWorldPath(LevelResource.ROOT).resolve("terrabridge-strict.json");
        rules = Rules.empty();
        configProblem = null;
        try {
            if (Files.exists(path)) rules = read();
            else save(rules);
        } catch (Exception e) {
            configProblem = "Could not load strict rules; strict is off. Fix the file and reload.";
            LOG.error(configProblem, e);
        }
    }
    private void stopped(ServerStoppedEvent event) {
        rules = Rules.empty();
        path = null;
        configProblem = null;
    }
    private Rules read() throws IOException {
        JsonObject json = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
        if (!json.has("enabled") || !json.get("enabled").isJsonPrimitive() ||
            !json.getAsJsonPrimitive("enabled").isBoolean()) throw new IllegalArgumentException("enabled must be boolean");
        return new Rules(json.get("enabled").getAsBoolean(), entries(json, "blocks"), entries(json, "items"), entries(json, "entities"));
    }
    private static Set<String> entries(JsonObject json, String key) {
        JsonArray array = json.getAsJsonArray(key);
        Set<String> ids = new TreeSet<>();
        for (var element : array) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("invalid " + key);
            String raw = element.getAsString();
            ResourceLocation id = ResourceLocation.tryParse(raw);
            if (id == null || !raw.equals(id.toString())) throw new IllegalArgumentException("invalid registry id " + raw);
            ids.add(raw);
        }
        return ids;
    }
    private void save(Rules next) throws IOException {
        if (path == null) throw new IOException("No active world");
        Files.createDirectories(path.getParent());
        Path tmp = Files.createTempFile(path.getParent(), "terrabridge-", ".tmp");
        try {
            JsonObject json = new JsonObject();
            json.addProperty("enabled", next.enabled());
            json.add("blocks", GSON.toJsonTree(new TreeSet<>(next.blocks())));
            json.add("items", GSON.toJsonTree(new TreeSet<>(next.items())));
            json.add("entities", GSON.toJsonTree(new TreeSet<>(next.entities())));
            Files.writeString(tmp, GSON.toJson(json) + "\n");
            try {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            rules = next;
        } finally { Files.deleteIfExists(tmp); }
    }

    public LiteralArgumentBuilder<CommandSourceStack> commands() {
        var strict = Commands.literal("strict").requires(source -> source.hasPermission(4))
            .executes(ctx -> status(ctx.getSource()))
            .then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
            .then(Commands.literal("on").executes(ctx -> toggle(ctx.getSource(), true)))
            .then(Commands.literal("off").executes(ctx -> toggle(ctx.getSource(), false)))
            .then(Commands.literal("reload").executes(ctx -> reload(ctx.getSource())));
        for (String verb : Set.of("allow", "deny")) {
            var action = Commands.literal(verb);
            for (String kind : Set.of("block", "item", "entity")) {
                action.then(Commands.literal(kind).then(Commands.argument("id", StringArgumentType.greedyString())
                    .executes(ctx -> edit(ctx.getSource(), kind, StringArgumentType.getString(ctx, "id"), verb.equals("allow")))));
            }
            strict.then(action);
        }
        return strict;
    }
    private int status(CommandSourceStack source) {
        Rules r = rules;
        String message = "Strict " + (r.enabled() ? "ON" : "OFF") + "; allowed blocks=" + r.blocks().size()
            + ", items=" + r.items().size() + ", entities=" + r.entities().size();
        if (configProblem != null) message += " | " + configProblem;
        String out = message;
        source.sendSuccess(() -> Component.literal(out), false);
        return 1;
    }
    private int toggle(CommandSourceStack source, boolean enabled) {
        if (configProblem != null) { source.sendFailure(Component.literal(configProblem)); return 0; }
        try { save(rules.enabled(enabled)); return status(source); }
        catch (IOException e) { source.sendFailure(Component.literal("Cannot save strict rules")); return 0; }
    }
    private int reload(CommandSourceStack source) {
        try { rules = read(); configProblem = null; return status(source); }
        catch (Exception e) {
            configProblem = "Invalid strict rules; previous in-memory state kept.";
            source.sendFailure(Component.literal(configProblem));
            return 0;
        }
    }
    private int edit(CommandSourceStack source, String kind, String raw, boolean allow) {
        if (configProblem != null) { source.sendFailure(Component.literal(configProblem)); return 0; }
        ResourceLocation id = ResourceLocation.tryParse(raw.strip());
        if (id == null || !raw.strip().equals(id.toString())) {
            source.sendFailure(Component.literal("Use a full namespace:id")); return 0;
        }
        boolean registered = switch (kind) {
            case "block" -> BuiltInRegistries.BLOCK.containsKey(id);
            case "item" -> BuiltInRegistries.ITEM.containsKey(id);
            default -> BuiltInRegistries.ENTITY_TYPE.containsKey(id);
        };
        if (allow && !registered) { source.sendFailure(Component.literal("ID is not registered")); return 0; }
        try {
            save(rules.change(kind, id.toString(), allow));
            return status(source);
        } catch (IOException e) { source.sendFailure(Component.literal("Cannot save strict rules")); return 0; }
    }
    private boolean itemAllowed(ItemStack stack) {
        return stack.isEmpty() || rules.items().contains(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString());
    }
    private boolean blockAllowed(BlockState state) {
        return state.isAir() || rules.blocks().contains(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
    }
    private boolean entityAllowed(net.minecraft.world.entity.Entity entity) {
        return entity instanceof Player || rules.entities().contains(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString());
    }
    private boolean active(Player player) { return rules.enabled() && !player.level().isClientSide(); }
    private void denied(Player player) { player.displayClientMessage(Component.literal("TerraBridge: unmapped content"), true); }

    private void place(BlockEvent.EntityPlaceEvent event) {
        if (!rules.enabled() || event.getLevel().isClientSide()) return;
        boolean permitted = blockAllowed(event.getPlacedBlock());
        if (event instanceof BlockEvent.EntityMultiPlaceEvent multi) {
            permitted &= multi.getReplacedBlockSnapshots().stream().allMatch(s -> blockAllowed(s.getCurrentState()));
        }
        if (!permitted) {
            event.setCanceled(true);
            if (event.getEntity() instanceof Player player) denied(player);
        }
    }
    private void breakBlock(BlockEvent.BreakEvent event) {
        if (active(event.getPlayer()) && !itemAllowed(event.getPlayer().getMainHandItem())) {
            event.setCanceled(true); denied(event.getPlayer());
        }
    }
    private void rightClickBlock(PlayerInteractEvent.RightClickBlock event) {
        if (active(event.getEntity()) && (!itemAllowed(event.getItemStack()) || !blockAllowed(event.getLevel().getBlockState(event.getPos())))) {
            event.setCanceled(true); denied(event.getEntity());
        }
    }
    private void rightClickItem(PlayerInteractEvent.RightClickItem event) {
        if (active(event.getEntity()) && !itemAllowed(event.getItemStack())) { event.setCanceled(true); denied(event.getEntity()); }
    }
    private void interact(PlayerInteractEvent.EntityInteract event) {
        if (active(event.getEntity()) && (!itemAllowed(event.getItemStack()) || !entityAllowed(event.getTarget()))) {
            event.setCanceled(true); denied(event.getEntity());
        }
    }
    private void interactSpecific(PlayerInteractEvent.EntityInteractSpecific event) {
        if (active(event.getEntity()) && (!itemAllowed(event.getItemStack()) || !entityAllowed(event.getTarget()))) {
            event.setCanceled(true); denied(event.getEntity());
        }
    }
    private void attack(AttackEntityEvent event) {
        if (active(event.getEntity()) && (!itemAllowed(event.getEntity().getMainHandItem()) || !entityAllowed(event.getTarget()))) {
            event.setCanceled(true); denied(event.getEntity());
        }
    }
    private void pickup(ItemEntityPickupEvent.Pre event) {
        if (active(event.getPlayer()) && !itemAllowed(event.getItemEntity().getItem())) event.setCanPickup(TriState.FALSE);
    }
    private void spawn(MobSpawnEvent.PositionCheck event) {
        if (rules.enabled() && !entityAllowed(event.getEntity())) event.setResult(MobSpawnEvent.PositionCheck.Result.FAIL);
    }
}
