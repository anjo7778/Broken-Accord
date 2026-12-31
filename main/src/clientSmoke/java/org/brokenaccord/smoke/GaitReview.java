package org.brokenaccord.smoke;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import javax.imageio.ImageIO;

/** Keep the originals in artifacts. Show a losslessly positioned side-view strip from each selected frame. */
public final class GaitReview {
    public static void main(String[] args) throws Exception {
        if (!"true".equals(System.getenv("GITHUB_ACTIONS"))) throw new IllegalStateException("Actions only");
        for (String phase : new String[] {"NATO", "REDUCED", "WALK", "SPRINT", "CROUCH", "FIRE", "DEATH", "VANILLA"}) {
            var paths = Arrays.stream(args).map(Path::of)
                    .filter(p -> p.getFileName().toString().contains("-" + phase + "-")).sorted().toList();
            int frames = Math.min(7, paths.size());
            for (int i = 0; i < frames; i++) {
                Path path = paths.get(i * (paths.size() - 1) / Math.max(1, frames - 1));
                var frame = ImageIO.read(path.toFile());
                if (frame == null || frame.getWidth() != 1280 || frame.getHeight() != 720)
                    throw new IllegalArgumentException("Wrong client resolution");
                var strip = new BufferedImage(1280, 290, BufferedImage.TYPE_INT_RGB);
                var g = strip.createGraphics();
                try { g.drawImage(frame, 0, -212, null); }
                finally { g.dispose(); }
                var bytes = new ByteArrayOutputStream();
                ImageIO.write(strip, "jpg", bytes);
                System.out.println("BA_GAIT " + path.getFileName() + " " + Base64.getEncoder().encodeToString(bytes.toByteArray()));
            }
        }
    }
}
