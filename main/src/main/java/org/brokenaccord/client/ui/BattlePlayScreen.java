package org.brokenaccord.client.ui;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import net.minecraft.FileUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/** World choice for a custom game. Minecraft performs all world loading and creation. Quick Play never opens this page. */
public final class BattlePlayScreen extends BattleScreen {
    private static final String DEMO_NAME = "Broken Accord Demo";
    private BattleTextBox details;

    public BattlePlayScreen(Screen parent) {
        super(BattleTheme.text("play.custom", "Custom Game"), parent);
    }

    @Override protected boolean readsBattle() { return false; }
    @Override protected Backdrop backdrop() { return Backdrop.SQUAD; }

    /** Also runs when Minecraft's own world screens return here. */
    @Override public void added() { BattleUi.cancelWaiting(); }

    @Override protected void layout() {
        int x = left + 8;
        // Everything stays in the left half. The scene carries the rest of the page.
        int column = column(right - left < 400 ? 60 : 46);
        button(x, contentTop, column, BattleTheme.text("play.existing", "Choose a world"), () -> {
            BattleUi.waitForWorld();
            go(new SelectWorldScreen(this));
        });
        button(x, contentTop + 23, column, BattleTheme.text("play.create", "Create a world"), () -> {
            BattleUi.waitForWorld();
            CreateWorldScreen.openFresh(Minecraft.getInstance(), this);
        });
        button(x, contentTop + 46, column, BattleTheme.text("play.demo", "Quick demo world"), this::demo);
        // The first lines carry the save warning, so it shows without scrolling.
        details = addRenderableWidget(new BattleTextBox(x, contentTop + 72, column, contentBottom - contentTop - 72));
        footer(0, 3, BattleTheme.text("back", "Back"), this::onClose);
    }

    @Override protected void update() {
        details.text(BattleTheme.text("play.details", """
                Back up existing worlds first. Deployment moves you. Combat can hurt you. Gear and drops stay in the save.

                Quick demo creates a separate flat Survival save with commands on and natural mob spawning off.

                Setup opens after loading. The fight starts only when you confirm. Terrain stays as you find it until play changes it. There is no automatic repair.

                You can delete Broken Accord Demo from Minecraft Worlds when finished."""));
    }

    /** Always uses an unused folder, so an earlier demo or save is never overwritten. */
    private void demo() {
        Minecraft mc = Minecraft.getInstance();
        String folder;
        try {
            folder = FileUtil.findAvailableName(mc.getLevelSource().getBaseDir(), DEMO_NAME, "");
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not choose a demo world folder", error);
            say(BattleTheme.text("play.demo_failed", "Could not create a demo world folder. Create a world instead."));
            return;
        }
        GameRules rules = new GameRules();
        rules.getRule(GameRules.RULE_DOMOBSPAWNING).set(false, null);
        rules.getRule(GameRules.RULE_WEATHER_CYCLE).set(false, null);
        LevelSettings settings = new LevelSettings(DEMO_NAME, GameType.SURVIVAL, false, Difficulty.NORMAL, true,
                rules, WorldDataConfiguration.DEFAULT);
        BattleUi.waitForWorld();
        mc.createWorldOpenFlows().createFreshLevel(folder, settings,
                new WorldOptions(WorldOptions.randomSeed(), false, false),
                registries -> registries.registryOrThrow(Registries.WORLD_PRESET)
                        .getHolderOrThrow(WorldPresets.FLAT).value().createWorldDimensions(),
                this);
    }
}
