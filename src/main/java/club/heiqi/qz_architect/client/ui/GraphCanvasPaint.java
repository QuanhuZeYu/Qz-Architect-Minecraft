package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import club.heiqi.qz_architect.client.ui.GraphCanvas.Camera;
import club.heiqi.qz_architect.client.ui.GraphCanvas.Hit;
import club.heiqi.qz_architect.client.ui.GraphCanvas.Part;
import club.heiqi.qz_architect.client.ui.GraphGesture.Frame;
import club.heiqi.qz_architect.client.ui.GraphGesture.Mode;
import club.heiqi.qz_architect.core.model.ModelGraph;
import club.heiqi.qz_architect.core.model.ModelGraph.Node;
import club.heiqi.qz_architect.core.model.ModelOp;
import club.heiqi.qz_architect.core.model.ModelOp.Kind;
import club.heiqi.qz_architect.core.model.ModelOp.Socket;
import club.heiqi.uilib.ui.scene.control.SceneAppearance.Palette;
import club.heiqi.uilib.ui.scene.control.SceneControlMetrics;
import club.heiqi.uilib.ui.scene.geometry.SceneClipRegion;
import club.heiqi.uilib.ui.scene.geometry.SceneMesh;
import club.heiqi.uilib.ui.scene.geometry.ScenePath;
import club.heiqi.uilib.ui.scene.geometry.SceneShape;
import club.heiqi.uilib.ui.scene.geometry.SceneStroke;
import club.heiqi.uilib.ui.scene.geometry.SceneTransform;
import club.heiqi.uilib.ui.scene.layout.LayoutBox;
import club.heiqi.uilib.ui.scene.paint.PaintCommand;
import club.heiqi.uilib.ui.scene.paint.PaintPlan;
import club.heiqi.uilib.ui.scene.paint.PaintPlanBuilder;
import club.heiqi.uilib.ui.scene.paint.ScenePaintShapes;
import club.heiqi.uilib.ui.scene.text.FontStyle;
import club.heiqi.uilib.ui.scene.text.SceneTextMeasurer;
import club.heiqi.uilib.ui.scene.text.TextLayout;
import club.heiqi.uilib.ui.scene.text.TextPolicy;
import club.heiqi.uilib.ui.scene.text.TextStyle;

import static club.heiqi.qz_architect.client.ui.GraphCanvas.*;

/** 一次图、语言或主题变化生成一份呈现。节点排字与连线网格在平移和缩放时复用。 */
final class GraphCanvasPaint {
    private static final double MIN_TEXT_SCALE = .625;
    private static final double ERROR = .12;
    private static final int RADIUS = 13;
    private static final SceneMesh HEADER_SHAPE = ScenePath.builder().moveTo(0, HEADER)
        .lineTo(0, RADIUS).cubicTo(0, 5, 5, 0, RADIUS, 0).lineTo(WIDTH - RADIUS, 0)
        .cubicTo(WIDTH - 5, 0, WIDTH, 5, WIDTH, RADIUS).lineTo(WIDTH, HEADER).close().build().fillMesh(ERROR);
    private static final int GRID_TILE = 16;
    private static final SceneMesh DOTS = dotTile();
    private static final SceneStroke WIRE = new SceneStroke(3);
    private static final SceneStroke GUIDE = new SceneStroke(1.5);
    private static final SceneMesh RING = ScenePath.ellipse(0, 0, 10, 10).strokeMesh(GUIDE, ERROR);
    private static final SceneMesh CLEAR = ScenePath.builder().moveTo(-6, -6).lineTo(6, 6)
        .moveTo(-6, 6).lineTo(6, -6).build().strokeMesh(new SceneStroke(2), ERROR);
    private static final SceneMesh ROUND = ScenePath.ellipse(0, 0, 6, 6).fillMesh(ERROR);
    private static final SceneMesh DIAMOND = ScenePath.builder().moveTo(0, -7).lineTo(7, 0)
        .lineTo(0, 7).lineTo(-7, 0).close().build().fillMesh(ERROR);
    private final Palette palette;
    private final double em;
    private final List<Card> cards = new ArrayList<>();
    private final List<Link> links = new ArrayList<>();
    private TextStyle title, label;
    private double textScale;
    private double left = Double.POSITIVE_INFINITY, top = Double.POSITIVE_INFINITY;
    private double right = Double.NEGATIVE_INFINITY, bottom = Double.NEGATIVE_INFINITY;
    private long metrics;
    private PaintPlan prepared;
    private SceneTransform previousView;
    private LayoutBox previousBox;
    private Node previousFocus;
    private Frame previousDrag;
    private Hit previousPort, previousHover;
    private Set<Integer> previousSelection;
    private int previousOpacity;

    GraphCanvasPaint(ModelGraph graph, Actions actions, Palette theme) {
        palette = theme;
        em = theme.textStyle.logicalEm / 16;
        for (Node node : graph.operations) {
            cards.add(new Card(node, actions, node.id == graph.output));
            left = Math.min(left, node.x);
            top = Math.min(top, node.y);
            right = Math.max(right, (double) node.x + WIDTH);
            bottom = Math.max(bottom, (double) node.y + height(node));
            int index = 0;
            for (Socket socket : node.sockets()) {
                Integer source = node.inputs.get(socket.key);
                if (source != null && !graph.node(source).op.variable()
                    && graph.node(source).op != ModelOp.BLOCK_VALUE) {
                    Node from = graph.node(source);
                    links.add(new Link(from, node, index));
                    // 回接曲线可能超出两端节点；适配范围包含控制点的凸包。
                    double start = (double) from.x + WIDTH;
                    double arm = arm(start, node.x);
                    left = Math.min(left, node.x - arm);
                    right = Math.max(right, start + arm);
                }
                index++;
            }
        }
    }

    Camera fit(LayoutBox box, Node focus, boolean overview) {
        double zoom = Math.min(scale(box, right - left, bottom - top), overview ? 1.25 * em : 1);
        // 初开小图同一字号档内优先看全，长图仍聚焦当前节点。手动相机不经过这里。
        double readable = .75 * em;
        if (overview || zoom >= readable || zoom >= MIN_TEXT_SCALE && fontScale(zoom) == fontScale(readable)) {
            return new Camera((left + right) * .5, (top + bottom) * .5, zoom, focus);
        }
        zoom = Math.min(readable, scale(box, WIDTH, height(focus)));
        double x = center(left, right, focus.x + WIDTH * .5, box.width / zoom);
        double y = center(top, bottom, focus.y + height(focus) * .5, box.height / zoom);
        return new Camera(x, y, zoom, focus);
    }

    private static double fontScale(double zoom) {
        return Math.round(zoom * 8) / 8.0;
    }

    private static double center(double low, double high, double focus, double span) {
        if (high - low <= span) {
            return (low + high) * .5;
        }
        double half = span * .5 - 16;
        return Math.max(low + half, Math.min(high - half, focus));
    }

    void prepare(SceneTextMeasurer text, long revision, LayoutBox box, SceneTransform view, Node focus,
        Set<Integer> selection, Frame drag, Hit pending, Hit hover, int opacity) {
        // 兄弟控件的重绘也可能触发收集；画布未变时直接复用不可变计划。
        if (prepared != null && revision == metrics && view.equals(previousView)
            && box.x == previousBox.x && box.y == previousBox.y
            && box.width == previousBox.width && box.height == previousBox.height
            && focus == previousFocus && drag == previousDrag && pending == previousPort
            && previousSelection == selection && previousHover == hover && previousOpacity == opacity) {
            return;
        }
        PaintPlanBuilder result = new PaintPlanBuilder();
        SceneClipRegion clip = SceneClipRegion.rectangle(box);
        ScenePaintShapes.rounded(result, box, box, PanelSurface.layer(palette.canvas, opacity),
            palette.source.metrics(SceneControlMetrics.Kind.CARD).radius);
        // 字形按字号档位复用，留给标题和端口的宽度按实际屏幕像素计算。
        // 用真实倍率抵消画布缩放，避免同档内的文字再次被拉伸。远景保持最小字号后随节点缩小。
        double nextScale = Math.max(MIN_TEXT_SCALE, view.a);
        if (nextScale != textScale) {
            textScale = nextScale;
            double fontScale = fontScale(textScale);
            if (label == null || label.logicalEm != 16 * fontScale) {
                title = palette.textStyle.withEm((float) (18 * fontScale)).withColor(palette.text)
                    .withFontStyle(new FontStyle(600, FontStyle.Posture.NORMAL));
                label = palette.textStyle.withEm((float) (16 * fontScale)).withColor(palette.text);
            }
            for (Card card : cards) {
                card.plan = null;
            }
        }
        grid(result, box, view);
        for (Link link : links) {
            link.draw(result, box, view, drag);
        }
        Set<Integer> ids = drag == null ? selection : drag.ids;
        int active = drag != null ? drag.focus(focus.id) : focus.id;
        Hit over = drag == null ? hover : drag.target;
        Card front = null;
        for (Card card : cards) {
            if (revision != metrics) {
                card.plan = null;
            }
            if (card.node.id == active) {
                front = card;
            } else {
                card.draw(result, text, box, view, clip, false, drag, ids, pending, over);
            }
        }
        metrics = revision;
        if (front != null) {
            front.draw(result, text, box, view, clip, true, drag, ids, pending, over);
        }
        if (pending != null) preview(result, box, view, pending, drag, hover);
        guides(result, box, view, drag);
        previousSelection = selection;
        previousOpacity = opacity;
        previousHover = hover;
        prepared = result.build();
        previousBox = box;
        previousView = view;
        previousFocus = focus;
        previousDrag = drag;
        previousPort = pending;
    }

    void paint(PaintPlanBuilder target) {
        for (PaintCommand command : prepared.commands()) {
            target.add(command);
        }
    }

    private void grid(PaintPlanBuilder result, LayoutBox box, SceneTransform view) {
        double step = ROW * view.a;
        while (step < 22) {
            step *= 2;
        }
        double x0 = box.x + (view.tx - box.x) % step;
        double y0 = box.y + (view.ty - box.y) % step;
        double stride = step * GRID_TILE;
        for (double y = y0; y < box.y + box.height; y += stride) {
            for (double x = x0; x < box.x + box.width; x += stride) {
                SceneTransform tile = SceneTransform.of(step, 0, 0, step, x, y);
                result.add(PaintCommand.path(DOTS.transformed(tile), box, palette.dark ? 0xff383f49 : 0xffb3becb));
            }
        }
    }

    // 点阵只在初始化时细分一次，平移、缩放只变换可见瓦片。
    private static SceneMesh dotTile() {
        ScenePath.Builder path = ScenePath.builder();
        for (int y = 0; y < GRID_TILE; y++) {
            for (int x = 0; x < GRID_TILE; x++) {
                path.moveTo(x - .035, y - .035).lineTo(x + .035, y - .035)
                    .lineTo(x + .035, y + .035).lineTo(x - .035, y + .035).close();
            }
        }
        return path.build().fillMesh(ERROR);
    }

    private static double arm(double x, double endX) {
        return Math.max(38, Math.abs(endX - x) * .48);
    }

    private static SceneMesh curve(double x, double y, double endX, double endY) {
        double arm = arm(x, endX);
        return ScenePath.builder().moveTo(x, y).cubicTo(x + arm, y, endX - arm, endY, endX, endY)
            .build().strokeMesh(WIRE, ERROR);
    }

    private final class Link {
        final Node from, to;
        final int row;
        SceneMesh cached;

        Link(Node from, Node to, int row) {
            this.from = from;
            this.to = to;
            this.row = row;
        }

        void draw(PaintPlanBuilder result, LayoutBox box, SceneTransform view, Frame drag) {
            boolean a = drag != null && drag.moves(from);
            boolean b = drag != null && drag.moves(to);
            double x = (double) from.x + WIDTH + (a ? drag.dx : 0);
            double y = (double) from.y + OUTPUT_Y + (a ? drag.dy : 0);
            double u = to.x + (b ? drag.dx : 0);
            double v = (double) to.y + inputY(row) + (b ? drag.dy : 0);
            double arm = arm(x, u);
            if (!visible(box, view, Math.min(x, u - arm), Math.min(y, v) - 2,
                Math.max(x + arm, u), Math.max(y, v) + 2)) {
                return;
            }
            SceneMesh path = cached;
            if (a || b || path == null) {
                path = curve(x, y, u, v);
                if (!a && !b) {
                    cached = path;
                }
            }
            result.add(PaintCommand.path(path.transformed(view), box, color(from.kind())));
        }
    }

    private void guides(PaintPlanBuilder result, LayoutBox box, SceneTransform view, Frame frame) {
        if (frame == null) return;
        if (frame.gesture.mode == Mode.BOX && frame.moved) {
            double x = view.x(frame.gesture.x, frame.gesture.y);
            double y = view.y(frame.gesture.x, frame.gesture.y);
            double dx = frame.dx * view.a;
            double dy = frame.dy * view.a;
            if (Math.abs(dx) < 1 || Math.abs(dy) < 1) return;
            ScenePath path = ScenePath.rectangle(x + Math.min(dx, 0), y + Math.min(dy, 0), Math.abs(dx), Math.abs(dy));
            result.add(PaintCommand.path(path.fillMesh(ERROR), box, 0x26629fea));
            result.add(PaintCommand.path(path.strokeMesh(GUIDE, ERROR), box, palette.accent));
        }
        if (Double.isFinite(frame.guideX)) {
            int x = (int) Math.round(view.x(frame.guideX, 0));
            result.add(PaintCommand.rect(new LayoutBox(x, box.y, 1, box.height), box, palette.accent));
        }
        if (Double.isFinite(frame.guideY)) {
            int y = (int) Math.round(view.y(0, frame.guideY));
            result.add(PaintCommand.rect(new LayoutBox(box.x, y, box.width, 1), box, palette.accent));
        }
    }

    private void preview(PaintPlanBuilder result, LayoutBox box, SceneTransform view, Hit hit, Frame drag, Hit hover) {
        boolean out = hit.part == Part.OUTPUT;
        double x = (double) hit.node.x + (out ? WIDTH : 0);
        double y = (double) hit.node.y + (out ? OUTPUT_Y : inputY(hit.index));
        int tint = color(out ? hit.node.kind() : hit.socket().kind);
        boolean dragging = drag != null && drag.gesture.mode == Mode.LINK;
        Hit target = dragging ? drag.target : hover;
        boolean valid = hit.compatible(target);
        if (valid || dragging && drag.moved) {
            double u = valid ? (double) target.node.x + (out ? 0 : WIDTH) : drag.gesture.x + drag.dx;
            double v = valid ? (double) target.node.y + (out ? inputY(target.index) : OUTPUT_Y) : drag.gesture.y + drag.dy;
            SceneMesh wire = out ? curve(x, y, u, v) : curve(u, v, x, y);
            int line = target != null && !valid && !target.same(hit) ? palette.error : tint;
            result.add(PaintCommand.path(wire.transformed(view), box, line));
        }
        ring(result, box, view, x, y, tint);
        if (target != null && target.port() && !target.same(hit)) {
            boolean input = target.part == Part.INPUT;
            ring(result, box, view, (double) target.node.x + (input ? 0 : WIDTH),
                (double) target.node.y + (input ? inputY(target.index) : OUTPUT_Y), valid ? palette.accent : palette.error);
        }
    }

    private static void ring(PaintPlanBuilder result, LayoutBox box, SceneTransform view, double x, double y, int tint) {
        SceneTransform position = view.multiply(SceneTransform.translation(x, y));
        result.add(PaintCommand.path(RING.transformed(position), box, tint));
    }

    private static boolean visible(LayoutBox box, SceneTransform view, double x, double y, double u, double v) {
        return view.x(x, y) < box.x + box.width && view.y(x, y) < box.y + box.height
            && view.x(u, v) > box.x && view.y(u, v) > box.y;
    }

    private final class Card {
        final Node node;
        final String name;
        final String[] ports, values;
        final boolean output;
        PaintPlan plan;
        int state;

        Card(Node node, Actions actions, boolean output) {
            this.node = node;
            this.output = output;
            name = actions.title(node);
            ports = new String[node.sockets().size()];
            values = new String[ports.length];
            for (int i = 0; i < ports.length; i++) {
                Socket socket = node.sockets().get(i);
                ports[i] = actions.port(node, socket);
                values[i] = actions.portValue(node, socket);
            }
        }

        void draw(PaintPlanBuilder result, SceneTextMeasurer text, LayoutBox box, SceneTransform view,
            SceneClipRegion clip, boolean active, Frame drag, Set<Integer> ids, Hit pending, Hit over) {
            boolean moving = drag != null && drag.moves(node);
            double x = node.x + (moving ? drag.dx : 0);
            double y = node.y + (moving ? drag.dy : 0);
            if (!visible(box, view, x - 12, y - 6, x + WIDTH + 12, y + height(node) + 7)) return;
            boolean hovered = over != null && over.node == node;
            int next = ids.contains(node.id) ? (active ? 3 : 2) : hovered ? 1 : 0;
            if (plan == null || state != next) {
                state = next;
                plan = layout(text);
            }
            SceneTransform transform = view.multiply(SceneTransform.translation(x, y));
            result.addTransformed(plan, transform, clip);
            if (pending != null && pending.node != node) {
                if (pending.part == Part.INPUT && pending.socket().kind == node.kind()) {
                    ring(result, box, transform, WIDTH, OUTPUT_Y, color(node.kind()));
                } else if (pending.part == Part.OUTPUT && !node.op.readsVariable()) {
                    for (int i = 0; i < ports.length; i++) {
                        if (node.sockets().get(i).kind == pending.node.kind()) {
                            ring(result, box, transform, 0, inputY(i), color(pending.node.kind()));
                        }
                    }
                }
            } else if (pending == null && hovered) {
                if (over.part == Part.CLEAR) ring(result, box, transform, CLEAR_X, inputY(over.index), palette.error);
                if (over.part == Part.INPUT) ring(result, box, transform, 0, inputY(over.index), palette.accent);
                if (over.part == Part.OUTPUT) ring(result, box, transform, WIDTH, OUTPUT_Y, palette.accent);
            }
        }

        PaintPlan layout(SceneTextMeasurer text) {
            PaintPlanBuilder body = new PaintPlanBuilder();
            int height = height(node);
            int accent = node.op == ModelOp.BLUEPRINT ? color(Kind.MATERIAL) : color(node.kind());
            int handle = palette.dark ? 0xffffb563 : 0xff9a4c08;
            int outline = state == 3 ? handle : state == 2 ? palette.accent : state == 1 ? palette.muted : palette.border;
            int border = state >= 2 ? 2 : 1;
            rounded(body, -2, 3, WIDTH + 4, height + 3, RADIUS + 2, palette.dark ? 0x42000000 : 0x1c0f1c2a);
            rounded(body, -border, -border, WIDTH + border * 2, height + border * 2, RADIUS + border, outline);
            rounded(body, 0, 0, WIDTH, height, RADIUS, palette.surface);
            body.add(PaintCommand.path(HEADER_SHAPE, null, translucent(output ? handle : accent)));
            rounded(body, 9, 10, 4, HEADER - 20, 2, output ? handle : accent);
            caption(body, text, name, title, 19, OUTPUT_Y, WIDTH - 32, false);
            port(body, WIDTH, OUTPUT_Y, node.kind());
            for (int i = 0; i < ports.length; i++) {
                Socket socket = node.sockets().get(i);
                int y = inputY(i);
                boolean linked = node.inputs.containsKey(socket.key);
                String value = values[i];
                boolean removable = linked && value == null;
                int end = removable ? CLEAR_X - 14 : WIDTH - 10;
                if (removable) {
                    body.add(PaintCommand.path(CLEAR.transformed(SceneTransform.translation(CLEAR_X, y)), null,
                        palette.muted));
                } else if (value != null) {
                    // 同名字块靠末尾的变体编号区分。按实际字体测量，读取节点整行只显示值。
                    boolean read = node.op.readsVariable();
                    int available = read ? WIDTH - 20 : end - 20 - Math.min(64, width(text, ports[i], label));
                    int space = Math.min(available, Math.max(36, width(text, value, label) + 12));
                    int x = read ? (WIDTH - space) / 2 : end - space;
                    rounded(body, x, y - 11, space, 22, 8, palette.canvas);
                    caption(body, text, value, label, x + 5, y, space - 10, true);
                    if (read) continue;
                    end = x - 6;
                }
                caption(body, text, ports[i], label, 14, y, end - 14, false);
                if (!node.op.readsVariable()) port(body, 0, y, socket.kind);
            }
            return body.build();
        }
    }

    private int width(SceneTextMeasurer text, String value, TextStyle style) {
        int pixels = text.layout(value, style, (int) Math.ceil(WIDTH * textScale), TextPolicy.SINGLE_LINE).width;
        return (int) Math.ceil(pixels / textScale);
    }

    private static TextLayout fit(SceneTextMeasurer text, String value, TextStyle style, int width) {
        TextLayout line = text.layout(value, style, width, TextPolicy.SINGLE_LINE);
        if (line.width <= width || line.lines().isEmpty()) return line;
        String tail = "…";
        int room = width - text.layout(tail, style, width, TextPolicy.SINGLE_LINE).width;
        int end = 0;
        for (TextLayout.Cluster cluster : line.lines().get(0).clusters()) {
            if (cluster.x + cluster.advance > room) break;
            end = Math.max(end, cluster.sourceEnd);
        }
        return text.layout(value.substring(0, end) + tail, style, width, TextPolicy.SINGLE_LINE);
    }

    private void caption(PaintPlanBuilder body, SceneTextMeasurer text, String value, TextStyle style,
        int x, int y, int width, boolean center) {
        int pixels = (int) Math.round(width * textScale);
        TextLayout line = fit(text, value, style, pixels);
        int left = center ? Math.max(0, (pixels - line.width) / 2) : 0;
        LayoutBox at = new LayoutBox(left, -line.height / 2, line.width, line.height);
        PaintPlanBuilder caption = new PaintPlanBuilder();
        caption.add(PaintCommand.text(at, null, line));
        SceneTransform position = SceneTransform.of(1 / textScale, 0, 0, 1 / textScale, x, y);
        body.addTransformed(caption.build(), position, SceneClipRegion.rectangle(new LayoutBox(x, y - ROW / 2, width, ROW)));
    }

    private static void rounded(PaintPlanBuilder body, int x, int y, int width, int height, int radius, int color) {
        SceneMesh mesh = SceneShape.roundRect(radius).resolve(width, height, ERROR);
        body.add(PaintCommand.path(mesh.transformed(SceneTransform.translation(x, y)), null, color));
    }

    private void port(PaintPlanBuilder body, int x, int y, Kind kind) {
        SceneMesh pin = kind.scalar() ? DIAMOND : ROUND;
        body.add(PaintCommand.path(pin.transformed(SceneTransform.of(1.3, 0, 0, 1.3, x, y)), null, palette.canvas));
        body.add(PaintCommand.path(pin.transformed(SceneTransform.translation(x, y)), null, color(kind)));
    }

    private static int translucent(int color) {
        return 0x30000000 | (color & 0xffffff);
    }

    private int color(Kind kind) {
        switch (kind) {
            case GEOMETRY:
                return palette.dark ? 0xff5fe1bb : 0xff087764;
            case PATH:
                return palette.dark ? 0xff82caff : 0xff1265ac;
            case POINTS:
                return palette.dark ? 0xff98dc87 : 0xff48751d;
            case MATERIAL:
                return palette.dark ? 0xfff6bf70 : 0xff965308;
            case NUMBER:
                return palette.dark ? 0xffc798ff : 0xff7641bb;
            case BOOLEAN:
                return palette.dark ? 0xfffa98be : 0xffaf306e;
            default:
                throw new AssertionError(kind);
        }
    }
}
