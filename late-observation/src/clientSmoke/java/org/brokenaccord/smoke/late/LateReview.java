package org.brokenaccord.smoke.late;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/** Java 21 source launcher. Run after IsolatedReview and RagdollReview on the same directory. */
public final class LateReview {
    private static final int[] TARGETS = {1600, 2000, 2500, 3000};
    static final int COUNT = TARGETS.length;
    static int targetMs(int i) { return TARGETS[i]; }
    static int endMs(int i) { return TARGETS[i] + 375; }

    private static final String LATE = "BA_CLIENT LATE ";
    private static final String KEY = "([a-f0-9-]{36}) id=([0-9]+) side=(NATO|EDC) match=1 "
            + "deathTick=([0-9]+) x=([0-9]+) y=([0-9]+)";
    private static final Pattern FRAME = Pattern.compile("frame=([0-3]) subject=([a-f0-9-]{36}) targetMs=([0-9]+) "
            + "renderUs=([0-9]+) readUs=([0-9]+) dtUs=([0-9]+) tick=([0-9]+) state=(dead|absent) "
            + "nearby=([0-9]+) blockedRays=([0-3]) render=([0-9]+) sha256=([0-9a-f]{64})");

    private LateReview() {}

    public static void main(String[] args) throws Exception {
        require(args.length == 1 && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")), "Expected hosted Linux evidence");
        Path root = Path.of(args[0]);
        Path dir = root.resolve("late");
        require(Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS), "Missing late directory");
        try (var files = Files.list(dir)) {
            require(files.count() == COUNT, "Expected exactly four late originals");
        }
        List<String> lines = Files.readAllLines(root.resolve("steps.log"));
        require(lines.stream().noneMatch(line -> line.contains("BA_CLIENT FAIL") || line.contains("INCONCLUSIVE")),
                "Interrupted observation");
        row(lines, "BA_CLIENT ISOLATED CAPTURE ", "frames=9 review=pending");
        row(lines, "BA_CLIENT RAGDOLL CAPTURE ", "frames=8 review=pending");
        row(lines, "BA_CLIENT ISOLATED END ", "captured=true cleaned=true");
        var first = row(lines, "BA_CLIENT ISOLATED first=", "([a-f0-9-]{36}) id=([0-9]+) side=(NATO|EDC) "
                + "deathTick=([0-9]+) source=tacz:(?:bullet|bullet_ignore_armor) .*");
        var early = row(lines, "BA_CLIENT RAGDOLL subject=", KEY
                + " reads=[0-9]+ candidates=1 separatedAtSelection=true preHurt=(?:true|false)"
                + " confirmUs=[0-9]+ selectedUs=[0-9]+ latestPreUs=-[0-9]+ preGapUs=[0-9]+"
                + " selectionGapUs=[0-9]+ attempts=[1-9][0-9]* lastRenderUs=-?[0-9]+ lastGapUs=[0-9]+"
                + " liveWaits=[0-9]+ lastLiveUs=-?[0-9]+ spacingWaits=[0-9]+ lastSpacingUs=-?[0-9]+"
                + " firstNonLiveUs=[0-9]+ firstState=(?:dead|absent) readStartUs=([0-9]+) readEndUs=([0-9]+)");
        var transition = row(lines, "BA_CLIENT RAGDOLL frame=2 ", "subject=([a-f0-9-]{36}) dtUs=([0-9]+) .*");
        var last = row(lines, "BA_CLIENT RAGDOLL frame=7 ", "subject=([a-f0-9-]{36}) dtUs=([0-9]+) "
                + "tick=([0-9]+) state=(dead|absent) .*");
        var trace = lines.stream().filter(line -> line.contains(LATE))
                .map(line -> line.substring(line.indexOf(LATE) + LATE.length()).strip()).toList();
        require(trace.size() == COUNT + 3 && trace.getFirst().equals("begin match=1 sector=1 limitMs=12000")
                && trace.get(1).startsWith("subject=") && trace.getLast().equals("CAPTURE frames=4 review=pending"),
                "Incomplete or duplicate late observation");
        var late = row(lines, LATE + "subject=", KEY + " fixed=true checkedRenders=([0-9]+) particles=unmeasured");
        String subject = early.group(1);
        require(UUID.fromString(subject).toString().equals(subject) && last.group(1).equals(subject), "Wrong identity");
        require(transition.group(1).equals(subject) && number(early, 7) <= number(early, 8)
                && number(early, 8) == number(transition, 2), "Wrong transition time");
        for (int k = 1; k <= 4; k++)
            require(first.group(k).equals(early.group(k)), "Wrong first casualty");
        for (int k = 1; k <= 6; k++)
            require(early.group(k).equals(late.group(k)), "Late subject or projection changed");
        int x = number(early, 5), y = number(early, 6);
        require(x >= 96 && x <= 1184 && y >= 96 && y <= 624, "Off-screen anchor");
        int previousEnd = number(last, 2), previousTick = number(last, 3), previousRender = 0;
        boolean absent = last.group(4).equals("absent");
        for (int i = 0; i < COUNT; i++) {
            Matcher f = FRAME.matcher(trace.get(i + 2));
            require(f.matches() && number(f, 1) == i && subject.equals(f.group(2)) && number(f, 3) == targetMs(i),
                    "Wrong late frame or identity at " + i);
            int renderUs = number(f, 4), readUs = number(f, 5), endUs = number(f, 6);
            int tick = number(f, 7), render = number(f, 11);
            require(renderUs > previousEnd && renderUs >= targetMs(i) * 1000 && renderUs <= readUs
                    && readUs <= endUs && endUs < endMs(i) * 1000 && tick > previousTick
                    && render > previousRender && render <= number(late, 7), "Invalid late timing at " + i);
            require(!absent || f.group(8).equals("absent"), "Original entity reappeared");
            absent = f.group(8).equals("absent");
            previousEnd = endUs;
            previousTick = tick;
            previousRender = render;
            Path file = dir.resolve("late-" + i + ".png");
            require(Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= 4_000_000,
                    "Missing or oversized " + file.getFileName());
            byte[] original = Files.readAllBytes(file);
            require(digest(original).equals(f.group(12)), "Mismatched digest at " + i);
            preview(file, original, x, y);
            System.out.println("BA_LATE_WINDOW frame=" + i + " dtUs=" + endUs + " state=" + f.group(8)
                    + " nearby=" + f.group(9) + " blockedRays=" + f.group(10) + " particles=unmeasured");
        }
        require(previousRender == number(late, 7), "Unexpected final render");
        System.out.println("BA_LATE_SEQUENCE frames=4 subject=" + subject + " review=pending");
    }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Matcher row(List<String> lines, String key, String pattern) {
        var matches = lines.stream().filter(line -> line.contains(key)).toList();
        require(matches.size() == 1, "Missing or repeated " + key);
        String line = matches.getFirst();
        var found = Pattern.compile(pattern).matcher(line.substring(line.indexOf(key) + key.length()).strip());
        require(found.matches(), "Invalid " + key);
        return found;
    }

    private static int number(Matcher row, int index) { return Integer.parseInt(row.group(index)); }

    // The full context is the exact PNG. The detail is a native-resolution window at
    // the early anchor, with no resampling, overlays, filtering or changes to the original.
    private static void preview(Path file, byte[] original, int x, int y) throws IOException {
        var image = ImageIO.read(new java.io.ByteArrayInputStream(original));
        require(image != null && image.getWidth() == 1280 && image.getHeight() == 720, "Invalid framebuffer");
        var detail = image.getSubimage(x - 96, y - 96, 192, 192);
        int min = 765, max = 0;
        for (int row = 0; row < 192; row++) {
            for (int col = 0; col < 192; col++) {
                int rgb = detail.getRGB(col, row);
                int brightness = (rgb >> 16 & 255) + (rgb >> 8 & 255) + (rgb & 255);
                min = Math.min(min, brightness);
                max = Math.max(max, brightness);
            }
        }
        require(max - min >= 32, "Blank detail in " + file.getFileName());
        var bytes = new ByteArrayOutputStream();
        require(ImageIO.write(detail, "png", bytes), "Missing PNG encoder");
        emit("DETAIL", file, bytes.toByteArray());
        emit("CONTEXT", file, original);
    }

    // Keep each base64 line under 48 KiB even for the unchanged full framebuffer.
    private static void emit(String view, Path file, byte[] png) {
        String encoded = Base64.getEncoder().encodeToString(png);
        int width = 48_000;
        for (int start = 0; start < encoded.length(); start += width) {
            String marker = "BA_LATE_" + view + (start == 0 ? " " : "_CONT ");
            System.out.println(marker + file.getFileName() + " " + encoded.substring(start,
                    Math.min(start + width, encoded.length())));
        }
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
