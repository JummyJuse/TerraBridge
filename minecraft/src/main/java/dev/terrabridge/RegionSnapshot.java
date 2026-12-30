package dev.terrabridge;

import com.google.gson.JsonObject;
import java.util.Base64;
import java.util.HashSet;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.world.phys.Vec3;

final class RegionSnapshot {
    private static final int SIDE = 7, COUNT = SIDE * SIDE * SIDE;
    private final int ox, oy, oz;
    private final byte[] ids, flags;
    private RegionSnapshot(int x, int y, int z, byte[] ids, byte[] flags) {
        this.ox = x; this.oy = y; this.oz = z; this.ids = ids; this.flags = flags;
    }
    static RegionSnapshot parse(JsonObject o) {
        if (o.get("size").getAsInt() != SIDE) throw new IllegalArgumentException("Region size");
        byte[] ids = Base64.getDecoder().decode(o.get("ids").getAsString());
        byte[] flags = Base64.getDecoder().decode(o.get("flags").getAsString());
        if (ids.length != COUNT || flags.length != COUNT) throw new IllegalArgumentException("Region length");
        for (byte flag : flags) if (flag < 0 || flag > 3) throw new IllegalArgumentException("Region flag");
        return new RegionSnapshot(o.get("ox").getAsInt(), o.get("oy").getAsInt(), o.get("oz").getAsInt(), ids, flags);
    }
    int originX() { return ox; }
    int originY() { return oy; }
    int originZ() { return oz; }
    private int index(int x, int y, int z) { return (y * SIDE + z) * SIDE + x; }
    boolean knownAt(int x, int y, int z) { byte f = flags[index(x,y,z)]; return f == 1 || f == 2; }
    boolean solidAt(int x, int y, int z) { return flags[index(x,y,z)] == 2; }
    int rawIdAt(int x, int y, int z) { return Byte.toUnsignedInt(ids[index(x,y,z)]); }
    String summary() {
        int solid = 0, nonSolid = 0, unloaded = 0, unknown = 0;
        var kinds = new HashSet<Integer>();
        for (int i = 0; i < COUNT; i++) {
            if (flags[i] != 0) kinds.add(Byte.toUnsignedInt(ids[i]));
            switch (flags[i]) {
                case 0 -> unloaded++;
                case 1 -> nonSolid++;
                case 2 -> solid++;
                default -> unknown++;
            }
        }
        return "7x7x7 @ " + ox + "," + oy + "," + oz + " | solid " + solid + ", non-solid " + nonSolid
             + ", unloaded " + unloaded + ", unknown " + unknown + ", raw IDs " + kinds.size();
    }
    void preview(CommandSourceStack source) {
        // Diagnostic geometry only; no block placement, entity creation, or saved world edits.
        Vec3 origin = source.getPosition().add(6, 4, 0);
        int i = 0;
        for (int y = 0; y < SIDE; y++)
            for (int z = 0; z < SIDE; z++)
                for (int x = 0; x < SIDE; x++, i++) {
                    if (flags[i] != 2) continue;
                    source.getLevel().sendParticles(ParticleTypes.END_ROD,
                        origin.x + x - 3, origin.y + y - 3, origin.z + z - 3,
                        1, 0, 0, 0, 0);
                }
        source.getLevel().sendParticles(ParticleTypes.FLAME, origin.x, origin.y, origin.z, 8, 0.1, 0.1, 0.1, 0);
    }
}
