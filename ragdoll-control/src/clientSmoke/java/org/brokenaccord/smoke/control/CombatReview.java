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

/** Offline review within the hosted combat job. No image metric substitutes for visual review. */
public final class CombatReview {
    private static final int[] TARGET = {-1, -1, 0, 150, 325, 650, 1150, 1800, 3000};
    static final int COUNT = TARGET.length;
    static int targetMs(int i) { return TARGET[i]; }
    static int endMs(int i) { return TARGET[i] + (i < 5 ? 325 : 425); }
    private static final Pattern SUBJECT = Pattern.compile(
            "subject=([0-9a-f-]{36}) id=(\\d+) role=(vanilla|soldier|roster) tick=(\\d+) "
            + "source=tacz:(?:bullet|bullet_ignore_armor) projectile=([0-9a-f-]{36}) gun=tacz:m4a1 "
            + "shots=[1-9]\\d* damageParts=[1-9]\\d* confirmed=true");
    private static final Pattern FRAME = Pattern.compile(
            "frame=(\\d+) subject=([0-9a-f-]{36}) renderUs=(-?\\d+) readUs=(-?\\d+) dtUs=(-?\\d+) "
            + "tick=(\\d+) x=(\\d+) y=(\\d+) state=(live|hurt|dead|absent) nearby=(\\d+) sha256=([a-f0-9]{64})");

    static String role() {
        String role = System.getenv("BA_RAGDOLL_COMBAT");
        require("true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS"))
                && "true".equals(System.getenv("BA_ISOLATED_SCENE"))
                && "false".equals(System.getenv("BA_RAGDOLL_CONTROL"))
                && "false".equals(System.getenv("BA_LATE_OBSERVATION"))
                && ("vanilla".equals(role) || "soldier".equals(role) || "roster".equals(role)), "Expected combat opt-in");
        return role;
    }

    public static void main(String[] args) throws IOException {
        String role = role();
        require(args.length == 1, "Expected combat evidence directory");
        Path root = Path.of(args[0]);
        try (var files = Files.list(root)) {
            require(files.filter(p -> p.toString().endsWith(".png")).count() == COUNT, "Unexpected PNG count");
        }
        List<String> lines = Files.readAllLines(root.resolve("steps.log")).stream()
                .filter(line -> line.contains("BA_CLIENT "))
                .map(line -> line.substring(line.indexOf("BA_CLIENT ") + "BA_CLIENT ".length()).strip()).toList();
        require(lines.stream().noneMatch(s -> s.startsWith("FAIL") || s.contains("INCONCLUSIVE")),
                "Interrupted observation");
        var rows = lines.stream().filter(s -> s.startsWith("COMBAT_OBS "))
                .map(s -> s.substring("COMBAT_OBS ".length())).toList();
        require(rows.size() == COUNT + 4 && rows.getFirst().equals("begin role=" + role
                + " tacz=true activeragdoll=true limitMs=25000")
                && rows.get(COUNT + 2).equals("CAPTURE frames=9 review=pending")
                && rows.getLast().equals("END captured=true cleaned=true"), "Expected complete sequence and cleanup");
        one(lines, "VISUAL_DEFAULTS ");
        var p = SUBJECT.matcher(rows.get(1));
        require(p.matches() && p.group(3).equals(role), "Wrong combat subject");
        String uuid = p.group(1);
        int id = n(p, 2), death = n(p, 4);
        require(UUID.fromString(uuid).toString().equals(uuid)
                && UUID.fromString(p.group(5)).toString().equals(p.group(5)) && !uuid.equals(p.group(5))
                && death > 0, "Invalid identities");
        int prevEnd = Integer.MIN_VALUE, prevTick = 0;
        boolean gone = false;
        for (int i = 0; i < COUNT; i++) {
            var f = FRAME.matcher(rows.get(i + 2));
            require(f.matches() && n(f, 1) == i && f.group(2).equals(uuid), "Wrong subject or order " + i);
            int render = n(f, 3), read = n(f, 4), end = n(f, 5), tick = n(f, 6);
            int x = n(f, 7), y = n(f, 8);
            String state = f.group(9);
            require(prevEnd < render && render <= read && read <= end && tick >= prevTick, "Bad timing " + i);
            if (i < 2) {
                require(end < 0 && tick <= death && n(f, 10) == 0
                        && (state.equals("live") || (i == 1 && state.equals("hurt")))
                        && (i == 0 || end >= -500_000), "Expected live pre-death view " + i);
            } else {
                require(render >= targetMs(i) * 1000 && end < endMs(i) * 1000 && tick >= death - 1
                        && (state.equals("absent") || (!gone && state.equals("dead"))), "Missed death window " + i);
                gone = state.equals("absent");
            }
            prevEnd = end;
            prevTick = tick;
            Path path = root.resolve("combat-" + i + ".png");
            require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) <= 4_000_000,
                    "Missing or oversized frame " + i);
            byte[] bytes = Files.readAllBytes(path);
            require(digest(bytes).equals(f.group(11)), "Digest mismatch " + i);
            var image = ImageIO.read(new ByteArrayInputStream(bytes));
            require(image != null && image.getWidth() == 1280 && image.getHeight() == 720, "Wrong framebuffer");
            String name = path.getFileName().toString();
            detail(image, x, y, "DETAIL", name);
            emit("CONTEXT", name, bytes);
            System.out.println("BA_COMBAT_WINDOW frame=" + i + " dtUs=" + end + " tick=" + tick
                    + " state=" + state + " nearby=" + n(f, 10));
        }
        require(lines.stream().filter(s -> s.startsWith("VISUAL_RANGE ")).count() == 1
                && lines.stream().filter(s -> s.startsWith("VISUAL_RENDER ")).count() == 1,
                "Inconclusive single-subject identity");
        int distance = range(lines, id, death);
        require(distance > 0 && distance <= 1200, "Expected close combat");
        if (role.equals("roster")) {
            var roster = Pattern.compile("match=1 bots=1 side=EDC gun=tacz:ak47 outgoing=[1-9]\\d* "
                    + "firstTick=(\\d+) orders=[1-9]\\d* processedTick=(\\d+) deaths=1 live=1 pending=1")
                    .matcher(one(lines, "COMBAT_ROSTER subject=" + uuid + " id=" + id + " "));
            require(roster.matches() && n(roster, 1) > 0 && n(roster, 1) <= death
                    && n(roster, 2) >= death && n(roster, 2) <= death + 5
                    && n(roster, 2) <= prevTick, "Unverified roster casualty");
        }
        System.out.println("BA_COMBAT_TRACE role=" + role + " subject=" + uuid + " distanceCm=" + distance
                + " render=" + trace(lines, id, death, !role.equals("vanilla")) + " physics=unconfirmed");
        System.out.println("BA_COMBAT_SEQUENCE frames=9 review=pending");
    }

    private static String one(List<String> lines, String prefix) {
        var matches = lines.stream().filter(s -> s.startsWith(prefix)).toList();
        require(matches.size() == 1, "Inconclusive, missing or duplicate " + prefix);
        return matches.getFirst().substring(prefix.length());
    }

    private static int range(List<String> lines, int id, int tick) {
        var m = Pattern.compile("horizontalCm=\\d+ distanceCm=(\\d+)").matcher(
                one(lines, "VISUAL_RANGE id=" + id + " tick=" + tick + " "));
        require(m.matches(), "Invalid player distance");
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
        require(x >= 128 && x <= 1152 && y >= 128 && y <= 592, "Off-screen anchor");
        var bytes = new ByteArrayOutputStream();
        require(ImageIO.write(image.getSubimage(x - 128, y - 128, 256, 256), "png", bytes), "Missing PNG encoder");
        emit(tag, name, bytes.toByteArray());
    }

    private static void emit(String tag, String name, byte[] png) {
        String data = Base64.getEncoder().encodeToString(png);
        for (int i = 0; i < data.length(); i += 48_000)
            System.out.println("BA_COMBAT_" + tag + (i == 0 ? " " : "_CONT ") + name + " "
                    + data.substring(i, Math.min(data.length(), i + 48_000)));
    }

    private static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException("COMBAT_OBS " + reason);
    }
}
