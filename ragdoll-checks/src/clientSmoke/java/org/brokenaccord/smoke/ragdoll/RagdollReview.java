package org.brokenaccord.smoke.ragdoll;

import java.awt.image.BufferedImage;
import java.awt.RenderingHints;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/** Java 21 source launcher for the hosted modded job. Validate provenance and show a fixed crop. */
public final class RagdollReview {
    private static final Pattern SUBJECT = Pattern.compile(
            "BA_CLIENT RAGDOLL subject=([a-f0-9-]+) id=([0-9]+) side=(NATO|EDC) match=([1-9][0-9]*) "
            + "deathTick=([0-9]+) x=([0-9]+) y=([0-9]+) reads=([0-9]+) candidates=([1-9][0-9]*)");
    private static final Pattern FRAME = Pattern.compile(
            "BA_CLIENT RAGDOLL frame=([0-7]) subject=([a-f0-9-]+) dtUs=(-?[0-9]+) tick=([0-9]+) "
            + "state=(alive|dead|absent) renders=([0-9]+) x=([0-9]+) y=([0-9]+) sha256=([0-9a-f]{64})");
    private static final String CAPTURE = "BA_CLIENT RAGDOLL CAPTURE frames=8 review=pending";

    private RagdollReview() {}

    public static void main(String[] args) throws Exception {
        require(args.length == 1 && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")), "Expected hosted modded client evidence");
        Path directory = Path.of(args[0]);
        var trace = Files.readAllLines(directory.resolve("steps.log")).stream()
                .filter(line -> line.contains("BA_CLIENT RAGDOLL ")).toList();
        require(trace.size() == 11 && trace.getFirst().contains("BA_CLIENT RAGDOLL begin match=")
                && trace.getLast().contains(CAPTURE), "Incomplete or repeated capture");
        var subject = SUBJECT.matcher(trace.get(1));
        require(subject.find() && trace.getFirst().contains("match=" + subject.group(4)
                + " sector=1 tacz=true activeragdoll=true"), "Missing matched subject");
        UUID uuid = UUID.fromString(subject.group(1));
        int deathTick = Integer.parseInt(subject.group(5));
        int x = Integer.parseInt(subject.group(6)), y = Integer.parseInt(subject.group(7));
        int reads = Integer.parseInt(subject.group(8));
        require(x >= 96 && x <= 1184 && y >= 96 && y <= 624 && reads >= 8 && reads <= 192,
                "Invalid anchor or readback count");
        try (var files = Files.newDirectoryStream(directory, "ragdoll-*.png")) {
            int count = 0;
            for (Path ignored : files) count++;
            require(count == 8, "Unexpected ragdoll frame count");
        }
        long lastTime = Long.MIN_VALUE;
        int lastTick = -1;
        for (int i = 0; i < 8; i++) {
            var row = FRAME.matcher(trace.get(2 + i));
            require(row.find() && Integer.parseInt(row.group(1)) == i
                    && UUID.fromString(row.group(2)).equals(uuid), "Wrong subject or order at " + i);
            long us = Long.parseLong(row.group(3));
            int tick = Integer.parseInt(row.group(4));
            boolean live = row.group(5).equals("alive");
            int px = Integer.parseInt(row.group(7)), py = Integer.parseInt(row.group(8));
            require(us > lastTime && tick >= lastTick && us >= -350_000 && us <= 1_850_000
                    && (i < 2 ? live && us < 0 && tick <= deathTick && row.group(6).equals("1")
                            && Math.hypot(px - x, py - y) <= 70
                        : !live && us >= 0 && tick >= deathTick && px == x && py == y)
                    && (i != 1 || us >= -200_000) && (i != 2 || us <= 350_000)
                    && (i != 7 || us >= 1_150_000 && tick > deathTick), "Invalid timing or subject state at " + i);
            lastTime = us;
            lastTick = tick;
            Path file = directory.resolve("ragdoll-" + i + ".png");
            require(digest(file).equals(row.group(9)), "Frame does not match trace at " + i);
            preview(file, x, y);
        }
        System.out.println("BA_RAGDOLL_SEQUENCE frames=8 subject=" + uuid + " review=pending");
    }

    static String digest(Path file) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void preview(Path file, int x, int y) throws Exception {
        BufferedImage frame = ImageIO.read(file.toFile());
        require(frame != null && frame.getWidth() == 1280 && frame.getHeight() == 720, "Invalid " + file.getFileName());
        BufferedImage crop = new BufferedImage(192, 192, BufferedImage.TYPE_INT_RGB);
        int min = 765, max = 0;
        for (int row = 0; row < 192; row++) {
            for (int col = 0; col < 192; col++) {
                int rgb = frame.getRGB(x - 96 + col, y - 96 + row);
                crop.setRGB(col, row, rgb);
                int intensity = (rgb >> 16 & 255) + (rgb >> 8 & 255) + (rgb & 255);
                min = Math.min(min, intensity);
                max = Math.max(max, intensity);
            }
        }
        require(max - min >= 32, "Blank crop in " + file.getFileName());
        // No difference threshold. Neither a changing background nor particles can certify a ragdoll.
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        require(ImageIO.write(crop, "jpg", bytes), "Missing preview encoder");
        System.out.println("BA_RAGDOLL " + file.getFileName() + " " + Base64.getEncoder().encodeToString(bytes.toByteArray()));
        context(file, frame);
    }

    // The full view shows approaching soldiers that can enter the fixed crop. Keep each
    // additional log line under 48 KiB even when terrain is unusually detailed.
    private static void context(Path file, BufferedImage frame) throws IOException {
        for (int width : new int[] {480, 384, 320, 224, 160}) {
            int height = width * 9 / 16;
            BufferedImage view = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            var graphics = view.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.drawImage(frame, 0, 0, width, height, null);
            } finally {
                graphics.dispose();
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            require(ImageIO.write(view, "jpg", bytes), "Missing context encoder");
            if (bytes.size() <= 36_000) {
                System.out.println("BA_RAGDOLL_CONTEXT " + file.getFileName() + " "
                        + Base64.getEncoder().encodeToString(bytes.toByteArray()));
                return;
            }
        }
        throw new IOException("Full view exceeds log budget for " + file.getFileName());
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
