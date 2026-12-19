package club.heiqi.qz_architect.client.ui;

import java.nio.file.Path;
import java.util.function.Consumer;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.core.model.Bounds;
import club.heiqi.qz_architect.core.model.ModelCard;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelSite;
import club.heiqi.uilib.ui.scene.node.SceneNode;

/** 文件和页面回执归宿主。只有持有现场的页面才能提供世界选点、取样和投影。 */
interface GraphPort {

    Path models();

    // 后台只按固定身份查找。没有本地原件时，ModelFiles 继续查找用户已打开的归档。
    Path cardFile(BlueprintIdentity identity);

    boolean ready();

    void post(Runnable action);

    void chooseCard(Consumer<ModelCard> chosen);

    // 只有成功打开整图或写入归档才建立新的保存点，插入组仍属编辑。
    default void checkpoint(ModelGraph graph, String title) {}

    default void requestOpen(Runnable open) {
        open.run();
    }

    default void fileActions(SceneNode parent, Consumer<Path> open, Consumer<Path> insert) {}

    default Site site(GraphWorkspace editor) {
        return null;
    }

    interface Site {
        boolean fits(Bounds bounds);

        void footer(SceneNode footer);

        void inspect(SceneNode parent, Node node);

        void parameters(SceneNode parent, ModelSite site);

        void presets(SceneNode parent);

        void show();

        void choosePoints();

        void editPoints();
    }
}
