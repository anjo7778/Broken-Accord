package org.brokenaccord;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.AABB;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Included in the development game test run only. */
@GameTestHolder("brokenaccord")
@PrefixGameTestTemplate(false)
public final class BattleGameTest {
    @GameTest(template = "arena", timeoutTicks = 960)
    public static void botBreakthrough(GameTestHelper helper) {
        boolean compat = Boolean.getBoolean("brokenaccord.expectCompat");
        boolean parallel = Boolean.getBoolean("brokenaccord.expectPerformance");
        helper.assertTrue(ModList.get().isLoaded("tacz") == compat, "Wrong TaCZ matrix leg");
        helper.assertTrue(ModList.get().isLoaded("activeragdoll") == compat, "Wrong Gore Ragdoll matrix leg");
        helper.assertTrue(ModList.get().isLoaded("brokenaccord_performance") == parallel, "Wrong targeting matrix leg");
        helper.assertTrue(BrokenAccord.battle == null, "Another battle is running");
        BlockPos mid = helper.absolutePos(new BlockPos(23, 1, 17));
        Battle battle = new Battle(helper.getLevel(), List.of(new Sector(mid, Direction.EAST, 6)), 4, 8, 35);
        BrokenAccord.battle = battle;
        helper.runAfterDelay(800, () -> {
            BrokenAccord.LOG.info("BA_GAME_TEST compat={} parallel={} {}", compat, parallel, battle.status());
            helper.assertTrue(battle.closed && battle.round.winner() != null, "No natural winner");
            helper.assertTrue(BrokenAccord.battle == null, "Active match leaked");
            helper.assertTrue(battle.spawns >= 8, "Both squads must deploy");
            helper.assertTrue(battle.hits > 0 && battle.deaths > 0, "No combat hits or casualties");
            if (compat) {
                helper.assertTrue(battle.weapons.shots > 0 && battle.weapons.arrows == 0, "Expected TaCZ shots without fallback");
                helper.assertTrue(battle.weapons.ragdoll, "Gore Ragdoll missing");
            } else helper.assertTrue(battle.weapons.arrows > 0, "Vanilla fallback never fired");
            if (parallel) helper.assertTrue(battle.targeting.accepted > 0 && battle.targeting.applied > 0,
                    "No parallel decision applied");
            helper.assertTrue(helper.getLevel().getEntitiesOfClass(Soldier.class, new AABB(mid).inflate(40),
                    bot -> bot.battle == battle && bot.isAlive()).isEmpty(), "Surviving soldier leaked");
            helper.succeed();
        });
    }
}
