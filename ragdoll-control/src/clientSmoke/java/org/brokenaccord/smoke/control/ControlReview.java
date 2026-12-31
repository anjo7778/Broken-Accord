package org.brokenaccord.smoke.control;

import java.io.ByteArrayInputStream;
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

/** Java 21 source launcher for one original hosted log and its paired, unmodified PNGs. */
public final class ControlReview {
    private static final int[] TARGET = {-1, 0, 150, 325, 650, 1150, 1800, 3000};
    static final int COUNT = TARGET.length;
    static int targetMs(int i) { return TARGET[i]; }
    static int endMs(int i) { return TARGET[i] + (i < 4 ? 300 : 425); }
    private static final String CONTROL = "CONTROL ";
    private static final Pattern PAIR = Pattern.compile(
            "vanilla=([0-9a-f-]{36}) vid=(\\d+) vx=(\\d+) vy=(\\d+) "
            + "soldier=([0-9a-f-]{36}) sid=(\\d+) sx=(\\d+) sy=(\\d+) "
            + "tick=(\\d+) source=minecraft:generic first=(\\d+) gapUs=(\\d+) confirmed=true");
    private static final Pattern FRAME = Pattern.compile(
            "frame=(\\d+) renderUs=(-?\\d+) readUs=(-?\\d+) dtUs=(-?\\d+) tick=(\\d+) "
            + "vanilla=(live|dead|absent) soldier=(live|dead|absent) sha256=([a-f0-9]{64})");

    static void requireHosted() {
        require("true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE"))
                && "true".equals(System.getenv("BA_RAGDOLL_CONTROL")), "Expected hosted control opt-in");
    }

    public static void main(String[] args) throws IOException {
        requireHosted();
        require(args.length == 1, "Expected control evidence directory");
        Path root = Path.of(args[0]);
        try (var files = Files.list(root)) {
            require(files.filter(p -> p.toString().endsWith(".png")).count() == COUNT, "Unexpected PNG count");
        }
        List<String> lines = Files.readAllLines(root.resolve("steps.log")).stream()
                .filter(line -> line.contains("BA_CLIENT "))
                .map(line -> line.substring(line.indexOf("BA_CLIENT ") + "BA_CLIENT ".length()).strip()).toList();
        require(lines.stream().noneMatch(s -> s.startsWith("FAIL") || s.contains("INCONCLUSIVE")),
                "Interrupted observation");
        List<String> rows = lines.stream().filter(s -> s.startsWith(CONTROL))
                .map(s -> s.substring(CONTROL.length())).toList();
        require(rows.size() == COUNT + 4 && rows.getFirst().equals("begin tacz=true activeragdoll=true limitMs=12000")
                && rows.get(1).startsWith("pair ") && rows.get(COUNT + 2).equals("CAPTURE frames=8 review=pending")
                && rows.getLast().equals("END captured=true cleaned=true"), "Expected complete comparison and cleanup");
        one(lines, "SUMMARY ");
        one(lines, "VISUAL_DEFAULTS ");
        var p = PAIR.matcher(rows.get(1).substring(5));
        require(p.matches(), "Expected one confirmed matched pair");
        int vid = n(p, 2), vx = n(p, 3), vy = n(p, 4), sid = n(p, 6), sx = n(p, 7), sy = n(p, 8);
        int death = n(p, 9), first = n(p, 10), gap = n(p, 11);
        require(UUID.fromString(p.group(1)).toString().equals(p.group(1))
                && UUID.fromString(p.group(5)).toString().equals(p.group(5))
                && !p.group(1).equals(p.group(5)) && vid != sid && (first == vid || first == sid)
                && death > 0 && gap < 100_000, "Ambiguous pair or damage timing");
        require(Math.abs(vx - sx) >= 220 && Math.abs(vy - sy) <= 12, "Unequal or overlapping views");
        require(lines.stream().filter(s -> s.startsWith("VISUAL_RANGE ")).count() == 2, "Unexpected server deaths");
        int distance = range(lines, vid, death), other = range(lines, sid, death);
        require(Math.abs(distance - other) <= 50, "Unequal viewer distances");

        int prevEnd = Integer.MIN_VALUE, prevTick = 0;
        boolean goneV = false, goneS = false;
        for (int i = 0; i < COUNT; i++) {
            Matcher f = FRAME.matcher(rows.get(i + 2));
            require(f.matches() && n(f, 1) == i, "Missing or reordered frame " + i);
            int render = n(f, 2), read = n(f, 3), end = n(f, 4), tick = n(f, 5);
            String v = f.group(6), s = f.group(7);
            require(prevEnd < render && render <= read && read <= end && tick >= prevTick, "Bad timing " + i);
            if (i == 0) {
                require(v.equals("live") && s.equals("live") && tick <= death && end < -gap && end >= -1_000_000,
                        "Expected live baseline before either death");
            } else {
                require(render >= targetMs(i) * 1000 && end < endMs(i) * 1000 && tick >= death - 1
                        && !v.equals("live") && !s.equals("live"), "Missed common observation window " + i);
                require((!goneV || v.equals("absent")) && (!goneS || s.equals("absent")), "Identity reappeared");
                goneV = v.equals("absent");
                goneS = s.equals("absent");
            }
            prevEnd = end;
            prevTick = tick;
            Path path = root.resolve("control-" + i + ".png");
            require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) <= 4_000_000,
                    "Missing or oversized frame " + i);
            byte[] bytes = Files.readAllBytes(path);
            require(digest(bytes).equals(f.group(8)), "Digest mismatch " + i);
            var image = ImageIO.read(new ByteArrayInputStream(bytes));
            require(image != null && image.getWidth() == 1280 && image.getHeight() == 720, "Wrong framebuffer");
            String name = path.getFileName().toString();
            detail(image, vx, vy, "VANILLA", name);
            detail(image, sx, sy, "SOLDIER", name);
            emit("CONTEXT", name, bytes);
            System.out.println("BA_CONTROL_WINDOW frame=" + i + " dtUs=" + end + " tick=" + tick
                    + " vanilla=" + v + " soldier=" + s);
        }
        // Retain previews when a mod has bypassed the normal living-render event entirely.
        // Missing data, canceled Pre, Post or differences in counts never identify a mod.
        String vTrace = trace(lines, vid, death, false);
        String sTrace = trace(lines, sid, death, true);
        require(lines.stream().filter(s -> s.startsWith("VISUAL_RENDER ")).count() == 2,
                "Inconclusive render identity");
        System.out.println("BA_CONTROL_COMPARE vanilla=" + vTrace + " soldier=" + sTrace + " physics=unconfirmed");
        System.out.println("BA_CONTROL_SEQUENCE frames=8 review=pending");
    }

    private static String one(List<String> lines, String prefix) {
        var matches = lines.stream().filter(s -> s.startsWith(prefix)).toList();
        require(matches.size() == 1, "Inconclusive, missing or duplicate " + prefix);
        return matches.getFirst().substring(prefix.length());
    }

    private static int range(List<String> lines, int id, int tick) {
        var m = Pattern.compile("horizontalCm=\\d+ distanceCm=(\\d+)").matcher(
                one(lines, "VISUAL_RANGE id=" + id + " tick=" + tick + " "));
        require(m.matches(), "Invalid spectator distance");
        return n(m, 1);
    }

    private static String trace(List<String> lines, int id, int tick, boolean soldier) {
        var m = Pattern.compile("serverSoldier=" + soldier + " exactPillager=(true|false) pillagerType=(true|false) "
                + "renderer=([A-Za-z0-9_$]{1,96}) changed=false livePre=(\\d+) liveCanceled=(\\d+) livePost=(\\d+) "
                + "deadPre=(\\d+) deadCanceled=(\\d+) deadPost=(\\d+)").matcher(
                one(lines, "VISUAL_RENDER id=" + id + " tick=" + tick + " "));
        require(m.matches() && n(m, 4) > 0 && n(m, 5) <= n(m, 4) && n(m, 8) <= n(m, 7),
                "Inconclusive render trace for " + id);
        String path = n(m, 7) == 0 ? "no_dead_pre" : n(m, 9) > 0 ? "dead_post_seen"
                : n(m, 8) == n(m, 7) ? "dead_pre_all_canceled" : "dead_pre_without_post";
        return id + "/" + m.group(3) + "/exact-" + m.group(1) + "/type-" + m.group(2) + "/" + path;
    }

    private static int n(Matcher m, int group) { return Integer.parseInt(m.group(group)); }

    static String digest(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void detail(java.awt.image.BufferedImage image, int x, int y, String tag, String name)
            throws IOException {
        require(x >= 108 && x <= 1172 && y >= 108 && y <= 612, "Off-screen anchor");
        var bytes = new ByteArrayOutputStream();
        require(ImageIO.write(image.getSubimage(x - 108, y - 108, 216, 216), "png", bytes), "Missing PNG encoder");
        emit(tag, name, bytes.toByteArray());
    }

    private static void emit(String tag, String name, byte[] png) {
        String data = Base64.getEncoder().encodeToString(png);
        for (int i = 0; i < data.length(); i += 48_000)
            System.out.println("BA_CONTROL_" + tag + (i == 0 ? " " : "_CONT ") + name + " "
                    + data.substring(i, Math.min(data.length(), i + 48_000)));
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("CONTROL " + reason);
    }
}
