package org.brokenaccord.smoke.isolated;

import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/** Additional 1v1 checks only. Always run RagdollReview as well for the complete frame checks. */
public final class IsolatedReview {
    private static final String SCENE = "BA_CLIENT ISOLATED ";
    private static final String REPLAY = "BA_CLIENT RAGDOLL ";

    private IsolatedReview() {}

    public static void main(String[] args) throws Exception {
        require(args.length == 1 && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")), "Expected hosted isolated client evidence");
        Path dir = Path.of(args[0]);
        List<String> lines = Files.readAllLines(dir.resolve("steps.log"));
        require(lines.stream().noneMatch(line -> line.contains(SCENE + "INCONCLUSIVE")
                || line.contains("BA_CLIENT FAIL")), "Interrupted observation");
        try (var files = Files.newDirectoryStream(dir, "*.png")) {
            int count = 0;
            for (Path ignored : files) count++;
            require(count == 9, "Expected exactly nine PNGs");
        }

        row(lines, SCENE + "begin ", "match=1 sector=1 bots=1 tickets=30 seconds=30 limitMs=12000");
        var pair = row(lines, SCENE + "pair ", "nato=([a-f0-9-]+) natoId=([0-9]+) edc=([a-f0-9-]+) edcId=([0-9]+) battleTick=([0-9]+)");
        require(!UUID.fromString(pair.group(1)).equals(UUID.fromString(pair.group(3)))
                && !pair.group(2).equals(pair.group(4)), "Not two distinct soldiers");
        var wide = row(lines, SCENE + "baseline ", "battleTick=([0-9]+) natoX=([0-9]+) natoY=([0-9]+) edcX=([0-9]+) edcY=([0-9]+)");
        int gap = Math.abs(number(wide, 2) - number(wide, 4));
        require(number(pair, 5) <= number(wide, 1) && inFrame(number(wide, 2), number(wide, 3))
                && inFrame(number(wide, 4), number(wide, 5)) && gap >= 48, "Invalid baseline");
        var before = row(lines, SCENE + "before ", "battleTick=([0-9]+) preFire=true sha256=([a-f0-9]{64})");
        require(number(wide, 1) == number(before, 1), "Changed baseline tick");

        var first = row(lines, SCENE + "first=", "([a-f0-9-]+) id=([0-9]+) side=(NATO|EDC) deathTick=([0-9]+) "
                + "source=tacz:(?:bullet|bullet_ignore_armor) shots=[1-9][0-9]* checkedRenders=([0-9]+) minGap=([0-9]+)");
        int side = "NATO".equals(first.group(3)) ? 1 : 3;
        require(pair.group(side).equals(first.group(1)) && pair.group(side + 1).equals(first.group(2))
                && number(first, 5) >= 9 && number(first, 6) >= 48 && number(first, 6) <= gap,
                "Wrong casualty or insufficient separation");
        var subject = row(lines, REPLAY + "subject=", "([a-f0-9-]+) id=([0-9]+) side=(NATO|EDC) match=1 "
                + "deathTick=([0-9]+) x=[0-9]+ y=[0-9]+ reads=[0-9]+ candidates=1 separatedAtSelection=true preHurt=(true|false)");
        for (int i = 1; i <= 4; i++)
            require(subject.group(i).equals(first.group(i)), "Sampler did not select the first casualty");
        row(lines, SCENE + "CAPTURE ", "frames=9 review=pending");
        row(lines, SCENE + "END ", "captured=true cleaned=true");
        Path file = dir.resolve("isolated-before.png");
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        require(before.group(2).equals(digest), "Baseline does not match trace");
        preview(file);
        System.out.println("BA_ISOLATED_SEQUENCE frames=9 subject=" + first.group(1)
                + " preHurt=" + subject.group(5) + " review=pending");
    }

    private static boolean inFrame(int x, int y) {
        return x >= 96 && x <= 1184 && y >= 96 && y <= 624;
    }

    private static int number(Matcher row, int group) {
        return Integer.parseInt(row.group(group));
    }

    private static Matcher row(List<String> lines, String key, String pattern) {
        var matches = lines.stream().filter(line -> line.contains(key)).toList();
        require(matches.size() == 1, "Missing or duplicate " + key);
        String line = matches.getFirst();
        var found = Pattern.compile(pattern).matcher(line.substring(line.indexOf(key) + key.length()).strip());
        require(found.matches(), "Invalid " + key);
        return found;
    }

    private static void preview(Path file) throws Exception {
        BufferedImage image = ImageIO.read(file.toFile());
        require(image != null && image.getWidth() == 1280 && image.getHeight() == 720, "Invalid baseline image");
        BufferedImage small = new BufferedImage(480, 270, BufferedImage.TYPE_INT_RGB);
        var g = small.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(image, 0, 0, 480, 270, null);
        } finally {
            g.dispose();
        }
        int min = 765, max = 0;
        for (int y = 0; y < 270; y++) {
            for (int x = 0; x < 480; x++) {
                int color = small.getRGB(x, y);
                int rgb = (color >> 16 & 255) + (color >> 8 & 255) + (color & 255);
                min = Math.min(min, rgb);
                max = Math.max(max, rgb);
            }
        }
        require(max - min >= 32, "Blank baseline");
        var bytes = new ByteArrayOutputStream();
        require(ImageIO.write(small, "jpg", bytes) && bytes.size() <= 48_000, "Invalid baseline preview");
        System.out.println("BA_ISOLATED_BEFORE isolated-before.png " + Base64.getEncoder().encodeToString(bytes.toByteArray()));
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
