package club.heiqi.qz_architect.client.ui;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import club.heiqi.qz_architect.core.model.ModelCurve;
import club.heiqi.qz_architect.core.model.ModelShape;
import club.heiqi.qz_architect.core.model.PavingPattern;
import club.heiqi.qz_architect.core.model.RoadFootprint;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import club.heiqi.uilib.ui.reactive.ReadableSignal;
import club.heiqi.uilib.ui.reactive.Signal;
import club.heiqi.uilib.ui.scene.edit.SceneEditState;
import club.heiqi.uilib.ui.scene.host.ScenePageContext;

/** 一份建模草稿可以多次回到世界选点。输入状态与界面节点分离，只解析当前形体的有效字段。 */
final class ModelParameters {

    enum Dimension {
        WIDTH("model_width", 9),
        DEPTH("model_depth", 7),
        LENGTH("model_length", 9),
        RADIUS("model_radius", 3),
        HEIGHT("model_height", 5),
        THICKNESS("model_thickness", 1),
        SHELL("model_shell", 1),
        ROAD_WIDTH("model_road_width", 5),
        BORDER("model_border_width", 0),
        SCALE("model_scale", 1),
        RISE("model_rise", 0);

        final String label;
        final int initial;

        Dimension(String label, int initial) {
            this.label = label;
            this.initial = initial;
        }
    }

    enum Form {
        FLOOR("model_floor", Dimension.WIDTH, Dimension.DEPTH, Dimension.THICKNESS, Dimension.SCALE),
        ROAD("model_road", Dimension.ROAD_WIDTH, Dimension.BORDER, Dimension.THICKNESS),
        WALL("model_wall", Dimension.LENGTH, Dimension.HEIGHT, Dimension.THICKNESS),
        CYLINDER("model_cylinder", Dimension.RADIUS, Dimension.HEIGHT, Dimension.SHELL);

        final String label;
        final Dimension[] dimensions;

        Form(String label, Dimension... dimensions) {
            this.label = label;
            this.dimensions = dimensions;
        }
    }

    enum Anchor {
        CENTER(0, 0),
        SOUTH_EAST(1, 1),
        NORTH_EAST(1, -1),
        SOUTH_WEST(-1, 1),
        NORTH_WEST(-1, -1);

        final int x, z;

        Anchor(int x, int z) {
            this.x = x;
            this.z = z;
        }

        String label(PanelText text) {
            if (this == CENTER) return text.text("model_center");
            return (x > 0 ? "+X" : "−X") + (z > 0 ? " +Z" : " −Z");
        }

        static long minimum(long start, int direction, int size) {
            if (direction == 0) return start - size / 2;
            return direction > 0 ? start : start - size + 1;
        }
    }

    private final PanelText text;
    final Map<Dimension, SceneEditState> fields = new EnumMap<>(Dimension.class);
    final Signal<Form> form;
    final Signal<Anchor> anchor;
    final Signal<PavingPattern> pattern;
    final Signal<Boolean> alongZ, hollow;
    final Signal<ModelCurve.Form> curve;
    final Signal<Boolean> closed;
    final Signal<List<long[]>> points;
    long[] start;

    ModelParameters(ReactiveDomain domain, long[] start, PanelText text) {
        this.text = text;
        this.start = start;
        form = domain.signal(Form.FLOOR);
        anchor = domain.signal(Anchor.CENTER);
        pattern = domain.signal(PavingPattern.PLAIN);
        alongZ = domain.signal(false);
        hollow = domain.signal(false);
        curve = domain.signal(ModelCurve.Form.POLYLINE);
        closed = domain.signal(false);
        points = domain.signal(Collections.singletonList(start));
        for (Dimension key : Dimension.values()) {
            fields.put(key, new SceneEditState(domain, Integer.toString(key.initial)));
        }
    }

    void opposite(long[] end) {
        long dx = end[0] - start[0], dz = end[2] - start[2];
        fields.get(Dimension.WIDTH).reset(Long.toString(Math.abs(dx) + 1));
        fields.get(Dimension.DEPTH).reset(Long.toString(Math.abs(dz) + 1));
        for (Anchor option : Anchor.values()) {
            if (option.x == (dx < 0 ? -1 : 1) && option.z == (dz < 0 ? -1 : 1)) anchor.set(option);
        }
    }

    void undoPoint() {
        deletePoint(points.get().size() - 1);
    }

    boolean canDeletePoint(int index) {
        List<long[]> route = points.get();
        return route.size() > 1 && index >= 0 && index < route.size()
            && (index == 0 || index == route.size() - 1 || !Arrays.equals(route.get(index - 1), route.get(index + 1)));
    }

    void deletePoint(int index) {
        if (!canDeletePoint(index)) return;
        List<long[]> route = new ArrayList<>(points.get());
        route.remove(index);
        points.set(Collections.unmodifiableList(route));
    }

    boolean visible(Dimension key) {
        if (key == Dimension.RISE) return true;
        if (key == Dimension.SHELL && !hollow.get()) return false;
        if (key == Dimension.SCALE && pattern.get() == PavingPattern.PLAIN) return false;
        for (Dimension dimension : form.get().dimensions) {
            if (dimension == key) return true;
        }
        return false;
    }

    boolean needsTrim() {
        return form.get() == Form.FLOOR && pattern.get() != PavingPattern.PLAIN
            || form.get() == Form.ROAD && value(Dimension.BORDER) > 0;
    }

    String name() {
        String name = text.text(form.get().label);
        if (form.get() == Form.FLOOR && needsTrim()) name += " · " + patternName(text, pattern.get());
        return name;
    }

    static String patternName(PanelText text, PavingPattern pattern) {
        return text.text("model_pattern_" + pattern.name().toLowerCase(java.util.Locale.ROOT));
    }

    private int value(Dimension key) {
        return parse(fields.get(key).text().get());
    }

    private static int parse(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException invalid) {
            return Integer.MIN_VALUE;
        }
    }

    private static int minimum(Dimension key) {
        if (key == Dimension.RISE) return -RoadFootprint.MAX_SPAN;
        return key == Dimension.BORDER ? 0 : 1;
    }

    private int maximum(Dimension key) {
        switch (key) {
            case SHELL:
                return value(Dimension.RADIUS);
            case ROAD_WIDTH:
                return RoadFootprint.MAX_WIDTH;
            case BORDER:
                return (Math.max(1, value(Dimension.ROAD_WIDTH)) - 1) / 2;
            default:
                return RoadFootprint.MAX_SPAN;
        }
    }

    int clamp(Dimension key, int candidate) {
        int min = minimum(key);
        int max = maximum(key);
        return max < min ? candidate : Math.max(min, Math.min(max, candidate));
    }

    String problem(Dimension key, String text) {
        int min = minimum(key);
        int max = maximum(key);
        int parsed = parse(text);
        return max < min || parsed >= min && parsed <= max ? "" : this.text.text("model_range", min, max);
    }

    private boolean invalid(Dimension key) {
        SceneEditState field = fields.get(key);
        return field.snapshot().get().composing || !problem(key, field.text().get()).isEmpty();
    }

    ReadableSignal<ModelPlacement> placement(ScenePageContext page) {
        // 厚度、升降、选材变化都不需要重新栅格化路径。
        ReadableSignal<RoadFootprint> road = page.domain().computed(page.scope(), () -> {
            if (form.get() != Form.ROAD || invalid(Dimension.ROAD_WIDTH) || invalid(Dimension.BORDER)) return null;
            if (points.get().size() < 2) return null;
            try {
                ModelCurve route = ModelCurve.route(points.get(), curve.get().ordinal(), closed.get());
                return new RoadFootprint(route, value(Dimension.ROAD_WIDTH), value(Dimension.BORDER));
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                // 三点圆弧尚未选齐、共线或弯曲后超出跨度时，允许继续调整。
                return null;
            }
        });
        return page.domain().computed(page.scope(), () -> resolve(road));
    }

    private ModelPlacement resolve(ReadableSignal<RoadFootprint> road) {
        for (Dimension key : form.get().dimensions) {
            if (visible(key) && invalid(key)) return null;
        }
        if (invalid(Dimension.RISE)) return null;
        long y = start[1] + value(Dimension.RISE);
        ModelShape shape;
        Anchor direction = anchor.get();
        switch (form.get()) {
            case FLOOR:
                shape = ModelShape.floor(value(Dimension.WIDTH), value(Dimension.DEPTH), value(Dimension.THICKNESS),
                    pattern.get(), pattern.get() == PavingPattern.PLAIN ? 1 : value(Dimension.SCALE));
                break;
            case ROAD:
                RoadFootprint route = road.get();
                if (route == null) return null;
                shape = ModelShape.road(route, value(Dimension.THICKNESS));
                return new ModelPlacement(shape, route.minX, y, route.minZ);
            case WALL:
                shape = ModelShape.wall(value(Dimension.LENGTH), value(Dimension.HEIGHT), value(Dimension.THICKNESS), alongZ.get());
                break;
            case CYLINDER:
                shape = ModelShape.cylinder(value(Dimension.RADIUS), value(Dimension.HEIGHT), hollow.get() ? value(Dimension.SHELL) : 0);
                direction = Anchor.CENTER;
                break;
            default:
                throw new AssertionError(form.get());
        }
        return new ModelPlacement(shape, Anchor.minimum(start[0], direction.x, shape.sizeX), y,
            Anchor.minimum(start[2], direction.z, shape.sizeZ));
    }
}
