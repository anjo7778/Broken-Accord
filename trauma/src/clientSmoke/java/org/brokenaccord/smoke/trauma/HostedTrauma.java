package org.brokenaccord.smoke.trauma;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import org.slf4j.Logger;

/**
 * Smoke sources only. Attach to Main's private 1v1 HostedGaitPlayer lane, once per fresh JVM.
 * Compare real damage against the runtime companion. Never issue a shot or edit an event.
 */
public final class HostedTrauma implements AutoCloseable {
    private static final Logger LOG = LogUtils.getLogger();
    private static final String BULLET = "com.tacz.guns.entity.EntityKineticBullet";
    private record Key(int tick, UUID shot, int victim) {}
    private record Portion(Key key, int shooter, String type, float amount) {}

    private final MinecraftServer server;
    private final boolean enabled;
    private final Method drain;

    // Server only until HostedGaitPlayer publishes its volatile done flag.
    private LivingEntity subject, ally;
    private volatile long match;
    private final List<Portion> applied = new ArrayList<>();
    private Key lethal;
    private String problem;

    // Render thread only.
    private final List<Portion> reported = new ArrayList<>();
    private final Map<Key, Burst> bursts = new HashMap<>();
    private int opened, cleared, released, frames, previousRender;
    private long previousNs;
    private boolean closed;

    public HostedTrauma(MinecraftServer server) throws ReflectiveOperationException {
        this.server = server;
        var mods = ModList.get();
        require(Boolean.getBoolean("brokenaccord.clientSmoke") && "true".equals(System.getenv("GITHUB_ACTIONS"))
                && "github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                && "Linux".equals(System.getenv("RUNNER_OS")) && "true".equals(System.getenv("BA_TRAUMA_TRACE"))
                && "true".equals(System.getenv("BA_RAGDOLLIFIED")) && System.getenv("BA_PROVIDER_VIEWER") != null
                && mods.isLoaded("brokenaccord_trauma") && mods.isLoaded("tacz") && mods.isLoaded("ragdollified")
                && !mods.isLoaded("activeragdoll") && !mods.isLoaded("brokenaccord_performance"), "wrong profile");
        enabled = switch (System.getenv("BA_TRAUMA_CASE")) {
            case "on" -> true;
            case "off" -> false;
            default -> throw new IllegalStateException("Expected BA_TRAUMA_CASE=on or off");
        };
        drain = Class.forName("org.brokenaccord.trauma.TraumaTrace").getMethod("drain");
        require(rows().isEmpty(), "unexpected earlier effects");
        NeoForge.EVENT_BUS.register(this);
    }

    public void lane(long id, LivingEntity subject, LivingEntity ally) {
        require(server.isSameThread() && server.isSingleplayer() && !server.isPublished() && server.getPlayerCount() == 1
                && id > 0 && match == 0 && subject != ally && subject.level() == server.overworld()
                && ally.level() == subject.level() && subject.isAlive() && ally.isAlive(), "wrong lane");
        this.match = id;
        this.subject = subject;
        this.ally = ally;
        LOG.info("BA_CLIENT TRAUMA LANE match={} enabled={} subject={} ally={}", id, enabled, subject.getId(), ally.getId());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void damage(LivingDamageEvent.Post event) {
        if (!server.isSameThread() || subject == null || problem != null) return;
        var victim = event.getEntity();
        if (victim != subject && victim != ally) return;
        var shooter = victim == subject ? ally : subject;
        var src = event.getSource();
        String type = src.typeHolder().unwrapKey().map(k -> k.location().toString()).orElse("");
        float amount = event.getNewDamage();
        if (!(src.getDirectEntity() instanceof Projectile shot) || shot.getOwner() != shooter
                || src.getEntity() != shooter || !shot.getClass().getName().equals(BULLET)
                || !BuiltInRegistries.ENTITY_TYPE.getKey(shot.getType()).toString().equals("tacz:bullet")
                || !(type.equals("tacz:bullet") || type.equals("tacz:bullet_ignore_armor"))
                || !Float.isFinite(amount) || amount < 0 || applied.size() >= 128
                || !StackWalker.getInstance().walk(s -> s.anyMatch(f -> f.getClassName().equals(BULLET)
                        && f.getMethodName().equals("onHitEntity")))) {
            problem = "unexpected lane damage";
            return;
        }
        var key = new Key(server.getTickCount(), shot.getUUID(), victim.getId());
        applied.add(new Portion(key, shooter.getId(), type, amount));
        LOG.info("BA_CLIENT TRAUMA OBSERVED match={} tick={} shooter={} shot={} direct={} victim={} uuid={} type={} amount={} health={}",
                match, key.tick, shooter.getId(), key.shot, shot.getId(), key.victim, victim.getUUID(), type,
                amount, victim.getHealth());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public void death(LivingDeathEvent event) {
        if (!server.isSameThread() || subject == null || event.getEntity() != subject) return;
        if (lethal != null || event.isCanceled() || event.getSource().getEntity() != ally
                || !(event.getSource().getDirectEntity() instanceof Projectile shot) || shot.getOwner() != ally) {
            problem = "wrong lethal shot";
            return;
        }
        lethal = new Key(server.getTickCount(), shot.getUUID(), subject.getId());
        LOG.info("BA_CLIENT TRAUMA LETHAL match={} tick={} shot={} direct={} victim={} uuid={}",
                match, lethal.tick, lethal.shot, shot.getId(), lethal.victim, subject.getUUID());
    }

    private List<?> rows() {
        try {
            return (List<?>) drain.invoke(null);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not read hosted Trauma markers", failure);
        }
    }

    // Main calls this for every original, with the actual FRAME serial, file name and nanoTime.
    public void frame(int render, String file, long ns) {
        require(frames == 0 || render == previousRender + 1, "missing render");
        previousRender = render;
        frames++;
        for (Object raw : rows()) {
            String row = (String) raw;
            LOG.info("BA_CLIENT TRAUMA TRACE render={} file={} ns={} {}", render, file, ns, row);
            String[] words = row.split(" ");
            require(words.length > 2 && words[0].equals("BA_TRAUMA") && !words[1].equals("OVERFLOW"), "trace gap");
            var fields = new HashMap<String, String>();
            for (int i = 2; i < words.length; i++) {
                int sep = words[i].indexOf('=');
                if (sep > 0) fields.put(words[i].substring(0, sep), words[i].substring(sep + 1));
            }
            require(Long.parseLong(fields.get("match")) == match, "wrong trace match");
            switch (words[1]) {
                case "POST" -> {
                    require(fields.get("enabled").equals(Boolean.toString(enabled))
                            && "true".equals(fields.get("opposing")) && reported.size() < 128, "post eligibility");
                    reported.add(new Portion(key(fields), number(fields, "shooter"), fields.get("type"),
                            Float.parseFloat(fields.get("amount"))));
                }
                case "OPEN" -> {
                    require(enabled && row.contains("Limits[enabled=true, intensity=8, lifetime=12, perTick=24, perSecond=96, maxActive=96]"),
                            "expected default enabled limits");
                    opened++;
                }
                case "CLEAR" -> {
                    require(enabled && number(fields, "queued") == 0, "uncleared queue");
                    cleared++;
                }
                case "RELEASE" -> {
                    require(enabled && number(fields, "active") == 0 && number(fields, "peak") <= 96, "live effects at release");
                    released++;
                }
                case "RETIRE" -> require(enabled && number(fields, "active") >= 0, "retirement while disabled");
                case "HIT", "START", "DRAW", "EXPIRE" -> {
                    require(enabled && bursts.size() <= 128, "unexpected effects");
                    bursts.computeIfAbsent(key(fields), ignored -> new Burst()).observe(words[1], fields, frames, previousNs, ns);
                }
                default -> throw new IllegalStateException("Unexpected Trauma record " + words[1]);
            }
        }
        previousNs = ns;
    }

    private static int number(Map<String, String> fields, String name) {
        return Integer.parseInt(fields.get(name));
    }

    private static Key key(Map<String, String> fields) {
        return new Key(number(fields, "tick"), UUID.fromString(fields.get("shot")), number(fields, "victim"));
    }

    private static final class Burst {
        int emitted, duplicates, started, drawn, expired;
        boolean observedDraw;

        void observe(String event, Map<String, String> fields, int frame, long previousNs, long ns) {
            switch (event) {
                case "HIT" -> {
                    if ("EMIT".equals(fields.get("decision"))) {
                        require(++emitted == 1 && number(fields, "count") == 8 && "true".equals(fields.get("queued")),
                                "duplicate or dropped burst");
                    } else {
                        require("DUPLICATE".equals(fields.get("decision")) && number(fields, "count") == 0
                                && "false".equals(fields.get("queued")), "unexpected budget loss");
                        duplicates++;
                    }
                }
                case "START" -> {
                    require(started == 0 && frame >= 3 && number(fields, "count") == 8
                            && number(fields, "active") <= 96 && number(fields, "peak") <= 96
                            && number(fields, "delay") >= 0 && number(fields, "delay") < 12, "bad client start");
                    started = frame;
                }
                case "DRAW" -> {
                    long when = Long.parseLong(fields.get("nanos"));
                    require(started > 0 && drawn == 0 && expired == 0 && when > previousNs && when <= ns,
                            "draw outside captured render");
                    drawn = frame;
                }
                case "EXPIRE" -> {
                    require(started > 0 && expired == 0 && "expiry".equals(fields.get("reason")), "bad expiry");
                    observedDraw = "true".equals(fields.get("drawn"));
                    expired = frame;
                }
            }
        }
    }

    /** Call after done and before PASS. The server has published its final observations at this point. */
    public void finish(int originals) {
        require(problem == null, problem);
        require(rows().isEmpty() && frames == originals && !applied.isEmpty() && applied.equals(reported),
                "missing, extra or unpaired Post");
        var positive = new LinkedHashMap<Key, Integer>();
        for (var p : applied) if (p.amount > 0) positive.merge(p.key, 1, Integer::sum);
        require(lethal != null && positive.containsKey(lethal), "no confirmed lethal Post");
        int splits = 0, targets = 0;
        var targetShots = new java.util.HashSet<UUID>();
        for (var entry : positive.entrySet()) {
            Key key = entry.getKey();
            if (entry.getValue() > 1) splits++;
            boolean inView = key.victim == lethal.victim;
            if (inView) {
                require(targetShots.add(key.shot), "repeat shot across ticks");
                targets++;
            }
            if (!enabled) continue;
            Burst b = bursts.get(key);
            require(b != null && b.emitted == 1 && b.duplicates == entry.getValue() - 1
                    && b.started > 0 && b.expired > b.started && frames - b.expired >= 2
                    && b.observedDraw == (b.drawn > 0) && (!inView || b.drawn > 0), "unpaired burst");
        }
        require(targets >= 2 && (enabled ? bursts.keySet().equals(positive.keySet())
                && opened > 0 && opened == cleared && cleared == released
                : bursts.isEmpty() && opened == 0 && cleared == 0 && released == 0), "incomplete trial");
        LOG.info("BA_CLIENT TRAUMA OBSERVER_PASS match={} enabled={} portions={} pairs={} targetHits={} splits={} bursts={} frames={} visual=review",
                match, enabled, applied.size(), positive.size(), targets, splits, bursts.size(), frames);
    }

    @Override public void close() {
        if (!closed) {
            closed = true;
            NeoForge.EVENT_BUS.unregister(this);
        }
    }

    private static void require(boolean value, String reason) {
        if (!value) throw new IllegalStateException("Hosted Trauma " + reason);
    }
}
