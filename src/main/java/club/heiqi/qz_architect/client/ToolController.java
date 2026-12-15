package club.heiqi.qz_architect.client;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.util.MovingObjectPosition;
import net.minecraft.util.Vec3;

import club.heiqi.qz_architect.client.ui.SitePlacement;
import club.heiqi.qz_architect.client.ui.ToolPanels;
import club.heiqi.qz_architect.client.ui.ToolText;
import club.heiqi.qz_architect.core.instance.InstanceFacts;
import club.heiqi.qz_architect.core.tool.ToolSession;
import club.heiqi.qz_architect.platform.forge.ArchitectTools;
import club.heiqi.qz_architect.platform.forge.ToolAction;

/** 一客户端一选区；请求使用右键触发时复制的位置和方向快照。 */
public final class ToolController {

    private final ClientRuntime runtime;
    private final InstanceMovement movement;
    private ModelSurvey survey;

    public void beginSurvey(boolean road, List<long[]> points, Consumer<List<long[]>> finish) {
        beginSurvey(road ? ModelSurvey.PathEdit.APPEND : ModelSurvey.PathEdit.CORNER, points, finish);
    }

    public void beginSurvey(ModelSurvey.PathEdit edit, List<long[]> points, Consumer<List<long[]>> finish) {
        stopSurvey();
        survey = new ModelSurvey(runtime.session(), edit, points, finish);
    }

    public void beginDrawing(SitePlacement route) {
        stopSurvey();
        survey = new ModelSurvey(runtime.session(), route);
    }

    private void stopSurvey() {
        if (survey != null) survey.close();
        survey = null;
    }

    boolean drawing() {
        return survey != null && survey.drawing();
    }

    boolean drawingInput(int code) {
        Minecraft mc = Minecraft.getMinecraft();
        if (!drawing() || code == 0 || mc.currentScreen != null || !survey.current(mc, runtime.session())) return false;
        GameSettings keys = mc.gameSettings;
        if (code == keys.keyBindUseItem.getKeyCode()) return false;
        boolean undo = code == keys.keyBindAttack.getKeyCode();
        if (!undo && code != keys.keyBindPickBlock.getKeyCode()) return false;
        if (code > 0) {
            // 键盘事件晚于原版登记，取走这次按压，避免撤回后仍然破坏或选取方块。
            KeyBinding key = undo ? keys.keyBindAttack : keys.keyBindPickBlock;
            if (!mc.inGameHasFocus || !key.getIsKeyPressed()) return false;
            key.isPressed();
            KeyBinding.setKeyBindState(code, false);
            if (org.lwjgl.input.Keyboard.isRepeatEvent()) return true;
        }
        if (!undo) survey.editDrawing();
        else if (mc.thePlayer.isSneaking()) discardDrawing(survey.placement());
        else survey.placement().undo();
        return true;
    }

    public void discardDrawing(SitePlacement owner) {
        if (survey == null || survey.placement() != owner || owner.submitting()) return;
        owner.cancel();
        stopSurvey();
    }

    ModelSurvey survey() {
        return survey;
    }

    public void beginMove(InstanceFacts instance, InstanceSnap snap) {
        movement.begin(instance, snap);
    }

    InstanceSnap snap() {
        return movement.snap();
    }

    public boolean canGrab() {
        return InstanceMovement.holdingTool();
    }

    boolean moving(UUID instance) {
        return movement.holds(instance);
    }

    boolean moving() {
        return movement.active();
    }

    club.heiqi.qz_architect.core.space.SpatialTransform moveTransform(UUID instance,
        club.heiqi.qz_architect.core.space.SpatialTransform original) {
        return movement.transform(instance, original);
    }

    boolean moveScroll(int delta) {
        return movement.scroll(delta);
    }

    boolean moveSubmit() {
        return movement.submit();
    }

    void cancelMove() {
        movement.cancel();
    }

    private long[] first, second;
    private int dimension = Integer.MIN_VALUE, picking = -1;
    private net.minecraft.world.World draftWorld;
    private net.minecraft.entity.player.EntityPlayer draftPlayer;
    private UUID draftId = UUID.randomUUID();
    private final String[][] coordinates = { { "", "", "" }, { "", "", "" } };
    private String captureName = "";
    private boolean captureComposing;

    public enum CaptureState {
        EDITING,
        WAITING,
        ACCEPTED
    }

    private CaptureState captureState = CaptureState.EDITING;
    private String captureStatus = "";
    private final java.util.Set<Runnable> captureObservers = new java.util.LinkedHashSet<>();

    public AutoCloseable observeCapture(Runnable observer) {
        captureObservers.add(observer);
        return () -> captureObservers.remove(observer);
    }

    private void captureChanged() {
        for (Runnable observer : new java.util.ArrayList<>(captureObservers)) observer.run();
    }

    public UUID draftId() {
        return draftId;
    }

    public String captureName() {
        return captureName;
    }

    public String coordinate(int corner, int axis) {
        return coordinates[corner][axis];
    }

    public CaptureState captureState() {
        return captureState;
    }

    public String captureStatus() {
        return captureStatus;
    }

    public boolean draftCurrent(UUID id) {
        Minecraft mc = Minecraft.getMinecraft();
        return draftWorld != null && draftId.equals(id)
            && mc.theWorld == draftWorld
            && mc.thePlayer == draftPlayer
            && draftPlayer != null
            && draftPlayer.dimension == dimension;
    }

    /** 原始输入归工具草稿；只有整个范围合法才发布供世界预览使用的已接受角点。 */
    public void editCapture(UUID id, String[][] values, String name, boolean composing) {
        if (!draftCurrent(id) || captureState != CaptureState.EDITING)
            throw new IllegalStateException(ToolText.text("draft_changed"));
        for (int corner = 0; corner < 2; corner++)
            for (int axis = 0; axis < 3; axis++) coordinates[corner][axis] = values[corner][axis];
        captureName = name;
        captureComposing = composing;
        if (!composing && regionProblem().isEmpty()) {
            first = parseCorner(0);
            second = parseCorner(1);
        }
    }

    private long[] parseCorner(int corner) {
        return new long[] { Long.parseLong(coordinates[corner][0]), Long.parseLong(coordinates[corner][1]),
            Long.parseLong(coordinates[corner][2]) };
    }

    public String regionProblem() {
        if (!draftCurrent(draftId)) return ToolText.text("scene_changed");
        try {
            for (int corner = 0; corner < 2; corner++) for (int axis = 0; axis < 3; axis++) {
                String problem = coordinateProblem(axis, coordinates[corner][axis]);
                if (!problem.isEmpty()) return problem;
            }
            long[] a = parseCorner(0), b = parseCorner(1);
            for (int axis = 0; axis < 3; axis++) {
                Math.addExact(Math.subtractExact(Math.max(a[axis], b[axis]), Math.min(a[axis], b[axis])), 1);
            }
            return "";
        } catch (NumberFormatException error) {
            return ToolText.text("integers");
        } catch (ArithmeticException error) {
            return ToolText.text("overflow");
        }
    }

    public String coordinateProblem(int axis, String value) {
        if (!draftCurrent(draftId)) return ToolText.text("scene_invalid");
        try {
            long coordinate = Long.parseLong(value);
            long limit = axis == 1 ? draftWorld.getHeight() : Selection.LIMIT;
            return (axis == 1 ? (coordinate < 0 || coordinate >= limit) : (coordinate < -limit || coordinate > limit))
                ? ToolText.text("bounds")
                : "";
        } catch (NumberFormatException error) {
            return ToolText.text("integer");
        }
    }

    public String nameProblem(String value) {
        if (value.trim()
            .isEmpty()) return ToolText.text("name_required");
        if (value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 4096)
            return ToolText.text("name_bytes") + 4096;
        for (int at = 0; at < value.length();) {
            int cp = value.codePointAt(at);
            at += Character.charCount(cp);
            if (Character.isISOControl(cp)) return ToolText.text("name_control");
        }
        return "";
    }

    public String captureProblem() {
        if (captureComposing) return ToolText.text("composing");
        String problem = regionProblem();
        if (!problem.isEmpty()) return problem;
        return nameProblem(captureName);
    }

    public String captureDimensions() {
        String problem = regionProblem();
        if (!problem.isEmpty()) return problem;
        long[] a = parseCorner(0), b = parseCorner(1);
        StringBuilder result = new StringBuilder(ToolText.text("size_prefix"));
        for (int axis = 0; axis < 3; axis++) {
            if (axis > 0) result.append(" × ");
            result.append(Math.addExact(Math.subtractExact(Math.max(a[axis], b[axis]), Math.min(a[axis], b[axis])), 1));
        }
        return result.toString();
    }

    private UUID captureId;

    public ToolController(ClientRuntime runtime) {
        this.runtime = runtime;
        movement = new InstanceMovement(runtime);
    }

    public static final class Selection {

        public static final long LIMIT = 29999999L;
        public final long[] first, second;

        Selection(long[] first, long[] second) {
            this.first = first == null ? null : first.clone();
            this.second = second == null ? null : second.clone();
        }
    }

    private Selection cachedSelection = new Selection(null, null);

    Selection snapshot(long[] a, long[] b) {
        if (!java.util.Arrays.equals(cachedSelection.first, a) || !java.util.Arrays.equals(cachedSelection.second, b))
            cachedSelection = new Selection(a, b);
        return cachedSelection;
    }

    public Selection selection() {
        return snapshot(first, second);
    }

    public void setCorner(int index, long x, long y, long z) {
        if (index < 0 || index > 1) throw new IllegalArgumentException("非法角点");
        long[] point = { x, y, z };
        if (index == 0) first = point;
        else second = point;
        for (int axis = 0; axis < 3; axis++) coordinates[index][axis] = Long.toString(point[axis]);
        runtime.toolMotion().play(index == 0 ? ToolAction.FIRST : ToolAction.SECOND);
    }

    public void reselect(int index) {
        if (index < 0 || index > 1) throw new IllegalArgumentException("非法角点");
        picking = index;
    }

    public void restart() {
        first = null;
        second = null;
        picking = -1;
        draftId = UUID.randomUUID();
        captureName = "";
        captureComposing = false;
        captureState = CaptureState.EDITING;
        captureStatus = "";
        captureId = null;
        for (String[] corner : coordinates) java.util.Arrays.fill(corner, "");
    }

    public UUID captureId() {
        return captureId;
    }

    public void captureSelection() {
        if (captureState != CaptureState.EDITING) throw new IllegalStateException(ToolText.text("submitted"));
        String problem = captureProblem();
        if (!problem.isEmpty()) throw new IllegalArgumentException(problem);
        ToolSession session = runtime.session();
        if (session == null || !session.ready()) throw new IllegalStateException(sessionProblem(session));
        final UUID submitted = draftId;
        captureState = CaptureState.WAITING;
        captureStatus = ToolText.text("capture_waiting");
        captureChanged();
        try {
            session.capture(dimension, parseCorner(0), parseCorner(1), captureName, result -> runtime.post(() -> {
                if (runtime.session() != session || !session.active() || !draftCurrent(submitted)) return;
                if (result.success()) {
                    captureId = result.value;
                    captureState = CaptureState.ACCEPTED;
                    captureStatus = ToolText.text("capture_accepted");
                    runtime.toolMotion().play(ToolAction.CAPTURE);
                } else {
                    captureState = CaptureState.EDITING;
                    captureStatus = result.error;
                }
                captureChanged();
            }));
        } catch (IllegalStateException error) {
            captureState = CaptureState.EDITING;
            captureStatus = error.getMessage();
            captureChanged();
            throw error;
        }
    }

    public void disconnected() {
        runtime.toolMotion().resetLocal();
        stopSurvey();
        movement.cancel();
        dimension = Integer.MIN_VALUE;
        draftWorld = null;
        draftPlayer = null;
        restart();
    }

    public void tick() {
        movement.tick();
        Minecraft mc = Minecraft.getMinecraft();
        // 背包和暂停菜单只暂时接管输入。回到世界且原会话仍有效时，才把已完成的结果交给下一页。
        if (survey != null && !survey.current(mc, runtime.session())) stopSurvey();
        else if (drawing() && mc.currentScreen == null && survey.placement().handOff()) stopSurvey();
        if (mc.theWorld != draftWorld || mc.thePlayer != draftPlayer
            || mc.thePlayer != null && mc.thePlayer.dimension != dimension) {
            stopSurvey();
            runtime.toolMotion().resetLocal();
            restart();
            draftWorld = mc.theWorld;
            draftPlayer = mc.thePlayer;
            dimension = mc.thePlayer == null ? Integer.MIN_VALUE : mc.thePlayer.dimension;
        }
    }

    public void use(ArchitectTools.Kind kind) {
        // 原版物品回调不在 UILib 状态域内；输入边界统一进入域，切屏仍由原队列执行。
        runtime.uiDomain().execute(() -> useInDomain(kind));
    }

    private void useInDomain(ArchitectTools.Kind kind) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || mc.theWorld == null || mc.currentScreen != null) return;
        tick();
        if (movement.active()) {
            movement.submit();
            return;
        }
        ToolSession session = runtime.session();
        if (session == null || !session.ready()) {
            ClientRuntime.tell(sessionProblem(session));
            return;
        }
        if (survey != null) {
            MovingObjectPosition hit = ToolReach.hit(mc);
            if (survey.use(mc, hit)) stopSurvey();
            return;
        }
        if (kind == ArchitectTools.Kind.CAPTURE) {
            select(mc);
            return;
        }
        if (kind == ArchitectTools.Kind.INTERACT) {
            interact(mc, session);
            return;
        }
        if (kind == ArchitectTools.Kind.MODEL) {
            ToolPanels.openModel(runtime, ToolReach.hit(mc));
            return;
        }
        ToolPanels.openLibrary(runtime, placementTarget(), look());
    }

    private void interact(Minecraft mc, ToolSession session) {
        Vec3 eye = mc.thePlayer.getPosition(1);
        double reach = mc.playerController.getBlockReachDistance();
        MovingObjectPosition hit = mc.thePlayer.rayTrace(reach, 1);
        double blockDistance = hit != null && hit.typeOfHit == MovingObjectPosition.MovingObjectType.BLOCK
            ? eye.distanceTo(hit.hitVec)
            : reach;
        UUID instance = ClientInstancePicking.pick(session.instances(), runtime.workspace(), mc.thePlayer.dimension,
            eye, mc.thePlayer.getLook(1), reach, blockDistance);
        if (instance == null) {
            // 可视条件约束世界点选；隐藏实例通过既有实例列表重新进入工作台。
            ToolPanels.openInstances(runtime, placementTarget(), look());
            return;
        }
        ToolPanels.openInstance(runtime, instance);
    }

    public static String sessionProblem(ToolSession session) {
        if (session != null && !session.problem()
            .isEmpty()) return session.problem();
        if (session == null || !session.active()) return ToolText.text("disabled");
        return ToolText.text("preparing");
    }

    public long[] placementTarget() {
        return aim();
    }

    public double[] look() {
        net.minecraft.entity.player.EntityPlayer player = Minecraft.getMinecraft().thePlayer;
        // 精确竖直视线归零水平分量，使几何核心按竖直分支对齐。
        if (player.rotationPitch >= 90) return new double[] { 0, -1, 0 };
        if (player.rotationPitch <= -90) return new double[] { 0, 1, 0 };
        Vec3 look = player.getLook(1);
        return new double[] { look.xCoord, look.yCoord, look.zCoord };
    }

    private void select(Minecraft mc) {
        if (picking < 0 && first != null && second != null) {
            ToolPanels.openSelection(runtime, this);
            return;
        }
        long[] point = aim();
        if (picking >= 0) {
            setCorner(picking, point[0], point[1], point[2]);
            picking = -1;
            ToolPanels.openSelection(runtime, this);
        } else if (first == null) {
            setCorner(0, point[0], point[1], point[2]);
            ClientRuntime.tell(ToolText.text("corner_a_selected", point[0], point[1], point[2]));
        } else {
            setCorner(1, point[0], point[1], point[2]);
            ToolPanels.openSelection(runtime, this);
        }
    }

    private long[] aim() {
        return ToolReach.target(Minecraft.getMinecraft());
    }

    public Selection previewSelection() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer == null || mc.thePlayer.dimension != dimension) return snapshot(null, null);
        if (first == null && picking < 0) return snapshot(aim(), null);
        if (first != null && (second == null || picking == 1)) return snapshot(first, aim());
        if (picking == 0) return snapshot(aim(), second);
        return selection();
    }
}
