using System;
using System.Reflection;
using Microsoft.Xna.Framework;

namespace TerraBridge;

// Uses only the installed mod's public particle API. A short-lived marker, not an NPC.
internal sealed class RemoteMarker
{
    private readonly FieldInfo particles;
    private readonly Type particleType;
    private readonly MethodInfo add;
    private readonly FieldInfo position, velocity, life, size, gravity, drag, colour, shade, cell, flags;
    private readonly byte spark;
    private readonly object fade;

    private RemoteMarker(Assembly assembly, Type game)
    {
        particles = game.GetField("Particles")!;
        particleType = assembly.GetType("TerraVoxel.Physics.Particle", true)!;
        add = particles.FieldType.GetMethod("Add", new[] { particleType.MakeByRefType() })!;
        position = particleType.GetField("Position")!;
        velocity = particleType.GetField("Velocity")!;
        life = particleType.GetField("Life")!;
        size = particleType.GetField("Size")!;
        gravity = particleType.GetField("Gravity")!;
        drag = particleType.GetField("Drag")!;
        colour = particleType.GetField("Colour")!;
        shade = particleType.GetField("Shade")!;
        cell = particleType.GetField("Cell")!;
        flags = particleType.GetField("Flags")!;
        spark = Convert.ToByte(assembly.GetType("TerraVoxel.Physics.ParticleCell", true)!
            .GetField("Spark")!.GetRawConstantValue());
        fade = Enum.Parse(flags.FieldType, "Fade");
        if (add == null || position == null || velocity == null || life == null || size == null ||
            gravity == null || drag == null || colour == null || shade == null || cell == null)
            throw new MissingMemberException("Particle API changed");
    }

    internal static RemoteMarker? TryCreate(Assembly assembly, Type game)
    {
        try { return new RemoteMarker(assembly, game); }
        catch { return null; }
    }

    internal bool Emit(object game, Vector3 at)
    {
        object? pool = particles.GetValue(game);
        if (pool == null) return false;
        bool any = false;
        for (int i = 0; i < 3; i++)
        {
            object p = Activator.CreateInstance(particleType)!;
            position.SetValue(p, at + new Vector3(0, 0.4f + i * 0.55f, 0));
            velocity.SetValue(p, Vector3.Zero);
            life.SetValue(p, 0.36f);
            size.SetValue(p, 0.25f);
            gravity.SetValue(p, 0f);
            drag.SetValue(p, 1f);
            colour.SetValue(p, new Color(45, 220, 255));
            shade.SetValue(p, 1f);
            cell.SetValue(p, spark);
            flags.SetValue(p, fade);
            if (add.Invoke(pool, new[] { p }) is true) any = true;
        }
        return any;
    }
}
