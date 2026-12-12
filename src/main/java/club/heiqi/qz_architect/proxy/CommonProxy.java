package club.heiqi.qz_architect.proxy;

import java.io.IOException;

import net.minecraft.server.MinecraftServer;

import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.platform.forge.ServerRuntime;
import club.heiqi.qz_architect.platform.forge.dev.CaptureDevCommand;
import club.heiqi.qz_architect.platform.forge.dev.CardInspectCommand;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;

/** 公共侧装配私有单人服务器会话，由客户端代理提供宿主判定。 */
public class CommonProxy {

    private volatile ServerRuntime runtime;

    public void useTool(club.heiqi.qz_architect.platform.forge.ArchitectTools.Kind kind,
        net.minecraft.entity.player.EntityPlayer player) {}

    public void initialize(FMLInitializationEvent event) {
        try {
            club.heiqi.qz_architect.platform.forge.ArchitectDiagnostics
                .initialize(gameRoot().resolve("config/qz-architect.properties"));
        } catch (IOException error) {
            throw new IllegalStateException("无法加载建筑师诊断配置", error);
        }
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

    public SingleplayerSession session() {
        ServerRuntime current = runtime;
        return current == null ? null : current.session();
    }

    public void blueprintCaptured(SingleplayerSession session, BlueprintIdentity content) {}

    /** 整份像素所有权随提交交给现有服务器命令通道。 */
    public void publishCover(SingleplayerSession expected, BlueprintIdentity content, int side, byte[] rgba,
        java.util.function.Consumer<SingleplayerSession.Outcome<BlueprintIdentity>> reply) {
        ServerRuntime current = runtime;
        if (current == null || current.session() != expected) throw new IllegalStateException("蓝图库会话已变化");
        current.publishCover(expected, content, side, rgba, reply);
    }

    public SingleplayerSession.Query materialUse(SingleplayerSession expected, java.util.UUID instance, long revision,
        MaterialDemand.Row material, java.util.function.Consumer<SingleplayerSession.Outcome<SiteInspection.Cell>> reply) {
        ServerRuntime current = runtime;
        if (current == null || current.session() != expected) {
            reply.accept(SingleplayerSession.Outcome.failed("材料查询会话已变化"));
            return SingleplayerSession.Query.NONE;
        }
        return current.queryMaterialUse(expected, instance, revision, material, reply);
    }

    public SingleplayerSession.Query materialPreparationPresentation(SingleplayerSession expected, java.util.UUID instance,
        String query, club.heiqi.qz_architect.core.material.MaterialPreparation.Filter filter, String cursor,
        java.util.function.Consumer<SingleplayerSession.Outcome<club.heiqi.qz_architect.platform.forge.MaterialPresentation.Page>> reply) {
        ServerRuntime current = runtime;
        if (current == null || current.session() != expected) {
            reply.accept(SingleplayerSession.Outcome.failed("材料查询会话已变化"));
            return SingleplayerSession.Query.NONE;
        }
        return current.queryMaterialPreparation(expected, instance, query, filter, cursor, reply);
    }

    public SingleplayerSession.Query constructionPresentation(SingleplayerSession expectedSession, java.util.UUID instance,
        club.heiqi.qz_architect.core.construction.ConstructionStatus expectedStatus, int firstRow,
        java.util.function.Consumer<SingleplayerSession.Outcome<club.heiqi.qz_architect.platform.forge.MaterialPresentation.UsagePage>> reply) {
        ServerRuntime current = runtime;
        if (current == null || current.session() != expectedSession) {
            reply.accept(SingleplayerSession.Outcome.failed("材料查询会话已变化"));
            return SingleplayerSession.Query.NONE;
        }
        return current.queryConstructionPresentation(expectedSession, instance, expectedStatus, firstRow, reply);
    }

    public void starting(FMLServerStartingEvent event) {
        MinecraftServer server = event.getServer();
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
        ServerRuntime previous = runtime;
        runtime = null;
        if (previous != null) previous.shutdown();
    }
}
