package org.brokenaccord.locomotion.client;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.brokenaccord.locomotion.client.PillagerRiflePose.Held;
import org.brokenaccord.locomotion.client.PillagerRiflePose.Tacz;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Selection and restore logic against stand-ins for TaCZ. The Minecraft side of the class, and the real TaCZ
 * names, can only be checked in the hosted client.
 */
class PillagerRiflePoseTest {
    // Stand-ins with the method shapes the binding expects.
    public record Stack(String id) {}
    public static class Actor {}
    public static final class Shooter extends Actor implements Operator {
        float progress;
        @Override public float getSynAimingProgress() { return progress; }
    }
    public static final class Limb {
        final float[] values = new float[Held.SIZE];
    }
    public interface Operator { float getSynAimingProgress(); }
    public interface Gun { String getGunId(Stack stack); }
    public static final class GunItem implements Gun {
        @Override public String getGunId(Stack stack) { return stack.id(); }
    }
    public record Index(String type) { public String getType() { return type; } }
    public record Display(String animation) { public String getThirdPersonAnimation() { return animation; } }
    public static final class Api {
        static final Map<String, Index> INDEXES = new HashMap<>();
        static final Map<String, Display> DISPLAYS = new HashMap<>();
        public static Optional<Index> getCommonGunIndex(String id) { return Optional.ofNullable(INDEXES.get(id)); }
        public static Optional<Display> getGunDisplay(Stack stack) {
            return Optional.ofNullable(DISPLAYS.get(stack.id()));
        }
    }
    public interface Animation {
        void animateGunHold(Actor actor, Limb right, Limb left, Limb body, Limb head);
        void animateGunAim(Actor actor, Limb right, Limb left, Limb body, Limb head, float progress);
    }
    public static final class Manager {
        static final Map<String, Animation> HANDLERS = new HashMap<>();
        public static Animation getAnimation(String name) { return HANDLERS.get(name); }
    }

    /** Writes a recognizable value to both arms. */
    private static class Arms implements Animation {
        final float hold;
        int calls;

        Arms(float hold) { this.hold = hold; }

        void write(Limb right, Limb left, float value) {
            calls++;
            right.values[3] = value;
            left.values[3] = value;
        }

        @Override public void animateGunHold(Actor actor, Limb right, Limb left, Limb body, Limb head) {
            write(right, left, hold);
        }

        @Override public void animateGunAim(Actor actor, Limb right, Limb left, Limb body, Limb head, float progress) {
            write(right, left, 10 + progress);
        }
    }

    private static final Map<String, Class<?>> TYPES = Map.of(Tacz.API, Api.class, Tacz.GUN, Gun.class,
            Tacz.OPERATOR, Operator.class, Tacz.MANAGER, Manager.class, Tacz.ANIMATION, Animation.class);

    private final Arms standard = new Arms(-1.4f);
    private final Shooter actor = new Shooter();
    private final Stack rifle = new Stack("rifle_a");
    private final List<Limb> limbs = List.of(new Limb(), new Limb(), new Limb(), new Limb());
    private final Held<Limb> held = new Held<>(new Held.Access<Limb>() {
        @Override public void read(Limb limb, float[] to, int at) {
            System.arraycopy(limb.values, 0, to, at, Held.SIZE);
        }

        @Override public void write(Limb limb, float[] from, int at) {
            System.arraycopy(from, at, limb.values, 0, Held.SIZE);
        }
    });
    private int lookups;
    private Tacz tacz;
    private float[][] vanilla;

    @BeforeEach void setUp() throws ReflectiveOperationException {
        Api.INDEXES.clear();
        Api.DISPLAYS.clear();
        Manager.HANDLERS.clear();
        Api.INDEXES.put("rifle_a", new Index("rifle"));
        Api.DISPLAYS.put("rifle_a", new Display("default"));
        Manager.HANDLERS.put("default", standard);
        for (int i = 0; i < limbs.size(); i++) {
            for (int j = 0; j < Held.SIZE; j++) limbs.get(i).values[j] = i + j / 16f;
        }
        vanilla = values();
        tacz = bind(TYPES);
    }

    @Test void zeroProgressUsesTheHoldPose() throws ReflectiveOperationException {
        assertTrue(pose(rifle));
        assertEquals(-1.4f, limbs.get(0).values[3]);
        assertEquals(-1.4f, limbs.get(1).values[3]);
        assertArrayEquals(vanilla[2], limbs.get(2).values);
        assertArrayEquals(vanilla[3], limbs.get(3).values);
    }

    @Test void aimingPassesTheSynchronizedProgressUnchanged() throws ReflectiveOperationException {
        for (float progress : new float[] {Float.MIN_VALUE, 0.25f, 1}) {
            actor.progress = progress;
            assertTrue(pose(rifle));
            assertEquals(10 + progress, limbs.get(0).values[3]);
            held.restore();
            untouched();
        }
    }

    @Test void invalidProgressNeverReachesTheHandler() throws ReflectiveOperationException {
        for (float progress : new float[] {Float.NaN, -0.01f, 1.01f, Float.POSITIVE_INFINITY}) {
            actor.progress = progress;
            assertFalse(pose(rifle));
        }
        assertEquals(0, standard.calls);
        untouched();
    }

    @Test void onlyRegisteredRiflesWithTheDefaultHandlerArePosed() throws ReflectiveOperationException {
        Api.INDEXES.put("pistol", new Index("pistol"));
        Api.DISPLAYS.put("pistol", new Display("default"));
        Api.DISPLAYS.put("unregistered", new Display("default"));
        Api.INDEXES.put("no_display", new Index("rifle"));
        Api.INDEXES.put("unnamed", new Index("rifle"));
        Api.DISPLAYS.put("unnamed", new Display(null));
        Api.INDEXES.put("custom", new Index("rifle"));
        Api.DISPLAYS.put("custom", new Display("other"));
        Arms other = new Arms(5);
        Manager.HANDLERS.put("other", other);
        for (String id : new String[] {"pistol", "unregistered", "no_display", "unnamed", "custom", null}) {
            assertFalse(pose(new Stack(id)), "Posed " + id);
        }
        Manager.HANDLERS.clear();
        assertFalse(pose(rifle), "Posed without a registered handler");
        assertEquals(0, standard.calls + other.calls);
        untouched();
    }

    @Test void bowsAndActorsWithoutTaczDataKeepVanillaArms() throws ReflectiveOperationException {
        assertFalse(tacz.pose("bow", rifle, actor, held, limbs));
        assertFalse(tacz.pose(new GunItem(), rifle, new Actor(), held, limbs));
        assertEquals(0, standard.calls);
        untouched();
    }

    @Test void failureAfterPartialWritesRestoresEveryValue() {
        Manager.HANDLERS.put("default", new Arms(0) {
            @Override void write(Limb right, Limb left, float value) {
                Arrays.fill(right.values, 99);
                Arrays.fill(limbs.get(3).values, 99);
                throw new IllegalStateException("halfway");
            }
        });
        for (float progress : new float[] {0, 0.5f}) {
            actor.progress = progress;
            assertThrows(InvocationTargetException.class, () -> pose(rifle));
            untouched();
        }
    }

    @Test void unusableResultsAreRestored() throws ReflectiveOperationException {
        Manager.HANDLERS.put("default", new Arms(Float.NaN));
        assertFalse(pose(rifle));
        untouched();
        Manager.HANDLERS.put("default", new Arms(0) {
            @Override void write(Limb right, Limb left, float value) {}
        });
        assertFalse(pose(rifle));
        untouched();
    }

    @Test void restoreCoversEveryValueOnceAndThenLetsGo() throws ReflectiveOperationException {
        held.restore();
        untouched();
        assertTrue(pose(rifle));
        for (Limb limb : limbs) Arrays.fill(limb.values, 7);
        held.restore();
        untouched();
        limbs.get(0).values[3] = 42;
        held.restore();
        assertEquals(42, limbs.get(0).values[3]);
    }

    @Test void repeatedPosesStillReturnToTheFirstValues() throws ReflectiveOperationException {
        assertTrue(pose(rifle));
        actor.progress = 1;
        assertTrue(pose(rifle));
        held.restore();
        untouched();
    }

    @Test void reloadedGunDataAndHandlersAreUsedWithoutNewClassLookups() throws ReflectiveOperationException {
        assertTrue(pose(rifle));
        held.restore();
        int before = lookups;
        Manager.HANDLERS.put("default", new Arms(-2));
        assertTrue(pose(rifle));
        assertEquals(-2, limbs.get(0).values[3]);
        held.restore();
        Api.INDEXES.put("rifle_a", new Index("smg"));
        assertFalse(pose(rifle));
        assertEquals(before, lookups);
        untouched();
    }

    @Test void bindingFailsCleanlyWhenTaczIsMissingOrChanged() {
        assertThrows(ClassNotFoundException.class, () -> bind(Map.of()));
        Map<String, Class<?>> changed = new HashMap<>(TYPES);
        changed.put(Tacz.OPERATOR, Runnable.class);
        assertThrows(NoSuchMethodException.class, () -> bind(changed));
    }

    private Tacz bind(Map<String, Class<?>> types) throws ReflectiveOperationException {
        return Tacz.bind(name -> {
            lookups++;
            Class<?> type = types.get(name);
            if (type == null) throw new ClassNotFoundException(name);
            return type;
        }, Stack.class, String.class, Actor.class, Limb.class);
    }

    private boolean pose(Stack stack) throws ReflectiveOperationException {
        return tacz.pose(new GunItem(), stack, actor, held, limbs);
    }

    private float[][] values() {
        return limbs.stream().map(limb -> limb.values.clone()).toArray(float[][]::new);
    }

    private void untouched() {
        assertArrayEquals(vanilla, values());
    }
}
