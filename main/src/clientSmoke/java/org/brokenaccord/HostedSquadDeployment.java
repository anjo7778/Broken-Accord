package org.brokenaccord;

import org.brokenaccord.BattleMenu.Role;
import static org.brokenaccord.HostedDeployment.check;

/** Verify the opt-in controller in an ordinary NATO deployment, all the way to a natural result. */
final class HostedSquadDeployment {
    private int peak, samples;

    void start(Battle current) {
        var counts = current.profileCounters();
        check(counts.get("matchId") == 1 && counts.get("botsPerSide") == 8 && current.ordersIssued == 0
                && current.squads != null && current.lanes == null && current.scoreObserver == null
                && current.weapons.available() && current.weapons.ragdoll && current.round.sectors == 2
                && current.round.tickets() == 30 && current.round.seconds() == 35, "first order");
        current.scoreObserver = (tick, sector, nato, edc, alive, pending, due, replacements, points) -> {
            samples++;
            if (points > peak) {
                peak = points;
                BrokenAccord.LOG.info("BA_CLIENT SQUAD SCORE tick={} sector={} nato={} edc={} points={}",
                        tick, sector, nato, edc, points);
            }
        };
        BrokenAccord.LOG.info("BA_CLIENT SQUAD START match=1 side=NATO bots=8 tickets=30 seconds=35 sectors=2");
    }

    Role finish(Battle battle, int present) {
        var server = battle.level.getServer();
        var row = BrokenAccord.lastRound(server.overworld()).orElseThrow();
        var stats = battle.squads.stats();
        BrokenAccord.LOG.info("BA_CLIENT SQUAD OBSERVED orders={} nato={} edc={} movedNato={} movedEdc={} reachedNato={} reachedEdc={} passes={} fallbacks={} retained={} peak={} samples={} present={} playerSeconds={} playerDeaths={} shots={} hits={} deaths={} replacements={} winner={} maxNanos={} totalNanos={}",
                battle.ordersIssued, stats.natoOrders(), stats.edcOrders(), stats.natoMoved(), stats.edcMoved(),
                battle.natoOnPoint, battle.edcOnPoint, stats.passes(), stats.fallbacks(), stats.retained(),
                peak, samples, present, row.natoPlayerSeconds(), row.playerDeaths(), row.rifleShots(), battle.hits,
                battle.deaths, battle.replacements, row.winner(), stats.maxNanos(), stats.totalNanos());
        check(row.matchId() == 1 && (row.winner() == Role.NATO || row.winner() == Role.EDC)
                && row.natoDeployed() == 8 && row.edcDeployed() == 8 && row.natoPlayerSeconds() > 0
                && row.edcPlayerSeconds() == 0 && row.spectatorSeconds() == 0 && row.watcherSeconds() == 0
                && row.playerDeaths() == row.playerCombatDeaths() && present > 0 && samples > 0 && peak > 0,
                "role or score");
        check(stats.passes() > 0 && stats.natoOrders() > 0 && stats.edcOrders() > 0
                && stats.totalNanos() >= stats.maxNanos() && stats.maxNanos() > 0
                && stats.natoOrders() + stats.edcOrders() == battle.ordersIssued
                && stats.natoMoved() > 0 && stats.edcMoved() > 0 && stats.fallbacks() == 0
                && battle.natoOnPoint > 0 && battle.edcOnPoint > 0 && battle.localTargets > 0
                && battle.ordersIssued == battle.fallbackScans && battle.providerTargets == 0
                && row.rifleShots() > 0 && row.arrowsFired() == 0 && battle.hits > 0 && battle.deaths > 0
                && row.soldierFallbacks() == 0 && row.targetingFailures() == 0, "live orders");
        check(stats.closed() && stats.retained() == 0 && battle.scoreObserver == null
                && row.remainingSoldiers() == 0 && row.remainingArrows() == 0 && battle.arrows.isEmpty()
                && BrokenAccord.battle == null && BrokenAccord.profileCounters(server.overworld()).isEmpty(), "cleanup");
        return row.winner();
    }
}
