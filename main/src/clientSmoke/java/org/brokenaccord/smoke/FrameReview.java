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
        if (!"true".equals(System.getenv("GITHUB_ACTIONS"))) throw new IllegalStateException("Actions only");
        if ((args.length == 164 && "--layouts".equals(args[0]))
                || (args.length > 1 && args.length <= 164 && "--partial-layouts".equals(args[0]))) {
            for (int i = 1; i < args.length; i++) layout(Path.of(args[i]));
            return;
        }
        boolean partialReplay = args.length == 2 && "--partial-replay".equals(args[0])
                && Path.of(args[1]).getFileName().toString().matches("3-REPLAY_(ACTIVE|RESULT)[.]png");
        boolean deployment = args.length == 4 && "--deployment".equals(args[0]);
        boolean deadline = args.length >= 2 && args.length <= 9 && "--deadline".equals(args[0]);
        boolean walk = args.length == 5 && "--walk".equals(args[0]);
        boolean observer = args.length == 10 && "--observer".equals(args[0]);
        boolean gunplay = (args.length == 2 || args.length == 3) && "--gunplay".equals(args[0]);
        boolean navigation = args.length == 13 && "--navigation".equals(args[0]);
        boolean reload = args.length == 3 && "--reload".equals(args[0]);
        if (deadline || deployment || walk || observer || gunplay || navigation || reload || partialReplay) args = Arrays.copyOfRange(args, 1, args.length);
        else if (args.length != 19)
            throw new IllegalArgumentException("Expected 19 smoke, three deployment, four walk, nine observer, 12 navigation, two reload or one to two gunplay frames");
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
            if (partialReplay) {
                printPreview("BA_REPLAY_CONTEXT", name, preview);
            } else if (reload) {
                if (name.equals("1-RELOAD.png")) printPreview("BA_RELOAD", name, preview);
            } else {
                printPreview(deadline ? "BA_DEADLINE_FRAME" : deployment ? "BA_DEPLOYMENT" : walk ? "BA_WALK" : navigation ? "BA_NAV" : gunplay ? "BA_WEAPON" : observer ? "BA_OBSERVER" : "BA_FRAME",
                        name, preview);
            }
        }
    }

    private static void layout(Path path) throws Exception {
        String name = path.getFileName().toString();
        var dimensions = java.util.regex.Pattern.compile("access-([0-9]+)x([0-9]+)-g([234])-[a-z]+[.]png").matcher(name);
        if (!dimensions.matches()) throw new IllegalArgumentException("Invalid layout name " + name);
        int width = Integer.parseInt(dimensions.group(1));
        int height = Integer.parseInt(dimensions.group(2));
        int scale = Integer.parseInt(dimensions.group(3));
        BufferedImage frame = ImageIO.read(path.toFile());
        if (frame == null || frame.getWidth() != width || frame.getHeight() != height)
            throw new IllegalStateException("Incorrect layout screenshot dimensions " + name);
        BufferedImage preview = new BufferedImage(Math.ceilDiv(width, scale), Math.ceilDiv(height, scale),
                BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < preview.getHeight(); y++) {
            for (int x = 0; x < preview.getWidth(); x++) {
                int px = (2 * x + 1) * width / (2 * preview.getWidth());
                int py = (2 * y + 1) * height / (2 * preview.getHeight());
                preview.setRGB(x, y, frame.getRGB(px, py));
            }
        }
        printPreview("BA_LAYOUT", name, preview);
    }

    private static void printPreview(String label, String name, BufferedImage preview) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(preview, "jpg", bytes)) throw new IllegalStateException("No JPEG encoder");
        System.out.println(label + " " + name + " " + Base64.getEncoder().encodeToString(bytes.toByteArray()));
    }
}
