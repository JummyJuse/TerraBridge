package dev.terrabridge;

import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.Vec3;

// The stand is never registered in ServerLevel. Only the initiating client sees it.
// No entity is saved, drops items, or participates in server gameplay.
final class RemoteAvatar {
    private final ServerPlayer viewer;
    private final ArmorStand mannequin;
    private Vec3 destination;
    private int remaining;
    private boolean closed;

    RemoteAvatar(ServerPlayer viewer, Vec3 initial) {
        this.viewer = viewer;
        destination = initial;
        mannequin = new ArmorStand(EntityType.ARMOR_STAND, viewer.level());
        mannequin.setPos(initial.x, initial.y, initial.z);
        mannequin.setNoGravity(true);
        mannequin.setInvulnerable(true);
        mannequin.setSilent(true);
        mannequin.setShowArms(true);
        mannequin.setNoBasePlate(true);
        mannequin.setCustomName(Component.literal("TerraVoxel player"));
        mannequin.setCustomNameVisible(true);
        viewer.connection.send(new ClientboundAddEntityPacket(mannequin.getId(), mannequin.getUUID(),
            initial.x, initial.y, initial.z, 0, 0, EntityType.ARMOR_STAND, 0, Vec3.ZERO, 0));
        var values = mannequin.getEntityData().getNonDefaultValues();
        if (values != null) viewer.connection.send(new ClientboundSetEntityDataPacket(mannequin.getId(), values));
    }

    Vec3 position() { return mannequin.position(); }

    void target(Vec3 next) {
        if (next.distanceToSqr(destination) < 1e-8) return;
        double dx = next.x - destination.x, dz = next.z - destination.z;
        if (dx * dx + dz * dz > 1e-6)
            mannequin.setYRot((float)Math.toDegrees(Math.atan2(-dx, dz)));
        destination = next;
        remaining = 10;
    }

    void tick() {
        if (closed || remaining == 0) return;
        Vec3 next = mannequin.position().lerp(destination, 1.0 / remaining--);
        mannequin.setPos(next.x, next.y, next.z);
        viewer.connection.send(new ClientboundTeleportEntityPacket(mannequin));
    }

    void close() {
        if (closed) return;
        closed = true;
        viewer.connection.send(new ClientboundRemoveEntitiesPacket(mannequin.getId()));
    }
}
