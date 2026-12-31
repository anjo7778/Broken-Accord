package org.brokenaccord.smoke;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.FileUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.LevelResource;
import org.brokenaccord.client.ui.BattleUi;

/** Fixed initial world for the paired provider measurement. Ordinary capacity uses the real Quick demo button. */
final class HostedCapacityDemo {
    private static final String NAME = "Broken Accord Demo";

    static void create(Minecraft mc) throws IOException {
        String arm = System.getenv("BA_CAPACITY_SEARCH");
        Path home = mc.gameDirectory.toPath().toRealPath();
        Path saves = mc.getLevelSource().getBaseDir().toRealPath();
        if (!Boolean.getBoolean("brokenaccord.clientSmoke") || !Boolean.getBoolean("brokenaccord.expectCompat")
                || !"true".equals(System.getenv("BA_CAPACITY")) || !"true".equals(System.getenv("BA_ISOLATED_SCENE"))
                || !("nearest".equals(arm) || "control".equals(arm))
                || !"true".equals(System.getenv("GITHUB_ACTIONS")) || !"Linux".equals(System.getenv("RUNNER_OS"))
                || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                || !home.equals(Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath())
                || !home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                || !home.getFileName().toString().startsWith("ba-client-isolated-")
                || !saves.equals(home.resolve("saves")) || Files.exists(saves.resolve(NAME))
                || !NAME.equals(FileUtil.findAvailableName(saves, NAME, "")) || mc.level != null)
            throw new IllegalStateException("Expected an unused hosted search demo");
        var rules = new GameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
        rules.getRule(GameRules.RULE_SPAWN_RADIUS).set(0, null);
        var settings = new LevelSettings(NAME, GameType.SURVIVAL, false, Difficulty.NORMAL, true,
                rules, WorldDataConfiguration.DEFAULT);
        mc.createWorldOpenFlows().createFreshLevel(NAME, settings, new WorldOptions(21010074L, false, false),
                registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                        .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(), mc.screen);
    }

    static void setup(Minecraft mc) throws IOException {
        var server = mc.getSingleplayerServer();
        if (server == null || !server.isSingleplayer() || server.isPublished()
                || !server.getWorldPath(LevelResource.ROOT).toRealPath().equals(
                        mc.gameDirectory.toPath().toRealPath().resolve("saves").resolve(NAME)))
            throw new IllegalStateException("Expected the new private search world");
        mc.setScreen(BattleUi.setup(null));
    }
}
