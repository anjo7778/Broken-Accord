package org.brokenaccord.smoke;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.LinkedHashSet;
import javax.imageio.ImageIO;

/** Sample full first-person frames for log review. Never replace an original or infer expiry. */
public final class FieldReview {
    private static String token(String line, String name) {
        String prefix = name + "=";
        for (String word : line.split(" ")) if (word.startsWith(prefix)) return word.substring(prefix.length());
        throw new IllegalArgumentException("Missing " + name);
    }

    public static void main(String[] args) throws Exception {
        if (!"true".equals(System.getenv("GITHUB_ACTIONS"))) throw new IllegalStateException("Actions only");
        Path root = Path.of(args[0]);
        int[] ages = {0, 6, 12, 20, 35, 60, 90, 150, 200, 300, 400, 500, 600, 640};
        var chosen = new LinkedHashSet<String>();
        String lastLive = null;
        int next = 0;
        boolean liveShot = false, replaced = false;
        for (String row : Files.readAllLines(root.resolve("steps.log"))) {
            if (!row.startsWith("BA_CLIENT FIELD FRAME ")) continue;
            int dead = Integer.parseInt(token(row, "dead"));
            if (dead < 0) {
                if (chosen.isEmpty()) chosen.add(row);
                if (!liveShot && Integer.parseInt(token(row, "shots")) > 0) {
                    chosen.add(row);
                    liveShot = true;
                }
                lastLive = row;
                continue;
            }
            if (lastLive != null) {
                chosen.add(lastLive);
                lastLive = null;
            }
            while (next < ages.length && dead >= ages[next]) {
                chosen.add(row);
                next++;
            }
            if (!replaced && "true".equals(token(row, "freshLive"))) {
                chosen.add(row);
                replaced = true;
            }
        }
        for (var row : chosen) {
            String file = token(row, "file");
            if (!file.matches("field-[0-9]{4}[.]png")) throw new IllegalArgumentException("Unexpected capture");
            var original = ImageIO.read(root.resolve(file).toFile());
            if (original == null || original.getWidth() != 1280 || original.getHeight() != 720)
                throw new IllegalArgumentException("Wrong player frame resolution");
            var rgb = new BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB);
            var g = rgb.createGraphics();
            try { g.drawImage(original, 0, 0, null); }
            finally { g.dispose(); }
            var bytes = new ByteArrayOutputStream();
            ImageIO.write(rgb, "jpg", bytes);
            System.out.println("BA_FIELD " + file + " dead=" + token(row, "dead")
                    + " " + Base64.getEncoder().encodeToString(bytes.toByteArray()));
        }
    }
}
