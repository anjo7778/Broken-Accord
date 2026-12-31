import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import javax.imageio.ImageIO;

/** Java 21 source-file launcher for the separate hosted job. Reads the actual PNGs after client exit. */
public final class MapPreviewReview {
    private static final List<String> IDS = List.of("01-route", "02-approach", "03-start", "04-still",
            "05-fade", "06-still-late", "07-expired", "08-corner", "09-above", "10-arrived",
            "11-below", "12-expanded");

    public static void main(String[] args) throws Exception {
        require("true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")), "hosted only");
        Path dir = Path.of(args[0]);
        var trace = Files.readAllLines(dir.resolve("steps.log")).stream()
                .filter(line -> line.startsWith("BA_MAP FRAME ")).toList();
        require(trace.size() == IDS.size(), "frame count");
        try (var files = Files.list(dir)) {
            require(files.filter(p -> p.toString().endsWith(".png")).count() == IDS.size(), "PNG count");
        }
        int[][] maps = new int[5][];
        int overlaps = 0;
        for (int i = 0; i < IDS.size(); i++) {
            String id = IDS.get(i);
            int scale = i < 10 ? 4 : 2;
            int width = 1280 / scale, height = 960 / scale;
            require(trace.get(i).startsWith("BA_MAP FRAME id=" + id + " gui=" + width + "x" + height
                    + " scale=" + scale + " "), id + " order or scale");
            BufferedImage frame = ImageIO.read(dir.resolve(id + ".png").toFile());
            require(frame != null && frame.getWidth() == 1280 && frame.getHeight() == 960, id + " framebuffer");
            BufferedImage gui = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < height; y++) for (int x = 0; x < width; x++)
                gui.setRGB(x, y, frame.getRGB(x * scale + scale / 2, y * scale + scale / 2));

            // Preserve a lossless GUI-resolution view in the job log even if a pixel check fails.
            var bytes = new ByteArrayOutputStream();
            require(ImageIO.write(gui, "png", bytes), id + " encoding");
            System.out.println("BA_MAP_PREVIEW " + id + ".png " + Base64.getEncoder().encodeToString(bytes.toByteArray()));

            boolean expanded = id.equals("12-expanded");
            int left = width - (expanded ? 270 : 138), bottom = expanded ? 292 : 160;
            require(near(gui, 160, 20, width == 320 ? 0x18212B : 0x253749)
                    && near(gui, 167, 20, 0x38D9BC) && near(gui, 160, 32, 0x38D9BC), id + " nested scissor");
            require(near(gui, left + 4, 20, 0x6B757B) && near(gui, width - 11, bottom - 15, 0x6B757B),
                    id + " map outline");
            require(near(gui, width - 8, height - 63, 0x18212B) && near(gui, width - 8, height - 60, 0x253749),
                    id + " HUD clearance");
            label(gui, id, left + 4, 9, 90, false);
            label(gui, id, left + 4, bottom - 11, 110, i == 0);
            if (i >= 2 && i <= 6)
                maps[i - 2] = gui.getRGB(185, 20, 126, 126, null, 0, 126);
            if (id.equals("08-corner")) {
                // (299,134) is the exclusive southeast edge. South-facing dots would reach y=150.
                require(near(gui, 298, 133, 0x0D0F10) && bright(gui, 295, 130)
                        && !bright(gui, 299, 147) && !bright(gui, 299, 150), id + " hollow marker or spill");
            }
            if (id.equals("09-above") || id.equals("10-arrived") || id.equals("11-below")) {
                // The village and west-facing player both project to (264,83) before resize.
                int x = width - 56;
                require(near(gui, x, 83, 0xE8EAEC) && near(gui, x - 3, 83, 0xE8EAEC)
                        && near(gui, x + 3, 85, 0xE8EAEC) && !near(gui, x - 3, 85, 0xE8EAEC),
                        id + " west arrow moved or obscured");
                number(gui, id, x + 12, 80, 5);
                overlaps++;
            }
            if (expanded) {
                // In the extra narrow panel both lateral positions would cover a neighbor.
                require(near(gui, 268, 103, 0xE8EAEC) && near(gui, 268, 100, 0xE8EAEC)
                        && near(gui, 270, 106, 0xE8EAEC) && !near(gui, 270, 100, 0xE8EAEC),
                        id + " north arrow moved or obscured");
                number(gui, id, 263, 117, 11);
                overlaps++;
            }
        }
        // Compare only the map interior, never the changing case captions or title text.
        require(Arrays.equals(maps[1], maps[3]), "reduced motion changed");
        int expanded = changed(maps[0], maps[4]);
        int still = changed(maps[1], maps[4]);
        int fading = changed(maps[2], maps[4]);
        require(expanded > still && still > 50 && fading == still, "ring scale/expiry "
                + expanded + "/" + still + "/" + fading);
        // At 4750 ms the normal ring must be halfway between the static ring and the clear map.
        for (int i = 0; i < maps[4].length; i++) {
            for (int shift = 0; shift <= 16; shift += 8) {
                int full = maps[1][i] >> shift & 255, clear = maps[4][i] >> shift & 255;
                int mid = maps[2][i] >> shift & 255;
                require(Math.abs(mid - (full + clear) / 2) <= 3, "ring fade");
            }
        }
        require(overlaps == 4, "overlap coverage");
        System.out.println("BA_MAP_CHECK PASS synthetic=true frames=12 labels=24 scissors=12 corner=true overlaps="
                + overlaps
                + " ringPixels=" + expanded + "/" + still + "/" + fading + " review=pending");
    }

    // Compare every digit pixel with the leading "2" or "11" in the independent title.
    // Require a solid amber surround as well, so neither a missing tag nor a blank box passes.
    private static void number(BufferedImage gui, String id, int x, int y, int width) {
        int ink = 0;
        for (int dy = -1; dy <= 7; dy++) for (int dx = -1; dx <= width; dx++) {
            boolean digit = dx >= 0 && dx < width && dy >= 0 && dy < 7 && bright(gui, 16 + dx, 90 + dy);
            if (digit) ink++;
            require(near(gui, x + dx, y + dy, digit ? 0x0D0F10 : 0xF2B33D),
                    id + " active number x=" + dx + " y=" + dy);
        }
        require(ink > 5, id + " empty reference number");
    }

    private static void label(BufferedImage gui, String id, int x, int y, int referenceY, boolean empty) {
        int ink = 0;
        for (int dy = 0; dy < 9; dy++) for (int dx = 0; dx < 124; dx++) {
            boolean actual = bright(gui, x + dx, y + dy);
            require(actual == bright(gui, 16 + dx, referenceY + dy), id + " label y=" + y + " x=" + dx);
            if (actual) ink++;
        }
        require(empty ? ink == 0 : ink > 20, id + " missing or unexpected label");
    }

    private static boolean bright(BufferedImage gui, int x, int y) {
        int rgb = gui.getRGB(x, y);
        return (rgb >> 16 & 255) > 160 && (rgb >> 8 & 255) > 130;
    }

    private static boolean near(BufferedImage gui, int x, int y, int expected) {
        int rgb = gui.getRGB(x, y);
        for (int shift = 0; shift <= 16; shift += 8)
            if (Math.abs((rgb >> shift & 255) - (expected >> shift & 255)) > 3) return false;
        return true;
    }

    private static int changed(int[] a, int[] b) {
        int count = 0;
        for (int i = 0; i < a.length; i++) if (a[i] != b[i]) count++;
        return count;
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
