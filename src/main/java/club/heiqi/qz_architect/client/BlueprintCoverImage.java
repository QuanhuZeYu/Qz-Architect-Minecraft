package club.heiqi.qz_architect.client;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.stream.FileImageInputStream;

import club.heiqi.qz_architect.core.library.BlueprintIdentity;
import club.heiqi.qz_architect.storage.png.PngCardReader;
import club.heiqi.uilib.ui.scene.image.ImageContent;
import club.heiqi.uilib.ui.scene.image.ImageSource;

/** 只读 PNG 外层，不把带有整份蓝图的卡片交给通用图像缓存。 */
final class BlueprintCoverImage {

    private BlueprintCoverImage() {}

    static ImageSource load(Path file, BlueprintIdentity expected, BooleanSupplier active) throws IOException {
        try (PngCardReader card = PngCardReader.openStreaming(file, active)) {
            if (!card.identity().equals(expected)) throw new IOException("蓝图身份已变化，请刷新列表");
            int width = card.imageWidth(), height = card.imageHeight();
            if (width == 1 && height == 1) return null;
            ImageReader decoder = ImageIO.getImageReadersByFormatName("png").next();
            try (ImageInput input = new ImageInput(file, active)) {
                decoder.setInput(input, true, true);
                if (decoder.getWidth(0) != width || decoder.getHeight(0) != height) {
                    throw new IOException("蓝图预览图已变化，请刷新列表");
                }
                ImageReadParam options = decoder.getDefaultReadParam();
                int step = 1 + (Math.max(width, height) - 1) / BlueprintPortrait.SIZE;
                options.setSourceSubsampling(step, step, 0, 0);
                return bitmap(decoder.read(0, options));
            } finally {
                decoder.dispose();
            }
        }
    }

    /** 翻页或会话失效时，即便在途的 PNG 仍有大量压缩数据，也在下一次读取前终止。 */
    private static final class ImageInput extends FileImageInputStream {

        private final BooleanSupplier active;

        ImageInput(Path file, BooleanSupplier active) throws IOException {
            super(file.toFile());
            this.active = active;
        }

        @Override
        public int read() throws IOException {
            checkActive();
            return super.read();
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            checkActive();
            return super.read(bytes, offset, length);
        }

        private void checkActive() throws IOException {
            if (!active.getAsBoolean()) throw new java.io.InterruptedIOException("封面不再显示");
        }
    }

    private static ImageSource bitmap(BufferedImage image) {
        int width = image.getWidth(), height = image.getHeight();
        int[] row = new int[width];
        byte[] rgba = new byte[width * height * 4];
        int at = 0;
        for (int y = 0; y < height; y++) {
            image.getRGB(0, y, width, 1, row, 0, width);
            for (int pixel : row) {
                rgba[at++] = (byte) (pixel >>> 16);
                rgba[at++] = (byte) (pixel >>> 8);
                rgba[at++] = (byte) pixel;
                rgba[at++] = (byte) (pixel >>> 24);
            }
        }
        return ImageSource.bitmap(new ImageContent(width, height, rgba));
    }
}
