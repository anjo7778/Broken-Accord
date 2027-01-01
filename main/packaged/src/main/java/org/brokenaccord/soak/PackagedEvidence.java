package org.brokenaccord.soak;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.ModList;
import org.brokenaccord.BattleMenu.Settings;
import org.brokenaccord.BrokenAccord;

/** Evidence for a fresh Actions job. File identity comes from the loader, never an expected digest. */
final class PackagedEvidence {
    private static final String MAIN = "brokenaccord-0.1.0.jar";
    private static final String PERFORMANCE = "brokenaccord-performance-1.0.0.jar";
    private static final Map<String, String> FILES = Map.of(
            "brokenaccord", MAIN, "brokenaccord_performance", PERFORMANCE,
            "tacz", "tacz.jar", "activeragdoll", "gore.jar", "ragdollified", "ragdollified.jar");
    private final Map<String, Object> identity = new LinkedHashMap<>();
    final Path home;
    final Settings settings;
    final boolean rifles;

    PackagedEvidence(Minecraft mc) throws Exception {
        require(Boolean.getBoolean("brokenaccord.packagedObserver")
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")), "Hosted packaged observer only");
        home = Path.of(System.getenv("BA_SOAK_HOME")).toRealPath();
        require(home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-soak-")
                && home.equals(mc.gameDirectory.toPath().toRealPath())
                && home.resolve("saves").equals(mc.getLevelSource().getBaseDir().toRealPath())
                && mc.level == null, "Invalid world location");
        try (var saves = Files.list(home.resolve("saves"))) {
            require(saves.findAny().isEmpty(), "Nonempty save directory");
        }
        for (String name : List.of("GITHUB_SHA", "GITHUB_RUN_ID", "GITHUB_RUN_ATTEMPT")) {
            String value = Objects.requireNonNull(System.getenv(name));
            require(value.matches(name.equals("GITHUB_SHA") ? "[a-f0-9]{40}" : "[1-9][0-9]*"), "Invalid job identity");
            identity.put(name, value);
        }
        String scale = System.getenv("BA_SCALE");
        int bots = switch (scale) {
            case "full" -> 8;
            case "small" -> 4;
            case "tiny" -> 2;
            default -> throw new IllegalArgumentException("Unknown scale");
        };
        String variant = System.getenv("BA_SOAK_VARIANT");
        boolean field = "ragdollified".equals(variant);
        require(field == "true".equals(System.getenv("BA_RAGDOLLIFIED")), "Unexpected provider selector");
        if (field) require(bots == 8 && "1".equals(System.getenv("BA_PLAYER_DEMO"))
                && !"1".equals(System.getenv("BA_SOAK_PREFLIGHT"))
                && !ModList.get().isLoaded("brokenaccord_trauma"), "Wrong player trial");
        settings = field ? new Settings(8, 30, 120) : new Settings(bots, 100, 90);
        Set<String> expected = switch (variant) {
            case "standalone" -> Set.of(MAIN);
            case "rifle" -> Set.of(MAIN, "tacz.jar");
            case "mods" -> Set.of(MAIN, "tacz.jar", "gore.jar");
            case "ragdollified" -> Set.of(MAIN, "tacz.jar", "ragdollified.jar");
            case "rifle-performance" -> Set.of(MAIN, "tacz.jar", PERFORMANCE);
            case "combined" -> Set.of(MAIN, "tacz.jar", "gore.jar", PERFORMANCE);
            default -> throw new IllegalArgumentException("Unknown variant");
        };
        rifles = expected.contains("tacz.jar");
        Map<String, String> loaded = new TreeMap<>();
        var mods = ModList.get();
        for (var entry : FILES.entrySet()) {
            String id = entry.getKey(), name = entry.getValue();
            require(mods.isLoaded(id) == expected.contains(name), "Unexpected loaded mod set");
            if (!mods.isLoaded(id)) continue;
            Path file = mods.getModFileById(id).getFile().getFilePath().toRealPath();
            require(Files.isRegularFile(file) && file.equals(home.resolve("stage").resolve(name)), "Wrong jar origin");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = new java.security.DigestInputStream(Files.newInputStream(file), digest)) {
                input.transferTo(OutputStream.nullOutputStream());
            }
            loaded.put(name, HexFormat.of().formatHex(digest.digest()));
            if (name.equals(MAIN)) checkClass(file, BrokenAccord.class);
            if (name.equals(PERFORMANCE)) checkClass(file, Class.forName(
                    "dev.brokenaccord.performance.TargetingApi", false, getClass().getClassLoader()));
        }
        String minecraft = SharedConstants.getCurrentVersion().getName();
        String neo = mods.getModContainerById("neoforge").orElseThrow().getModInfo().getVersion().toString();
        int javaVersion = Runtime.version().feature();
        require("1.21.1".equals(minecraft) && "21.1.262".equals(neo) && javaVersion == 21, "Unexpected runtime");
        identity.put("launch", "packaged-singleplayer");
        identity.put("minecraft", minecraft);
        identity.put("neoforge", neo);
        identity.put("java", javaVersion);
        identity.put("variant", variant);
        identity.put("packaged", loaded);
        identity.put("scale", scale);
        identity.put("botsPerSide", bots);
        identity.put("tickets", settings.tickets());
        identity.put("secondsPerSector", settings.secondsPerSector());
        System.out.println("BA_SOAK_LOADED variant=" + variant + " scale=" + scale + " files=" + loaded);
    }

    private static void checkClass(Path file, Class<?> type) throws IOException {
        String name = type.getName().replace('.', '/') + ".class";
        try (JarFile jar = new JarFile(file.toFile());
             var expected = jar.getInputStream(jar.getJarEntry(name));
             var actual = type.getResourceAsStream("/" + name)) {
            require(actual != null && Arrays.equals(expected.readAllBytes(), actual.readAllBytes()),
                    "Loaded class resource differs from inspected jar");
        }
    }

    void save(SoakSession session, boolean complete) throws IOException {
        require(!complete || session.coverageMet(), "Incomplete session");
        Map<String, Object> trace = new LinkedHashMap<>(identity);
        trace.put("rounds", session.rounds());
        trace.put("soldierFallbacks", session.soldierFallbacks());
        trace.put("targetingFailures", session.targetingFailures());
        trace.put("end", complete ? "complete" : "partial");
        // The launcher inserts the measured error count after observing shutdown.
        Path temp = Files.createTempFile(home, "checkpoint-", ".json");
        Files.writeString(temp, new Gson().toJson(trace));
        Files.move(temp, home.resolve(complete ? "trace.json" : "partial.json"),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalStateException(reason);
    }
}
