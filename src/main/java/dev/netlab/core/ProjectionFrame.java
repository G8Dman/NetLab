package dev.netlab.core;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/** Bounded JPEG frames from the browser's off-screen surface. */
public final class ProjectionFrame {
    public static final int MAX_BYTES = 96 * 1024;
    public static final int MAX_WIDTH = 640, MAX_HEIGHT = 360;

    private ProjectionFrame() {}

    public static byte[] encode(byte[] bgra, int width, int height) throws IOException {
        double scale = Math.min(1, Math.min(MAX_WIDTH / (double) width, MAX_HEIGHT / (double) height));
        int outWidth = Math.max(1, (int) (width * scale)), outHeight = Math.max(1, (int) (height * scale));
        var image = new BufferedImage(outWidth, outHeight, BufferedImage.TYPE_INT_RGB);
        int[] rgb = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < outHeight; y++) {
            int row = (y * height / outHeight) * width;
            for (int x = 0; x < outWidth; x++) {
                int i = (row + x * width / outWidth) * 4;
                rgb[y * outWidth + x] = (bgra[i + 2] & 255) << 16 | (bgra[i + 1] & 255) << 8 | (bgra[i] & 255);
            }
        }
        var output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "jpg", output) || output.size() > MAX_BYTES) throw new IOException("Размер кадра HDMI превышен");
        return output.toByteArray();
    }

    private static BufferedImage read(byte[] bytes, boolean pixels) throws IOException {
        if (bytes.length < 4 || bytes.length > MAX_BYTES || (bytes[0] & 255) != 255 || (bytes[1] & 255) != 216)
            throw new IOException("Некорректный кадр HDMI");
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            ImageReader reader = ImageIO.getImageReadersByFormatName("JPEG").next();
            try {
                reader.setInput(input, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w < 1 || h < 1 || w > MAX_WIDTH || h > MAX_HEIGHT) throw new IOException("Размер кадра HDMI превышен");
                return pixels ? reader.read(0) : null;
            } finally {
                reader.dispose();
            }
        }
    }

    public static boolean valid(byte[] bytes) {
        try { read(bytes, false); return true; }
        catch (IOException | RuntimeException ignored) { return false; }
    }

    public static BufferedImage decode(byte[] bytes) throws IOException {
        return read(bytes, true);
    }
}
