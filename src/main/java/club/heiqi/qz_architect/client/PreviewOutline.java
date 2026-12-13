package club.heiqi.qz_architect.client;

import club.heiqi.qz_architect.client.appearance.AppearanceMesh;

/** 仅用于地形远景。用已解释模型的包围盒和各侧材质采样保留外形，坐标与拾取仍归原格。 */
final class PreviewOutline {

    private PreviewOutline() {}

    /** 简单外观保留原样，避免为少量面损失斜坡、薄板等细节。 */
    static boolean worthwhile(AppearanceMesh model) {
        return model.getQuadCount() > 2 * PreviewPart.CELL_FACES;
    }

    static AppearanceMesh simplify(AppearanceMesh source, int[][] corners) {
        // 与现有六面绕序一致：下、上、北、南、西、东。每侧只采样一个原面，不跨图集精灵插值。
        int[] extremes = new int[6];
        for (int vertex = 1; vertex < source.getVertexCount(); vertex++) {
            for (int axis = 0; axis < 3; axis++) {
                int low = 2 * axis;
                float coordinate = source.get(vertex, axis);
                if (coordinate < source.get(extremes[low], axis)) extremes[low] = vertex;
                if (coordinate > source.get(extremes[low + 1], axis)) extremes[low + 1] = vertex;
            }
        }
        float[] bounds = new float[6];
        for (int i = 0; i < bounds.length; i++) bounds[i] = source.get(extremes[i], i / 2);
        // 共面或线状模型无法由立体盒近似。
        for (int i = 0; i < bounds.length; i += 2) if (bounds[i] == bounds[i + 1]) return source;
        AppearanceMesh.Builder out = AppearanceMesh.builder().limitQuads(PreviewPart.CELL_FACES);
        for (int side = 0; side < corners.length; side++) {
            int[] face = corners[side];
            int first = extremes[(side + 2) % 6] / 4 * 4;
            float u = 0, v = 0;
            for (int i = first; i < first + 4; i++) {
                u += source.get(i, 3) * .25f;
                v += source.get(i, 4) * .25f;
            }
            for (int i = 0; i < 12; i += 3) {
                out.vertex(bounds[face[i]], bounds[2 + face[i + 1]], bounds[4 + face[i + 2]], u, v,
                    source.get(first, 5), source.get(first, 6), source.get(first, 7), source.get(first, 8));
            }
        }
        return out.build();
    }
}
