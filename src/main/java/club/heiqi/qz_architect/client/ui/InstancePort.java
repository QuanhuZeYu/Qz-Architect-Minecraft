package club.heiqi.qz_architect.client.ui;

import java.util.UUID;

import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.tool.SingleplayerSession;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 一次点选所捕获的宿主身份与调度；实例事实和命令仍由正式会话承担。 */
interface InstancePort {

    SingleplayerSession session();

    club.heiqi.qz_architect.client.ClientInstanceWorkspace workspace();

    default boolean canAssist() { return false; }

    int dimension();

    boolean current();

    boolean creative();

    String materialName(MaterialDemand.Row material);

    /** 空字符串表示宿主尚未声明单位；页面不能从身份字符串猜测资源量纲。 */
    default String materialUnit(MaterialDemand.Row material) { return ""; }

    default Object materialVisualRevision(MaterialDemand.Row material) { return null; }

    /** 仅当前备料工作面接纳描述；清空时不向参考总需或历史施工作业借用当前供应。 */
    default void presentMaterials(MaterialPresentation.Page page) {}

    default String materialTooltip(MaterialDemand.Row material) {
        return materialName(material);
    }

    club.heiqi.uilib.ui.scene.image.ImageService images();

    club.heiqi.uilib.ui.scene.image.ImageSource materialImage(MaterialDemand.Row material);

    default SceneNode materialIcon(ScenePageContext page, ReadableSignal<MaterialDemand.Row> material) {
        return MaterialItemView.create(page, this, material);
    }

    void post(Runnable action);

    default SingleplayerSession.Query materialPreparation(java.util.UUID instance, String query,
        club.heiqi.qz_architect.core.material.MaterialPreparation.Filter filter, String cursor,
        java.util.function.Consumer<SingleplayerSession.Outcome<club.heiqi.qz_architect.core.material.MaterialPreparation.Page>> reply) {
        return session().materialPreparation(instance, query, filter, cursor, reply);
    }

    default SingleplayerSession.Query materialPreparationPresentation(java.util.UUID instance, String query,
        club.heiqi.qz_architect.core.material.MaterialPreparation.Filter filter, String cursor,
        java.util.function.Consumer<SingleplayerSession.Outcome<MaterialPresentation.Page>> reply) {
        return materialPreparation(instance, query, filter, cursor, result -> reply.accept(result.success()
            ? SingleplayerSession.Outcome.ok(MaterialPresentation.plain(result.value)) : SingleplayerSession.Outcome.failed(result.error)));
    }

    default HorizontalFacing forward() {
        return HorizontalFacing.NORTH;
    }

    default String previewProblem(UUID instance) {
        return "";
    }

    default boolean previewFailed(UUID instance) {
        return false;
    }

    default void retryPreview(UUID instance) {}

    default boolean canGrab() {
        return false;
    }

    /** 执行延后到宿主边界；执行前重查工作面是否仍接纳该意图。 */
    default void grab(java.util.UUID instance, java.util.function.BooleanSupplier active,
        java.util.function.Consumer<String> failure) {
        throw new IllegalStateException("当前宿主不支持世界抓取");
    }
}
