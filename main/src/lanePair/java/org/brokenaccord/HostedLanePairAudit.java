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
    private int nearAttempts, nearShots, nearChecked, nearHolds, nearDamage, nearOffTarget;
    private final Set<UUID> damaging = new HashSet<>();
    private Attempt current;
    private final Map<UUID, Flight> flights = new HashMap<>();
    // Guarded bows only. Buffer at most sixteen observations per live projectile.
    // Emit the prefix on its first allied cancellation, then complete the short history.
    private final Map<UUID, History> histories = new HashMap<>();
    private int historiesStarted, historiesEnded, historiesEmitted, historyRows, overflow;

    private final class History {
        final Projectile arrow;
        final Attempt shot;
        final List<String> prior = new ArrayList<>(8);
        // Only for guarded arrows. Keep lifetime counters separate from the two-tick prefix.
        final Map<UUID, Streak> repeats = new HashMap<>();
        int firstTick = -1, lastTick = -1, firstAge, lastAge, streak, maxStreak, maxVictim;
        int events, distinctTicks, later, intended;
        long laterMilli;
        int count;
        boolean emitting;

        History(Projectile arrow, Attempt shot) {
            this.arrow = arrow;
            this.shot = shot;
            historiesStarted++;
        }

        void add(String kind, String data) {
            int tick = now(), age = tick - shot.tick;
            if (age > 2 && !kind.equals("CANCEL")) return;
            if (count >= 16) {
                overflow++;
                return;
            }
            String row = "match=" + match + " seq=" + shot.seq + " projectile=" + arrow.getUUID()
                    + " index=" + (++count) + " tick=" + tick + " age=" + age + " kind=" + kind
                    + " pos=" + xyz(arrow.position()) + " velocity=" + xyz(arrow.getDeltaMovement()) + data;
            if (emitting) emit(row);
            else prior.add(row);
        }

        void cancel(Soldier victim) {
            historiesEmitted++;
            emitting = true;
            prior.forEach(this::emit);
            prior.clear();
            add("CANCEL", " victim=" + victim.getUUID() + " canceled=true");
        }

        void contact(Soldier victim, boolean distinct) {
            if (distinct != !emitting) throw new IllegalStateException("Arrow contact boundary");
            int tick = now();
            if (distinct) {
                cancel(victim);
                firstTick = tick;
                firstAge = arrow.tickCount;
            }
            if (++events > LIMIT || tick < lastTick || arrow.tickCount < lastAge)
                throw new IllegalStateException("Arrow contact sequence");
            if (lastTick != tick) {
                distinctTicks++;
                streak = lastTick == tick - 1 ? streak + 1 : 1;
                maxStreak = Math.max(maxStreak, streak);
            }
            lastTick = tick;
            lastAge = arrow.tickCount;
            var same = repeats.computeIfAbsent(victim.getUUID(), ignored -> new Streak());
            if (repeats.size() > 32) throw new IllegalStateException("Arrow victim overflow");
            same.observe(tick);
            maxVictim = Math.max(maxVictim, same.run);
        }

        void damageAfter(Soldier victim, net.minecraft.world.entity.Entity source, float amount) {
            if (!emitting) return;
            if (++later > 16 || !Float.isFinite(amount) || victim.side == shot.side
                    || source instanceof Soldier shooter && !shot.shooter.equals(shooter.getUUID()))
                throw new IllegalStateException("Unexpected post-cancel damage");
            boolean target = victim.getUUID().equals(shot.target);
            if (target) intended++;
            int milli = Math.round(amount * 1000);
            laterMilli += milli;
            BrokenAccord.LOG.info("BA_LANE_PAIR LATER match={} seq={} projectile={} index={} tick={} actorAge={} contacts={} victim={} intended={} milli={} sourceMatches={}",
                    match, shot.seq, arrow.getUUID(), later, now(), arrow.tickCount, events,
                    victim.getUUID(), target, milli, source != null && source.getUUID().equals(shot.shooter));
        }

        private String exitPath(String cause) {
            if (!cause.equals("LEAVE")) return "AUDIT_END";
            // A deferred notification may have no useful caller. Never guess from the age alone.
            return StackWalker.getInstance().walk(stack -> stack.limit(64).map(f -> {
                String name = f.getMethodName();
                if (f.getClassName().equals(Battle.class.getName())) {
                    if (name.equals("release")) return "BATTLE_RELEASE";
                    if (name.startsWith("lambda$tick$") && arrow.tickCount > 100) return "BATTLE_EXPIRY";
                }
                if (f.getClassName().equals("net.minecraft.world.entity.projectile.AbstractArrow")
                        && name.equals("onHitEntity")) return "ARROW_ENTITY";
                return "";
            }).filter(label -> !label.isEmpty()).findFirst().orElse("UNKNOWN"));
        }

        void report(String cause) {
            var reason = arrow.getRemovalReason();
            BrokenAccord.LOG.info("BA_LANE_PAIR LIFETIME match={} seq={} projectile={} first={} last={} firstActorAge={} lastActorAge={} events={} ticks={} victims={} streak={} sameVictim={} later={} intended={} milli={} stop={} actorAge={} cause={} removed={} reason={} path={} closed={}",
                    match, shot.seq, arrow.getUUID(), firstTick, lastTick, firstAge, lastAge, events,
                    distinctTicks, repeats.size(), maxStreak, maxVictim, later, intended, laterMilli, now(),
                    arrow.tickCount, cause, arrow.isRemoved(), reason == null ? "NONE" : reason.name(),
                    exitPath(cause), battle.closed);
            repeats.clear();
        }

        void emit(String row) {
            historyRows++;
            BrokenAccord.LOG.info("BA_LANE_PAIR HISTORY {}", row);
        }

        void finish(String cause) {
            historiesEnded++;
            if (emitting) report(cause);
            if (emitting) BrokenAccord.LOG.info(
                    "BA_LANE_PAIR HISTORY_END match={} seq={} projectile={} tick={} count={} cause={}",
                    match, shot.seq, arrow.getUUID(), now(), count, cause);
            prior.clear();
        }
    }
    private final Set<UUID> contacted = new HashSet<>();
    private final Map<UUID, List<Hold>> pending = new HashMap<>();

    private static final class Streak {
        int last = -1, run;
        void observe(int tick) {
            if (last == tick) return;
            run = last == tick - 1 ? run + 1 : 1;
            last = tick;
        }
    }
    private static final class Attempt {
        final UUID shooter, target;
        final Side side;
        final int seq, tick;
        LaneSample sample;
        LaneDecision decision;
        int observed;
        boolean near, checked, overlap, inside;
        net.minecraft.world.phys.AABB sourceBox;
        Vec3 muzzle;
        net.minecraft.world.phys.AABB box;
        UUID projectile;
        LaneDecision direct;

        Attempt(Soldier actor, int seq, int tick) {
            shooter = actor.getUUID();
            side = actor.side;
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
        else if (!actor.rifle) {
            current.muzzle = new Vec3(actor.getX(), actor.getEyeY() - 0.1, actor.getZ());
            current.box = actor.getTarget().getBoundingBox();
            current.sourceBox = actor.getBoundingBox();
            current.overlap = current.sourceBox.intersects(current.box);
            current.inside = current.box.contains(current.muzzle);
            current.near = current.box.inflate(0.3).contains(current.muzzle);
        }
    }

    void sampled(Sampling sample, LaneDecision decision) {
        current.sample = sample.sample();
        current.decision = decision;
        var lanes = battle.lanes;
        current.direct = lanes.guardExpandedBow ? lanes.unextended : decision;
        current.checked = lanes.guardExpandedBow && lanes.checkedFirstStep;
        if (current.direct == null || current.checked != (lanes.guardExpandedBow && current.near
                && current.direct.mayFire()) || (!current.checked && !decision.equals(current.direct))) bad++;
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
        else if (guarded && projectile instanceof net.minecraft.world.entity.projectile.Arrow) {
            var history = new History(projectile, current);
            histories.put(projectile.getUUID(), history);
            history.add("JOIN", "");
        }
        if (current.near) {
            if (current.observed != 0 || projectile.position().distanceToSqr(current.muzzle) > 1e-10) bad++;
            current.projectile = projectile.getUUID();
        }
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
        if (a.near) {
            nearAttempts++;
            if (fired) nearShots++;
            if (a.checked) nearChecked++;
            if (a.checked && a.decision != null && a.decision.action() == LaneDecision.Action.WAIT) nearHolds++;
            if (fired != (a.projectile != null)) bad++;
            BrokenAccord.LOG.info("BA_LANE_PAIR NEAR match={} seq={} tick={} shooter={} target={} muzzle={} lower={} upper={} sourceLower={} sourceUpper={} overlap={} inside={} expanded300=true direct={} checked={} final={} blocker={} fired={} projectile={}",
                    match, a.seq, a.tick, a.shooter, a.target, xyz(a.muzzle),
                    xyz(a.box.minX, a.box.minY, a.box.minZ), xyz(a.box.maxX, a.box.maxY, a.box.maxZ),
                    xyz(a.sourceBox.minX, a.sourceBox.minY, a.sourceBox.minZ),
                    xyz(a.sourceBox.maxX, a.sourceBox.maxY, a.sourceBox.maxZ), a.overlap, a.inside,
                    a.direct == null ? "NONE" : a.direct.action(), a.checked,
                    a.decision == null ? "NONE" : a.decision.action(),
                    a.decision == null ? null : a.decision.friendly(), fired, a.projectile);
        }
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
        Flight departing = flights.remove(entity.getUUID());
        if (departing != null) removal(departing, entity.getUUID(), "LEAVE");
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

    private void removal(Flight flight, UUID id, String cause) {
        var history = histories.remove(id);
        if (history != null) history.finish(cause);
        if (flight.shot.near) BrokenAccord.LOG.info(
                "BA_LANE_PAIR NEAR_END match={} seq={} projectile={} tick={} age={} cause={} damaging={}",
                match, flight.shot.seq, id, now(), now() - flight.shot.tick, cause, damaging.contains(id));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void impact(net.neoforged.neoforge.event.entity.ProjectileImpactEvent event) {
        if (event.getProjectile().level() != battle.level) return;
        UUID id = event.getProjectile().getUUID();
        var flight = flights.get(id);
        if (flight == null) return;
        var ray = event.getRayTraceResult();
        var entity = ray instanceof net.minecraft.world.phys.EntityHitResult e ? e.getEntity() : null;
        UUID target = entity == null ? null : entity.getUUID();
        var history = histories.get(id);
        if (history != null) {
            var cell = ray instanceof net.minecraft.world.phys.BlockHitResult block ? block.getBlockPos() : null;
            String blockPos = cell == null ? "na" : cell.getX() + "," + cell.getY() + "," + cell.getZ();
            String state = entity instanceof net.minecraft.world.entity.LivingEntity living
                    ? " healthMilli=" + Math.round(living.getHealth() * 1000) + " invulnerable=" + living.invulnerableTime
                    : " healthMilli=na invulnerable=na";
            history.add("IMPACT", " type=" + ray.getType() + " at=" + xyz(ray.getLocation())
                    + " entity=" + target + " block=" + blockPos + " canceled=" + event.isCanceled() + state);
        }
        if (!flight.shot.near) return;
        BrokenAccord.LOG.info("BA_LANE_PAIR NEAR_IMPACT match={} seq={} projectile={} tick={} age={} type={} at={} entity={} canceled={}",
                match, flight.shot.seq, id, now(), now() - flight.shot.tick, ray.getType(), xyz(ray.getLocation()),
                target, event.isCanceled());
    }

    // Only direct Arrow UUIDs, never a nearby shot or the most recent attacker.
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void nearDamage(net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Post event) {
        if (battle.closed || BrokenAccord.battle != battle || event.getNewDamage() <= 0
                || !(event.getSource().getDirectEntity() instanceof net.minecraft.world.entity.projectile.Arrow arrow)
                || !(event.getEntity() instanceof Soldier victim) || victim.battle != battle) return;
        var flight = flights.get(arrow.getUUID());
        var history = histories.get(arrow.getUUID());
        if (history != null) history.add("DAMAGE", " victim=" + victim.getUUID()
                + " milli=" + Math.round(event.getNewDamage() * 1000));
        if (history != null) history.damageAfter(victim, event.getSource().getEntity(), event.getNewDamage());
        if (flight == null || !flight.shot.near) return;
        var a = flight.shot;
        if (!(event.getSource().getEntity() instanceof Soldier shooter) || shooter.battle != battle
                || !a.shooter.equals(shooter.getUUID()) || shooter.side == victim.side) {
            bad++;
            return;
        }
        boolean intended = victim.getUUID().equals(a.target);
        boolean distinct = damaging.add(arrow.getUUID());
        if (distinct && intended) nearDamage++;
        else if (distinct) nearOffTarget++;
        BrokenAccord.LOG.info("BA_LANE_PAIR NEAR_DAMAGE match={} seq={} tick={} projectile={} victim={} intended={} distinct={} milli={}",
                match, a.seq, now(), arrow.getUUID(), victim.getUUID(), intended, distinct,
                Math.round(event.getNewDamage() * 1000));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void damage(LivingIncomingDamageEvent event) {
        if (event.getSource().getDirectEntity() instanceof net.minecraft.world.entity.projectile.Arrow arrow
                && arrow.level() == battle.level) {
            var history = histories.get(arrow.getUUID());
            if (history != null) history.add("INCOMING", " victim=" + event.getEntity().getUUID()
                    + " canceled=" + event.isCanceled() + " milli=" + Math.round(event.getAmount() * 1000));
        }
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
        var history = histories.get(projectile);
        if (history != null) history.contact(victim, distinct);
        var a = flight.shot;
        FriendlyBody body = null;
        if (a.sample != null) for (var candidate : a.sample.bodies()) {
            if (candidate.id().equals(victim.getUUID())) body = candidate;
        }
        if (guarded && (a.decision == null || !a.decision.mayFire())) bad++;
        var box = victim.getBoundingBox();
        BrokenAccord.LOG.info("BA_LANE_PAIR CONTACT match={} seq={} launch={} tick={} projectile={} distinct={} shooter={} victim={} target={} muzzle={} velocity={} intended={} aim={} lower={} upper={} motion={} directPos={} hitLower={} hitUpper={} overlap={} inside={} expanded300={} checked={}",
                match, a.seq, a.tick, now(), projectile, distinct, a.shooter, victim.getUUID(), a.target,
                xyz(flight.start), xyz(flight.velocity), a.sample == null ? "na" : xyz(a.sample.shot().start()),
                a.sample == null ? "na" : xyz(a.sample.shot().end()), body == null ? "na" : xyz(body.min()),
                body == null ? "na" : xyz(body.max()), body == null ? "na" : xyz(body.velocity()),
                xyz(direct.position()), xyz(box.minX, box.minY, box.minZ), xyz(box.maxX, box.maxY, box.maxZ),
                a.overlap, a.inside, a.near, a.checked);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void tick(ServerTickEvent.Post event) {
        if (event.getServer() != battle.level.getServer()) return;
        for (var history : histories.values()) history.add("POST", "");
        if (battle.closed) release();
    }

    private void release() {
        if (stopped) return;
        for (UUID id : List.copyOf(pending.keySet())) resolve(id, "END", null);
        flights.forEach((id, flight) -> removal(flight, id, "END"));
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
        if (nearDamage + nearOffTarget != damaging.size() || damaging.size() > nearShots
                || nearHolds > nearChecked || nearChecked > nearAttempts) bad++;
        BrokenAccord.LOG.info("BA_LANE_PAIR OVERLAP match={} near={} fired={} checked={} extraHolds={} intended={} other={} noDamage={}",
                match, nearAttempts, nearShots, nearChecked, nearHolds, nearDamage, nearOffTarget,
                nearShots - damaging.size());
        damaging.clear();
        if (guarded && !battle.weapons.available()) {
            if (historiesStarted != joined || historiesStarted != historiesEnded || !histories.isEmpty()
                    || historiesEmitted != contacted.size() || overflow != 0) bad++;
            BrokenAccord.LOG.info("BA_LANE_PAIR HISTORIES match={} started={} ended={} emitted={} rows={} overflow={} remaining={}",
                    match, historiesStarted, historiesEnded, historiesEmitted, historyRows, overflow, histories.size());
        }
        histories.clear();
        BrokenAccord.LOG.info("BA_LANE_PAIR AUDIT match={} guarded={} attempts={} firstShot={} shots={} linkedShots={} unobserved={} spawned={} contacts={} unique={} unknown={} waits={} groups={} allowed={} discharged={} maxShotTicks={} failures={} released={}",
                match, guarded, sequence, firstShot, emitted, attached, missing, joined, contacts, contacted.size(),
                unknown, waits, grouped, allowed, discharged, longest, bad, stopped);
        contacted.clear();
        return bad == 0;
    }
}
