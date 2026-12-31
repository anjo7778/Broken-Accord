package org.brokenaccord;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPreset;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.ModList;

/** Isolated hosted discovery only. Never opens a directory supplied by a caller. */
public final class HostedCityWorld {
    public static final long SEED = 2026123101L;
    private static final String GENERATOR = "me.daddychurchill.CityWorld.worldgen.CityWorldChunkGenerator";
    private static final ResourceKey<WorldPreset> MODERN = ResourceKey.create(Registries.WORLD_PRESET,
            ResourceLocation.fromNamespaceAndPath("cityworld", "city"));
    private final Path home, folder;
    private final String suffix;
    private UUID owner;
    private volatile boolean selected;
    private boolean identified, reopened;
    private java.lang.ref.WeakReference<MinecraftServer> firstServer;
    private Identity firstIdentity;

    public void reopen(Minecraft mc, Runnable cancelled) throws IOException {
        require(mc.isSameThread() && mc.level == null && mc.getSingleplayerServer() == null
                && mc.player == null && selected && identified && !reopened && suffix.equals("first")
                && previousStopped(null) && folder.equals(folder.toRealPath())
                && Files.isRegularFile(folder.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS)
                && home.equals(mc.gameDirectory.toPath().toRealPath()), "first save unavailable or still active");
        mc.createWorldOpenFlows().openWorld(folderName(), cancelled);
    }

    private boolean previousStopped(MinecraftServer other) {
        MinecraftServer previous = firstServer.get();
        return previous == null || previous != other && previous.isStopped();
    }

    private static String digest(Path root) throws Exception {
        var md = java.security.MessageDigest.getInstance("SHA-256");
        try (var walk = Files.walk(root)) {
            var files = walk.filter(p -> p.toString().endsWith(".json")).sorted().toList();
            require(!files.isEmpty(), "empty settings export");
            for (var path : files) {
                require(path.toRealPath().equals(path) && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                        && Files.size(path) > 0 && Files.size(path) <= 4_194_304L, "invalid settings file");
                md.update(root.relativize(path).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                md.update((byte) 0);
                md.update(Files.readAllBytes(path));
                md.update((byte) 0);
            }
        }
        return java.util.HexFormat.of().formatHex(md.digest());
    }

    public record Identity(String generator, String style, String settings, String namingLanguage,
                           String stampedLanguage, BlockPos spawn, BlockPos feet, String content) {
        public boolean matches(Identity other) {
            return generator.equals(other.generator) && style.equals(other.style) && settings.equals(other.settings)
                    && namingLanguage.equals(other.namingLanguage) && stampedLanguage.equals(other.stampedLanguage)
                    && spawn.equals(other.spawn) && content.equals(other.content);
        }
    }

    private HostedCityWorld(Path home, String suffix) {
        this.home = home;
        this.suffix = suffix;
        this.folder = home.resolve("saves").resolve("BA-City-" + suffix);
    }

    public String folderName() { return folder.getFileName().toString(); }

    /** Use two independent fresh folders. Same-seed recovery is a separate check on the first folder. */
    public static HostedCityWorld create(Minecraft mc, Screen back, boolean control) throws IOException {
        require(mc.isSameThread() && back != null && mc.screen == back && mc.player == null
                && mc.level == null && mc.getSingleplayerServer() == null, "expected Home with no world");
        require(Boolean.getBoolean("brokenaccord.clientSmoke") && "true".equals(System.getenv("BA_CITYWORLD"))
                && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")), "hosted discovery only");
        Path home = mc.gameDirectory.toPath().toRealPath();
        require(home.equals(Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath())
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.getFileName().toString().startsWith("ba-client-city-")
                && mc.getLevelSource().getBaseDir().toRealPath().equals(home.resolve("saves")), "private home");
        var mods = ModList.get();
        require(mods.isLoaded("cityworld") && mods.isLoaded("tacz") && mods.isLoaded("activeragdoll")
                && !mods.isLoaded("lostcities") && !mods.isLoaded("journeymap"), "wrong generator profile");
        var session = new HostedCityWorld(home, control ? "control" : "first");
        require(Files.notExists(session.folder, LinkOption.NOFOLLOW_LINKS), "refusing occupied path");
        var rules = new GameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
        var settings = new LevelSettings(session.folderName(), GameType.SURVIVAL, false, Difficulty.NORMAL,
                true, rules, WorldDataConfiguration.DEFAULT);
        mc.createWorldOpenFlows().createFreshLevel(session.folderName(), settings,
                new WorldOptions(SEED, true, false), registries -> {
                    var preset = registries.registryOrThrow(Registries.WORLD_PRESET).getHolderOrThrow(MODERN);
                    var dimensions = preset.value().createWorldDimensions();
                    session.selected = true;
                    return dimensions;
                }, back);
        return session;
    }

    /** Bind the actual client entity UUID after joining the hosted development world. */
    public void bind(Minecraft mc) {
        require(mc.isSameThread() && mc.player != null && mc.level != null && mc.getSingleplayerServer() != null
                && selected && (owner == null || owner.equals(mc.player.getUUID())), "different client owner");
        owner = mc.player.getUUID();
    }

    /** Call on the integrated server. No block edits or route assignment. */
    public Identity identify(MinecraftServer server, boolean recovery) throws Exception {
        require(selected && owner != null && server.isSameThread() && server.isRunning() && !server.isPublished()
                && server.isSingleplayer() && server.getPlayerCount() == 1 && identified == recovery
                && !reopened && (!recovery || suffix.equals("first") && previousStopped(server)), "unexpected server or phase");
        var level = server.overworld();
        var player = server.getPlayerList().getPlayer(owner);
        require(player != null && player.level() == level && server.isSingleplayerOwner(player.getGameProfile())
                && player.isAlive() && player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL
                && level.getSeed() == SEED && server.getWorldData().getLevelName().equals(folderName())
                && folder.equals(server.getWorldPath(LevelResource.ROOT).toRealPath())
                && BrokenAccord.battle == null, "foreign save, player or battle");
        var generator = level.getChunkSource().getGenerator();
        Class<?> type = generator.getClass();
        require(GENERATOR.equals(type.getName()), "unexpected generator " + type.getName());
        Object style = type.getMethod("effectiveStyle").invoke(generator);
        Object entry = type.getMethod("effectiveSettingsEntry").invoke(generator);
        require(style instanceof Enum<?> e && e.name().equalsIgnoreCase("modern")
                && "cityworld:modern".equals(entry), "not original Modern " + style + " / " + entry);
        var context = type.getMethod("getContext", LevelHeightAccessor.class).invoke(generator, level);
        var settings = context.getClass().getMethod("getSettings").invoke(context);
        String naming = (String) settings.getClass().getField("language").get(settings);
        var stamp = (java.util.Optional<?>) type.getMethod("stampedLanguage").invoke(generator);
        String language = naming.isBlank() ? "default-en_us" : naming;
        String stamped = stamp.map(Object::toString).orElse("absent");
        String export = "ba-" + (recovery ? "recovery" : suffix);
        Path root = home.resolve("config/cityworld/exports").resolve(export);
        require(Files.notExists(root, LinkOption.NOFOLLOW_LINKS), "settings export already present");
        int result = server.getCommands().getDispatcher().execute("cityexport " + export,
                player.createCommandSourceStack().withSuppressedOutput());
        require(result > 0 && Files.isDirectory(root) && root.equals(root.toRealPath()), "settings export failed");
        require(language.matches("[A-Za-z0-9_-]{1,48}") && stamped.matches("[A-Za-z0-9_-]{1,48}"),
                "unexpected language");
        Identity evidence = new Identity(type.getName(), ((Enum<?>) style).name(), entry.toString(), language,
                stamped, level.getSharedSpawnPos().immutable(), player.blockPosition().immutable(), digest(root));
        BrokenAccord.LOG.info("BA_CLIENT CITYWORLD phase={} preset=cityworld:city seed={} folder={} export={} generator={} style={} settings={} language={} stamped={} spawn={},{},{} feet={},{},{} digest={}",
                recovery ? "RECOVERY" : suffix.equals("first") ? "FIRST" : "CONTROL", SEED, folderName(),
                export, evidence.generator(), evidence.style(), entry, language, stamped, evidence.spawn().getX(),
                evidence.spawn().getY(), evidence.spawn().getZ(), evidence.feet().getX(), evidence.feet().getY(),
                evidence.feet().getZ(), evidence.content());
        if (recovery) require(firstIdentity.matches(evidence), "reopened identity changed");
        else {
            firstServer = new java.lang.ref.WeakReference<>(server);
            firstIdentity = evidence;
        }
        identified = true;
        reopened = recovery;
        return evidence;
    }

    private static void require(boolean value, String message) {
        if (!value) throw new IllegalStateException("CityWorld discovery " + message);
    }
}
