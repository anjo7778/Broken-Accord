package org.brokenaccord.smoke;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import javax.imageio.ImageIO;

/** Hosted job helper. Keep the lossless PNGs in the job artifact and expose small review frames
 * through the Actions log, which can be read without downloading the game's evidence archive. */
public final class FrameReview {
    private FrameReview() {}

    public static void main(String[] args) throws Exception {
        if (!"true".equals(System.getenv("GITHUB_ACTIONS")) || args.length != 19)
            throw new IllegalArgumentException("Expected the 19 hosted smoke frames");
        int[] previous = null;
        for (String file : args) {
            Path path = Path.of(file);
            String name = path.getFileName().toString();
            BufferedImage frame = ImageIO.read(path.toFile());
            if (frame == null || frame.getWidth() != 1280 || frame.getHeight() != 720)
                throw new IllegalStateException("Invalid 1280x720 smoke frame " + name);
            int[] pixels = frame.getRGB(0, 0, 1280, 720, null, 0, 1280);
            if (Arrays.equals(previous, pixels))
                throw new IllegalStateException("No screen transition before " + name);
            previous = pixels;

            // GUI scale 2. Sample one pixel per UI unit without changing the original evidence.
            BufferedImage preview = new BufferedImage(640, 360, BufferedImage.TYPE_INT_RGB);
            int min = 765, max = 0;
            for (int y = 0; y < 360; y++) {
                for (int x = 0; x < 640; x++) {
                    int rgb = pixels[2 * y * 1280 + 2 * x];
                    int brightness = ((rgb >> 16) & 255) + ((rgb >> 8) & 255) + (rgb & 255);
                    min = Math.min(min, brightness);
                    max = Math.max(max, brightness);
                    preview.setRGB(x, y, rgb);
                }
            }
            if (max - min < 32) throw new IllegalStateException("Blank smoke frame " + name);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (!ImageIO.write(preview, "jpg", bytes)) throw new IllegalStateException("No JPEG encoder");
            System.out.println("BA_FRAME " + name + " " + Base64.getEncoder().encodeToString(bytes.toByteArray()));
        }
    }
}
