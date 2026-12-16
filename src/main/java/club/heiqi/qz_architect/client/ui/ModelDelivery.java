package club.heiqi.qz_architect.client.ui;

import java.util.concurrent.RejectedExecutionException;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;

import club.heiqi.qz_architect.QzArchitect;
import club.heiqi.qz_architect.client.ClientRuntime;
import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.library.BlueprintJob;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.LocalCards.Destination;
import club.heiqi.qz_architect.platform.forge.ToolAction;

/** 建模页和现场绘制共用一次生成、上传和放置。保存路径模板后只切到绘制，不放置样例。 */
final class ModelDelivery implements AutoCloseable {
    private final ClientRuntime client;
    private final ToolSession session;
    private final int dimension;
    private final BooleanSupplier current;
    private final Consumer<String> failed;
    private final Consumer<UUID> placed;
    private BlueprintJob generating;
    private BlueprintIdentity placing;
    private boolean closed;

    ModelDelivery(ClientRuntime client, BooleanSupplier current, Consumer<String> failed, Consumer<UUID> placed) {
        this.client = client;
        session = client.session();
        dimension = Minecraft.getMinecraft().thePlayer.dimension;
        this.current = current;
        this.failed = failed;
        this.placed = placed;
    }

    void place(BlueprintJob model, Destination output, long[] target) {
        publish(model, output, id -> place(id, target, output));
    }

    void save(BlueprintJob model, Consumer<BlueprintIdentity> done) {
        publish(model, Destination.LIBRARY, id -> {
            client.covers().captured(session, id);
            done.accept(id);
        });
    }

    void template(BlueprintJob model, Runnable draw) {
        save(model, id -> draw.run());
    }

    private void publish(BlueprintJob model, Destination output, Consumer<BlueprintIdentity> saved) {
        generating = model;
        try {
            QzArchitect.proxy.publishModel(session, model, output, result -> client.post(() -> {
                if (!active()) return;
                generating = null;
                if (result.success()) saved.accept(result.value);
                else failed.accept(result.error);
            }));
            client.toolMotion().play(ToolAction.MODEL);
        } catch (IllegalArgumentException | IllegalStateException | RejectedExecutionException error) {
            failed.accept(error.getMessage());
        }
    }

    private void place(BlueprintIdentity id, long[] target, Destination output) {
        placing = id;
        boolean saved = output == Destination.LIBRARY;
        try {
            // 正 Y 放置，目标格为底面中心；确认时的玩家俯仰不改变世界中的线路。
            session.place(id, dimension, target, new double[] { 0, 1, 0 }, result -> client.post(() -> {
                if (!active()) return;
                if (!result.success()) {
                    placementFailed(saved, result.error);
                    return;
                }
                if (saved) client.covers().captured(session, id);
                placed.accept(result.value.id);
            }));
        } catch (IllegalArgumentException | IllegalStateException error) {
            placementFailed(saved, error.getMessage());
        }
    }

    private void placementFailed(boolean saved, String reason) {
        failed.accept(saved ? ToolText.text("model_saved_error", reason) : reason);
    }

    private boolean active() {
        return !closed && current.getAsBoolean() && session == client.session() && session.ready();
    }

    boolean placing() {
        return placing != null;
    }

    void retryPlacement(long[] target) {
        if (placing != null && active()) place(placing, target, Destination.LIBRARY);
    }

    int progress() {
        if (generating != null) return generating.percent();
        return placing != null && client.remote() != null ? client.remote().uploadProgress(placing) : -1;
    }

    @Override
    public void close() {
        closed = true;
        if (generating != null) generating.cancel();
    }
}
