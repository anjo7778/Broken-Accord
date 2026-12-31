package org.brokenaccord;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.brokenaccord.firelane.FriendlyBody;
import org.brokenaccord.firelane.LaneDecision;
import org.brokenaccord.firelane.LaneSample;
import org.brokenaccord.firelane.Point3;
import org.brokenaccord.lanesampling.Sampling;

/** Server-only observations for one real 8v8 lane comparison arm. Never changes entities or decisions. */
public final class HostedLanePairAudit {
    // At most 16 shooters every 5 ticks for 1,400 ticks. Bound retained evidence on broken runs too.
    private static final int LIMIT = 5000;
    private final Battle battle;
    private final long match;
    private final boolean guarded;
    private final long start;
    private int sequence, emitted, joined, attached, missing, contacts, unknown, bad, waits, resolved;
    private int grouped, allowed, discharged, longest, firstShot = -1;
    private boolean stopped;
    private Attempt current;
    private final Map<UUID, Flight> flights = new HashMap<>();
    private final Set<UUID> contacted = new HashSet<>();
    private final Map<UUID, List<Hold>> pending = new HashMap<>();

    private static final class Attempt {
        final UUID shooter, target;
        final int seq, tick;
        LaneSample sample;
        LaneDecision decision;
        int observed;

        Attempt(Soldier actor, int seq, int tick) {
            shooter = actor.getUUID();
            target = actor.getTarget() == null ? null : actor.getTarget().getUUID();
            this.seq = seq;
            this.tick = tick;
        }
    }

    private record Flight(Attempt shot, Vec3 start, Vec3 velocity) {}

    private static final class Hold {
        final int first, sequence, sector;
        final UUID target, blocker;
        int last, count, clear = -1;

        Hold(Attempt a, int sector) {
            first = last = a.tick;
            sequence = a.seq;
            this.sector = sector;
            target = a.target;
            blocker = a.decision.friendly();
        }
    }

    HostedLanePairAudit(Battle battle, long match, boolean guarded) {
        this.battle = battle;
        this.match = match;
        this.guarded = guarded;
        start = battle.level.getGameTime();
        NeoForge.EVENT_BUS.register(this);
    }

    private int now() { return Math.toIntExact(battle.level.getGameTime() - start); }

    void begin(Soldier actor) {
        if (current != null || stopped || sequence >= LIMIT) throw new IllegalStateException("Lane audit overflow");
        current = new Attempt(actor, ++sequence, now());
        if (current.target == null) bad++;
    }

    void sampled(Sampling sample, LaneDecision decision) {
        current.sample = sample.sample();
        current.decision = decision;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void join(EntityJoinLevelEvent event) {
        if (current == null || event.getLevel() != battle.level
                || !(event.getEntity() instanceof Projectile projectile)
                || !(projectile.getOwner() instanceof Soldier owner) || owner.battle != battle
                || !owner.getUUID().equals(current.shooter)) return;
        if (flights.size() >= LIMIT) throw new IllegalStateException("Lane projectile overflow");
        var flight = new Flight(current, projectile.position(), projectile.getDeltaMovement());
        if (flights.putIfAbsent(projectile.getUUID(), flight) != null) bad++;
        current.observed++;
        joined++;
    }

    void end(boolean fired) {
        var a = current;
        current = null;
        if (fired) {
            if (firstShot < 0) firstShot = a.tick;
            emitted++;
            if (a.observed > 0) attached++; else missing++;
        } else if (a.observed != 0) bad++;
        if (!guarded) return;
        if (a.decision == null || a.decision.action() == LaneDecision.Action.RECHECK) {
            bad++;
            return;
        }
        if (!a.decision.mayFire()) {
            var groups = pending.computeIfAbsent(a.shooter, unused -> new ArrayList<>());
            var last = groups.isEmpty() ? null : groups.getLast();
            if (last == null || last.clear >= 0 || !last.blocker.equals(a.decision.friendly())
                    || !java.util.Objects.equals(last.target, a.target) || last.last + Battle.STEP != a.tick) {
                last = new Hold(a, battle.round.index());
                groups.add(last);
                grouped++;
            }
            last.last = a.tick;
            last.count++;
            waits++;
            return;
        }
        var groups = pending.get(a.shooter);
        if (groups == null) return;
        for (var hold : groups) if (hold.clear < 0) hold.clear = a.tick;
        if (fired) resolve(a.shooter, "SHOT", a);
    }

    // A hold may outlive its target, a changed blocker, or a clear attempt waiting for the weapon.
    // Keep the original identities until this shooter discharges or leaves this sector.
    private void resolve(UUID shooter, String reason, Attempt shot) {
        var groups = pending.remove(shooter);
        if (groups == null) return;
        int tick = now();
        for (var hold : groups) {
            int duration = tick - hold.first;
            if (shot != null) {
                discharged += hold.count;
                longest = Math.max(longest, duration);
                if (hold.clear < 0) bad++;
            }
            if (hold.clear >= 0) allowed += hold.count;
            resolved += hold.count;
            BrokenAccord.LOG.info("BA_LANE_PAIR DELAY match={} seq={} sector={} shooter={} blocker={} target={} first={} last={} waits={} clear={} end={} reason={} firedSeq={} sameTarget={}",
                    match, hold.sequence, hold.sector + 1, shooter, hold.blocker, hold.target, hold.first, hold.last,
                    hold.count, hold.clear, tick, reason, shot == null ? -1 : shot.seq,
                    shot != null && java.util.Objects.equals(hold.target, shot.target));
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void death(LivingDeathEvent event) {
        if (event.getEntity() instanceof Soldier actor && actor.battle == battle)
            resolve(actor.getUUID(), "DEATH", null);
    }

    @SubscribeEvent
    public void leave(EntityLeaveLevelEvent event) {
        if (event.getLevel() != battle.level) return;
        var entity = event.getEntity();
        flights.remove(entity.getUUID());
        if (entity instanceof Soldier actor && actor.battle == battle) {
            var groups = pending.get(actor.getUUID());
            if (groups != null) resolve(actor.getUUID(), battle.closed ? "END"
                    : actor.isDeadOrDying() ? "DEATH"
                    : groups.getFirst().sector != battle.round.index() ? "TRANSFER" : "REMOVED", null);
        }
    }

    private static String xyz(double x, double y, double z) {
        return Math.round(x * 1000) + "," + Math.round(y * 1000) + "," + Math.round(z * 1000);
    }
    private static String xyz(Point3 p) { return xyz(p.x(), p.y(), p.z()); }
    private static String xyz(Vec3 p) { return xyz(p.x, p.y, p.z); }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void damage(LivingIncomingDamageEvent event) {
        if (!event.isCanceled() || !(event.getSource().getEntity() instanceof Soldier shooter)
                || !(event.getEntity() instanceof Soldier victim) || shooter == victim
                || shooter.battle != battle || victim.battle != battle || shooter.side != victim.side
                || battle.closed || BrokenAccord.battle != battle) return;
        contacts++;
        var direct = event.getSource().getDirectEntity();
        UUID projectile = direct instanceof Projectile ? direct.getUUID() : null;
        var flight = flights.get(projectile);
        boolean linked = flight != null && flight.shot.shooter.equals(shooter.getUUID());
        if (!linked) {
            unknown++;
            BrokenAccord.LOG.info("BA_LANE_PAIR UNKNOWN match={} tick={} shooter={} victim={} direct={}",
                    match, now(), shooter.getUUID(), victim.getUUID(), projectile);
            return;
        }
        if (contacted.size() >= LIMIT) throw new IllegalStateException("Lane contact overflow");
        boolean distinct = contacted.add(projectile);
        var a = flight.shot;
        FriendlyBody body = null;
        if (a.sample != null) for (var candidate : a.sample.bodies()) {
            if (candidate.id().equals(victim.getUUID())) body = candidate;
        }
        if (guarded && (a.decision == null || !a.decision.mayFire())) bad++;
        var box = victim.getBoundingBox();
        BrokenAccord.LOG.info("BA_LANE_PAIR CONTACT match={} seq={} launch={} tick={} projectile={} distinct={} shooter={} victim={} target={} muzzle={} velocity={} intended={} aim={} lower={} upper={} motion={} directPos={} hitLower={} hitUpper={}",
                match, a.seq, a.tick, now(), projectile, distinct, a.shooter, victim.getUUID(), a.target,
                xyz(flight.start), xyz(flight.velocity), a.sample == null ? "na" : xyz(a.sample.shot().start()),
                a.sample == null ? "na" : xyz(a.sample.shot().end()), body == null ? "na" : xyz(body.min()),
                body == null ? "na" : xyz(body.max()), body == null ? "na" : xyz(body.velocity()),
                xyz(direct.position()), xyz(box.minX, box.minY, box.minZ), xyz(box.maxX, box.maxY, box.maxZ));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void tick(ServerTickEvent.Post event) {
        if (event.getServer() == battle.level.getServer() && battle.closed) release();
    }

    private void release() {
        if (stopped) return;
        for (UUID id : List.copyOf(pending.keySet())) resolve(id, "END", null);
        flights.clear();
        stopped = true;
        NeoForge.EVENT_BUS.unregister(this);
    }

    boolean finish(int attempts, int shots, int canceled, int held) {
        if (!stopped) {
            bad++;
            release();
        }
        if (current != null || !flights.isEmpty() || !pending.isEmpty() || sequence != attempts || emitted != shots
                || contacts != canceled || waits != held || resolved != waits || attached + missing != emitted
                || discharged > allowed || allowed > waits || (guarded && discharged == 0)) bad++;
        BrokenAccord.LOG.info("BA_LANE_PAIR AUDIT match={} guarded={} attempts={} firstShot={} shots={} linkedShots={} unobserved={} spawned={} contacts={} unique={} unknown={} waits={} groups={} allowed={} discharged={} maxShotTicks={} failures={} released={}",
                match, guarded, sequence, firstShot, emitted, attached, missing, joined, contacts, contacted.size(),
                unknown, waits, grouped, allowed, discharged, longest, bad, stopped);
        contacted.clear();
        return bad == 0;
    }
}
