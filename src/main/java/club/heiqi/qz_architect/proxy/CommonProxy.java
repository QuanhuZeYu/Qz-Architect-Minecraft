package club.heiqi.qz_architect.proxy;

import java.io.IOException;
import java.util.UUID;

import net.minecraft.network.NetworkManager;
import net.minecraft.server.MinecraftServer;

import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintIndex;
import club.heiqi.qz_architect.platform.forge.LocalCards;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.DedicatedHost;
import club.heiqi.qz_architect.core.model.ModelBlueprint;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.platform.forge.ToolAction;
import club.heiqi.qz_architect.platform.forge.remote.ClientPeer;
import club.heiqi.qz_architect.platform.forge.remote.ForgeLink;
import club.heiqi.qz_architect.platform.forge.remote.ToolMotionChannel;
import club.heiqi.qz_architect.platform.forge.dev.CaptureDevCommand;
import club.heiqi.qz_architect.platform.forge.dev.CardInspectCommand;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;

/** 独立服与未公开的内置服分别装配；内置服一旦公开，不再提供工具会话。 */
public class CommonProxy {

    private volatile ServerRuntime runtime;
    private DedicatedHost dedicated;

    public void useTool(club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind kind,
        net.minecraft.entity.player.EntityPlayer player) {}

    public void toolMotion(NetworkManager manager, int dimension, int entityId, UUID player, ToolAction action,
        int turns, boolean settled) {}

    public void initialize(FMLInitializationEvent event) {
        try {
            club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics
                .initialize(gameRoot().resolve("config/qz-architect.properties"));
        } catch (IOException error) {
            throw new IllegalStateException("无法加载建筑师诊断配置", error);
        }
        ForgeLink.register();
        ToolMotionChannel.register();
        club.heiqi.qz_architect.platform.forge.ArchitectTools.register();
    }

    protected java.nio.file.Path gameRoot() {
        return cpw.mods.fml.common.Loader.instance()
            .getConfigDir()
            .toPath()
            .toAbsolutePath()
            .normalize()
            .getParent();
    }

    /** 客户端代理加载宿主专用类并解释内置服务器发布状态。 */
    protected boolean privateSingleplayer(MinecraftServer server) {
        return false;
    }

    protected ClientPeer remote() {
        return null;
    }

    private ClientPeer remote(ToolSession expected) {
        ClientPeer peer = remote();
        return peer != null && expected != null && peer.session() == expected ? peer : null;
    }

    public ToolSession session() {
        ClientPeer peer = remote();
        if (peer != null) return peer.session();
        ServerRuntime current = runtime;
        return current == null ? null : current.session();
    }

    public void blueprintCaptured(ToolSession session, BlueprintIdentity content) {}

    /** 快速铺设只生成当前实例的来源。两种输出仍经同一放置命令校验、按需上传。 */
    public void publishModel(ToolSession expected, ModelBlueprint model, LocalCards.Destination destination,
        java.util.function.Consumer<ToolSession.Outcome<BlueprintIdentity>> reply) {
        ClientPeer peer = remote(expected);
        if (peer != null) {
            peer.publishModel(model, destination, reply);
            return;
        }
        ServerRuntime current = runtime;
        if (current == null || current.session() != expected) throw new IllegalStateException("建模会话已变化");
        current.publishModel(expected, model, destination, reply);
    }

    /** 查询只读索引，不在渲染线程开卡，也不依赖蓝图库的当前页。 */
    public String instanceName(ToolSession expected, BlueprintIdentity content) {
        ClientPeer peer = remote(expected);
        if (peer != null) return peer.instanceName(content);
        BlueprintIndex.Entry entry = localSource(expected, content);
        return entry == null ? "" : entry.name;
    }

    public BlueprintIndex.Entry localSource(ToolSession expected, BlueprintIdentity content) {
        ServerRuntime current = runtime;
        return current != null && expected != null && current.session() == expected ? current.sourceEntry(content) : null;
    }

    /** 整份像素所有权随提交交给现有服务器命令通道。 */
    public void publishCover(ToolSession expected, BlueprintIdentity content, int side, byte[] rgba,
        java.util.function.Consumer<ToolSession.Outcome<BlueprintIdentity>> reply) {
        ClientPeer peer = remote(expected);
        if (peer != null) {
            peer.publishCover(content, side, rgba, reply);
            return;
        }
        ServerRuntime current = runtime;
        if (current == null || current.session() != expected) throw new IllegalStateException("蓝图库会话已变化");
        current.publishCover(expected, content, side, rgba, reply);
    }

    public ToolSession.Query materialUse(ToolSession expected, java.util.UUID instance, long revision,
        MaterialDemand.Row material, java.util.function.Consumer<ToolSession.Outcome<SiteInspection.Cell>> reply) {
        ClientPeer peer = remote(expected);
        if (peer != null) return peer.commands().materialUse(expected, instance, revision, material, reply);
        ServerRuntime current = runtime;
        if (current == null || current.session() != expected) {
            reply.accept(ToolSession.Outcome.failed("材料查询会话已变化"));
            return ToolSession.Query.NONE;
        }
        return current.queryMaterialUse(expected, instance, revision, material, reply);
    }

    public ToolSession.Query materialPreparationPresentation(ToolSession expected, java.util.UUID instance,
        String query, club.heiqi.qz_architect.core.material.MaterialPreparation.Filter filter, String cursor,
        java.util.function.Consumer<ToolSession.Outcome<club.heiqi.qz_architect.platform.forge.MaterialPresentation.Page>> reply) {
        ClientPeer peer = remote(expected);
        if (peer != null) return peer.commands().materialPreparationPresentation(expected, instance, query, filter, cursor, reply);
        ServerRuntime current = runtime;
        if (current == null || current.session() != expected) {
            reply.accept(ToolSession.Outcome.failed("材料查询会话已变化"));
            return ToolSession.Query.NONE;
        }
        return current.queryMaterialPreparation(expected, instance, query, filter, cursor, reply);
    }

    public ToolSession.Query constructionPresentation(ToolSession expectedSession, java.util.UUID instance,
        club.heiqi.qz_architect.core.construction.ConstructionStatus expectedStatus, int firstRow,
        java.util.function.Consumer<ToolSession.Outcome<club.heiqi.qz_architect.platform.forge.MaterialPresentation.UsagePage>> reply) {
        ClientPeer peer = remote(expectedSession);
        if (peer != null) return peer.commands().constructionPresentation(expectedSession, instance, expectedStatus, firstRow, reply);
        ServerRuntime current = runtime;
        if (current == null || current.session() != expectedSession) {
            reply.accept(ToolSession.Outcome.failed("材料查询会话已变化"));
            return ToolSession.Query.NONE;
        }
        return current.queryConstructionPresentation(expectedSession, instance, expectedStatus, firstRow, reply);
    }

    public void starting(FMLServerStartingEvent event) {
        MinecraftServer server = event.getServer();
        if (server.isDedicatedServer()) {
            try {
                dedicated = new DedicatedHost(event, gameRoot());
            } catch (IOException failure) {
                throw new IllegalStateException("无法建立建筑师专服宿主", failure);
            }
            return;
        }
        if (!server.isSinglePlayer() || !privateSingleplayer(server)) return;
        try {
            runtime = new ServerRuntime(
                server.worldServers[0].getSaveHandler()
                    .getWorldDirectory()
                    .toPath()
                    .resolve("qz-architect"),
                gameRoot().resolve("qz-architect/cards"),
                () -> privateSingleplayer(server));
        } catch (IOException e) {
            throw new IllegalStateException("无法建立单人蓝图会话", e);
        }
        event.registerServerCommand(new CaptureDevCommand(runtime));
        event.registerServerCommand(new CardInspectCommand(runtime));
    }

    public void stopping() {
        if (dedicated != null) {
            dedicated.close();
            dedicated = null;
        }
        ServerRuntime previous = runtime;
        runtime = null;
        if (previous != null) previous.shutdown();
    }
}
