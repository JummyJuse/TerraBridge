using Terraria;
using Terraria.ID;
using Terraria.ModLoader;

namespace TerraBridge;
public sealed class BridgeCommand : ModCommand
{
    public override CommandType Type => CommandType.Chat;
    public override string Command => "terrabridge";
    public override string Usage => "/terrabridge start|stop|status";
    public override string Description => "Control the local read-only diagnostic";
    public override void Action(CommandCaller caller, string input, string[] args)
    {
        var system = ModContent.GetInstance<BridgeSystem>();
        if (args.Length != 1) { caller.Reply(Usage); return; }
        switch (args[0])
        {
            case "start":
                if (Main.netMode != NetmodeID.SinglePlayer)
                { caller.Reply("Only single-player test worlds are supported."); return; }
                caller.Reply(system.StartBridge());
                break;
            case "stop":
                system.StopBridge();
                caller.Reply("TerraBridge stopped.");
                break;
            case "status":
                caller.Reply(system.Status);
                break;
            default: caller.Reply(Usage); break;
        }
    }
}
