package club.heiqi.qz_architect.proxy;

import java.io.IOException;
import java.util.UUID;

import net.minecraft.client.Minecraft;
import net.minecraft.network.NetworkManager;
import net.minecraftforge.client.ClientCommandHandler;

import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.client.PreviewDevCommand;
import club.heiqi.qz_architect.client.item.ToolItemRenderer;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.ToolAction;
import cpw.mods.fml.common.event.FMLInitializationEvent;

/** 客户端装配输入与展示，公共侧的内置服务器会话负责世界操作。 */
public final class ClientProxy extends CommonProxy {

    private ClientRuntime client;

    @Override
    protected club.heiqi.qz_architect.platform.forge.remote.ClientPeer remote() {
        return client == null ? null : client.remote();
    }

    public ClientRuntime clientRuntime() {
        if (client == null) throw new IllegalStateException("客户端尚未初始化");
        return client;
    }

    @Override
    public void useTool(club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind kind,
        net.minecraft.entity.player.EntityPlayer player) {
        if (client != null) client.toolController()
            .use(kind);
    }

    @Override
    public void toolMotion(NetworkManager manager, int dimension, int entityId, UUID player, ToolAction action,
        int turns, boolean settled) {
        if (client == null) return;
        client.post(() -> client.toolMotion().receive(manager, dimension, entityId, player, action, turns, settled));
    }

    @Override
    public void blueprintCaptured(ToolSession session, BlueprintIdentity content) {
        client.post(() -> client.covers().captured(session, content));
    }

    @Override
    protected boolean privateSingleplayer(net.minecraft.server.MinecraftServer server) {
        return server instanceof net.minecraft.server.integrated.IntegratedServer
            && !((net.minecraft.server.integrated.IntegratedServer) server).getPublic();
    }

    @Override
    protected java.nio.file.Path gameRoot() {
        return Minecraft.getMinecraft().mcDataDir.toPath()
            .toAbsolutePath()
            .normalize();
    }

    @Override
    public void initialize(FMLInitializationEvent event) {
        super.initialize(event);
        club.heiqi.qz_architect.client.extension.ArchitectClientExtensions.initialize();
        try {
            client = new ClientRuntime(gameRoot());
        } catch (IOException error) {
            throw new IllegalStateException("无法打开本地蓝图库", error);
        }
        ToolItemRenderer.register(client.toolMotion());
        ClientCommandHandler.instance.registerCommand(new PreviewDevCommand(client));
    }
}
