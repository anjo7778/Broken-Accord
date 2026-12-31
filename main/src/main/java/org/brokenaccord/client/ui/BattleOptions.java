package org.brokenaccord.client.ui;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import net.neoforged.fml.loading.FMLPaths;

/** Presentation preferences for this installation. Never stored in a world. */
final class BattleOptions {
    private BattleOptions() {}

    static boolean replaceTitle = true;
    static boolean reducedMotion;
    static boolean hud = true;

    private static Path file() { return FMLPaths.CONFIGDIR.get().resolve("brokenaccord-ui.properties"); }

    static void load() {
        Path file = file();
        if (!Files.isRegularFile(file)) return;
        Properties stored = new Properties();
        try (var in = Files.newBufferedReader(file)) {
            stored.load(in);
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not read Broken Accord interface settings", error);
            return;
        }
        replaceTitle = Boolean.parseBoolean(stored.getProperty("replaceTitle", "true"));
        reducedMotion = Boolean.parseBoolean(stored.getProperty("reducedMotion", "false"));
        hud = Boolean.parseBoolean(stored.getProperty("hud", "true"));
    }

    /** Returns false when the choice only lasts for this session. */
    static boolean save() {
        Properties stored = new Properties();
        stored.setProperty("replaceTitle", Boolean.toString(replaceTitle));
        stored.setProperty("reducedMotion", Boolean.toString(reducedMotion));
        stored.setProperty("hud", Boolean.toString(hud));
        try {
            Files.createDirectories(file().getParent());
            try (var out = Files.newBufferedWriter(file())) {
                stored.store(out, "Broken Accord interface");
            }
            return true;
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not save Broken Accord interface settings", error);
            return false;
        }
    }
}
