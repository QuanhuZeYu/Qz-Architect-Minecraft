package club.heiqi.qz_architect.client.ui;

import java.util.UUID;

import club.heiqi.qz_architect.client.InstanceSnap;
import club.heiqi.qz_architect.client.MaterialExport;
import club.heiqi.qz_architect.client.SiteProjection;
import club.heiqi.qz_architect.core.construction.ConstructionIssue;
import club.heiqi.qz_architect.core.construction.ConstructionReport;
import club.heiqi.qz_architect.core.construction.SiteInspection;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.instance.Materials;
import club.heiqi.qz_architect.core.material.MaterialDemand;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.MaterialPresentation;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 一次点选所捕获的宿主身份与调度；实例事实和命令仍由正式会话承担。 */
interface InstancePort {

    ToolSession session();

    club.heiqi.qz_architect.client.ClientInstanceWorkspace workspace();

    default boolean canAssist() { return false; }

    default boolean hasWorldView() { return false; }

    default String instanceName(InstanceFacts facts) { return ""; }

    default void turned(int turns) {}

    int dimension();

    boolean current();

    boolean creative();

    String materialName(MaterialDemand.Row material);

    default int materialLanguage() { return 0; }

    default boolean supportsHeldMaterial() { return false; }

    default Materials.Source heldMaterial() throws java.io.IOException { return null; }

    /** 空字符串表示宿主尚未声明单位；页面不能从身份字符串猜测资源量纲。 */
    default String materialUnit(MaterialDemand.Row material) { return ""; }

    default Object materialVisualRevision(MaterialDemand.Row material) { return null; }

    /** 描述归所属工作面的窗口；准备页与施工页不共享可变显示缓存。 */
    default void presentMaterials(MaterialPresentation.Window page) {}

    default InstancePort materialScope(ReadableSignal<club.heiqi.qz_architect.core.construction.ConstructionStatus> source) { return this; }

    default String materialTooltip(MaterialDemand.Row material) {
        return materialName(material);
    }

    club.heiqi.uilib.ui.scene.image.ImageService images();

    club.heiqi.uilib.ui.scene.image.ImageSource materialImage(MaterialDemand.Row material);

    default SceneNode materialIcon(ScenePageContext page, ReadableSignal<MaterialDemand.Row> material) {
        return MaterialItemView.create(page, this, material);
    }

    void post(Runnable action);

    default boolean supportsExport() { return false; }

    default MaterialExport beginExport(UUID instance) {
        throw new IllegalStateException("当前宿主不支持缺口导出");
    }

    default ToolSession.Query materialPreparation(java.util.UUID instance, String query,
        club.heiqi.qz_architect.core.material.MaterialPreparation.Filter filter, String cursor,
        java.util.function.Consumer<ToolSession.Outcome<club.heiqi.qz_architect.core.material.MaterialPreparation.Page>> reply) {
        return session().materialPreparation(instance, query, filter, cursor, reply);
    }

    default ToolSession.Query materialPreparationPresentation(java.util.UUID instance, String query,
        club.heiqi.qz_architect.core.material.MaterialPreparation.Filter filter, String cursor,
        java.util.function.Consumer<ToolSession.Outcome<MaterialPresentation.Page>> reply) {
        return materialPreparation(instance, query, filter, cursor, result -> reply.accept(result.success()
            ? ToolSession.Outcome.ok(MaterialPresentation.plain(result.value)) : ToolSession.Outcome.failed(result.error)));
    }

    default ToolSession.Query constructionPresentation(UUID instance,
        club.heiqi.qz_architect.core.construction.ConstructionStatus source, int firstRow,
        java.util.function.Consumer<ToolSession.Outcome<MaterialPresentation.UsagePage>> reply) {
        reply.accept(ToolSession.Outcome.ok(MaterialPresentation.plainUsage(source, firstRow)));
        return ToolSession.Query.NONE;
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

    default SiteInspection.Cell pointed(InstanceFacts facts) {
        return null;
    }

    default boolean supportsPivot() { return false; }

    default boolean pinPivot(InstanceFacts facts) { return false; }

    default SiteProjection projection() {
        return null;
    }

    default boolean canLocate() {
        return false;
    }

    default void locate(ConstructionReport report, ConstructionIssue issue, java.util.function.BooleanSupplier active) {
        throw new IllegalStateException("当前宿主不支持世界定位");
    }

    default ToolSession.Query materialUse(InstanceFacts target, MaterialDemand.Row material,
        java.util.function.Consumer<ToolSession.Outcome<SiteInspection.Cell>> reply) {
        throw new IllegalStateException("当前宿主不支持材料定位");
    }

    default void locate(InstanceFacts target, SiteInspection.Cell cell, java.util.function.BooleanSupplier active) {
        throw new IllegalStateException("当前宿主不支持材料定位");
    }

    default boolean canGrab() {
        return false;
    }

    /** 执行延后到宿主边界；执行前重查工作面是否仍接纳该意图。 */
    default void grab(InstanceFacts instance, InstanceSnap snap, java.util.function.BooleanSupplier active,
        java.util.function.Consumer<String> failure) {
        throw new IllegalStateException("当前宿主不支持世界抓取");
    }
}
