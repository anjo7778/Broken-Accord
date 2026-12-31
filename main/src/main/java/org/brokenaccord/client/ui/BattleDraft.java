package org.brokenaccord.client.ui;

import org.brokenaccord.BattleMenu.Action;
import org.brokenaccord.BattleMenu.Settings;
import org.brokenaccord.BattleMenu.Stage;
import org.brokenaccord.BattleMenu.View;

/** Unsent choices, kept while the player moves between setup and deployment. */
final class BattleDraft {
    Settings settings = Settings.DEFAULT;
    Action side = Action.NATO;
    boolean edited;

    /** An active battle fixes the settings. Otherwise offer the last ones until the player edits them. */
    Settings shown(View view) {
        if (view.stage() == Stage.ACTIVE) return view.settings();
        if (!edited && view.ready()) settings = view.settings();
        return settings;
    }

    void edit(Settings changed) {
        settings = changed;
        edited = true;
    }
}
