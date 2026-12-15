package club.heiqi.qz_architect.client;

import java.nio.ByteBuffer;

import net.minecraft.client.Minecraft;
import net.minecraft.world.World;

import org.lwjgl.BufferUtils;

import club.heiqi.qz_architect.client.ToolController.Selection;
import club.heiqi.qz_architect.platform.forge.SiteWatch;
import club.heiqi.qz_architect.platform.forge.content.ForgeBlockContent;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.image.ImageContent;
import club.heiqi.uilib.ui.scene.image.ImageSource;

/** 生命周期跟随捕获页。只在客户端取面，转动时沿用网格；未完的图不会发布给界面。 */
public final class CaptureScene implements AutoCloseable {

    private static final int SIDE = BlueprintPortrait.SIZE;
    private static final ImageSource EMPTY = ImageSource.bitmap(new ImageContent(1, 1, new byte[4]));
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(SIDE * SIDE * 4);
    private final byte[] rgba = new byte[pixels.capacity()];
    private final ClientRuntime client;
    private final World world;
    private final SiteWatch watch;
    private final Signal<ImageSource> image;
    private final Signal<String> status;
    private Selection selection;
    private CaptureCamera camera;
    private boolean surroundings;
    private CaptureWorldMesh mesh;
    private ForgeBlockContent host;
    private BlueprintPortrait target;
    private boolean dirty, collecting, drawing, changed, closed;
    private boolean newBounds;

    CaptureScene(ClientRuntime client) {
        this.client = client;
        world = Minecraft.getMinecraft().theWorld;
        image = client.uiDomain().signal(EMPTY);
        status = client.uiDomain().signal("");
        watch = new SiteWatch(world, this::changed);
    }

    public ReadableSignal<ImageSource> image() {
        return image;
    }

    public String status() {
        return status.get();
    }

    public void request(Selection next, CaptureCamera view, boolean showOutside) {
        if (closed) return;
        if (selection != next || surroundings != showOutside) {
            selection = next;
            surroundings = showOutside;
            discardMesh();
            newBounds = true;
            status.set("capture_loading");
        }
        if (camera != view) {
            camera = view;
            changed = true;
        }
    }

    void invalidate() {
        // 图集更新也可能发生在状态域外，只标记失效，图像与状态统一在下一次客户端机会发布。
        host = null;
        discardMesh();
    }

    private void discardMesh() {
        mesh = null;
        collecting = false;
        drawing = false;
        dirty = true;
    }

    private void changed(int x, int y, int z, int ex, int ey, int ez) {
        if (selection == null || dirty) return;
        if (touches(0, x, ex) && touches(1, y, ey) && touches(2, z, ez)) dirty = true;
    }

    private boolean touches(int axis, int min, int max) {
        long a = selection.first[axis], b = selection.second[axis];
        int pad = surroundings ? 1 : 0;
        return max >= Math.min(a, b) - pad && min <= Math.max(a, b) + pad;
    }

    void advance(PreviewBackend backend, long deadline) {
        if (closed || selection == null || camera == null || world != Minecraft.getMinecraft().theWorld) return;
        try {
            // 活塞、液体等连续变化只预约下一次，避免频繁失效导致一帧都画不完。
            if (dirty && !collecting && !drawing && (mesh == null || !changed)) {
                dirty = false;
                if (host == null) host = ForgeBlockContent.snapshot();
                mesh = backend.captureMesh(world, selection, host, surroundings);
                collecting = true;
            }
            if (collecting) {
                if (!mesh.advance(deadline)) {
                    if (newBounds) image.set(EMPTY);
                    return;
                }
                newBounds = false;
                collecting = false;
                changed = true;
            }
            if (mesh == null || (!changed && !drawing)) return;
            if (!drawing) {
                changed = false;
                if (mesh.faces().isEmpty() && mesh.context().isEmpty()) {
                    image.set(EMPTY);
                    status.set(caption("capture_air"));
                    return;
                }
                if (target == null) target = backend.viewport();
                target.frame(camera, selection);
                drawing = true;
                if (System.nanoTime() >= deadline) return;
            }
            if (!target.draw(mesh, deadline)) return;
            drawing = false;
            target.readFrame(pixels, rgba);
            image.set(ImageSource.bitmap(new ImageContent(SIDE, SIDE, rgba)));
            status.set(caption(mesh.faces().isEmpty() ? "capture_air" : ""));
        } catch (RuntimeException unavailable) {
            mesh = null;
            collecting = false;
            drawing = false;
            changed = false;
            dirty = false;
            image.set(EMPTY);
            status.set("capture_unavailable");
            org.apache.logging.log4j.LogManager.getLogger("Qz-Architect").warn("选区实景不可用", unavailable);
        }
    }

    private String caption(String fallback) {
        if (mesh.missing() && mesh.sampled()) return "capture_sampled_loaded";
        if (mesh.missing()) return "capture_unloaded";
        if (mesh.sampled()) return "capture_sampled";
        return fallback;
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        client.release(this);
        watch.close();
        if (target != null) target.close();
        mesh = null;
    }
}
