package org.brokenaccord;

import java.lang.reflect.Method;
import java.util.function.Supplier;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.*;
import net.neoforged.fml.ModList;

/** Resolve TaCZ once. No classes from the optional jar occur in our signatures. */
public final class Weapons {
    private Method gun, gunId, load, chamber, mode, build, ammo, ammoId, count, buildAmmo;
    private Method operator, draw, shoot, bolt;
    private Object semi;
    private boolean ready;
    private final boolean taczLoaded = ModList.get().isLoaded("tacz");
    final boolean ragdoll = ModList.get().isLoaded("activeragdoll");
    int shots, arrows, waits, resupplies, fallbacks;

    private final net.minecraft.core.HolderLookup.Provider registries;

    Weapons(net.minecraft.core.HolderLookup.Provider registries) {
        this.registries = registries;
        if (!taczLoaded) return;
        try {
            String api = "com.tacz.guns.api.";
            Class<?> g = Class.forName(api + "item.builder.GunItemBuilder");
            Class<?> a = Class.forName(api + "item.builder.AmmoItemBuilder");
            Class<?> op = Class.forName(api + "entity.IGunOperator");
            Class<?> f = Class.forName(api + "item.gun.FireMode");
            semi = f.getField("SEMI").get(null);
            gun = g.getMethod("create");
            gunId = g.getMethod("setId", ResourceLocation.class);
            load = g.getMethod("setAmmoCount", int.class);
            chamber = g.getMethod("setAmmoInBarrel", boolean.class);
            mode = g.getMethod("setFireMode", f);
            build = g.getMethod("build", net.minecraft.core.HolderLookup.Provider.class);
            ammo = a.getMethod("create");
            ammoId = a.getMethod("setId", ResourceLocation.class);
            count = a.getMethod("setCount", int.class);
            buildAmmo = a.getMethod("build");
            operator = op.getMethod("fromLivingEntity", LivingEntity.class);
            draw = op.getMethod("draw", Supplier.class);
            bolt = op.getMethod("bolt");
            shoot = op.getMethod("shoot", Supplier.class, Supplier.class);
            ready = true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) { disable(error); }
    }

    record Kit(ItemStack weapon, ItemStack supply, PlayerKit issued) {
        boolean rifle() { return issued != PlayerKit.BOW; }
    }

    // Bots and the explicit /ba kit override keep their original faction defaults.
    Kit kit(Side side) {
        if (ready) {
            try {
                return buildRifle(side == Side.NATO ? PlayerKit.M4A1 : PlayerKit.AK47);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) { disable(error); }
        }
        return bowKit();
    }

    private Kit buildRifle(PlayerKit choice) throws ReflectiveOperationException {
        Object g = gun.invoke(null);
        gunId.invoke(g, id(choice.gunPath));
        mode.invoke(g, semi);
        load.invoke(g, 29);
        chamber.invoke(g, true);
        Object a = ammo.invoke(null);
        ammoId.invoke(a, id(choice.ammoPath));
        count.invoke(a, 30);
        ItemStack rifle = (ItemStack)build.invoke(g, registries);
        ItemStack ammoStack = (ItemStack)buildAmmo.invoke(a);
        if (rifle.isEmpty() || ammoStack.isEmpty()) throw new IllegalStateException("Missing gun or ammunition");
        return new Kit(rifle, ammoStack, choice);
    }

    /** Never use client input as a gun or ammunition ID, or disable the bots for a missing player rifle. */
    Kit playerKit(Side side, PlayerKit requested) {
        BattleMenu.Role role = side == Side.NATO ? BattleMenu.Role.NATO : BattleMenu.Role.EDC;
        PlayerKit choice = PlayerGunPack.effective(PlayerKit.resolve(role, requested, available()));
        if (choice == PlayerKit.BOW) return bowKit();
        try {
            return buildRifle(choice);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
            BrokenAccord.LOG.warn("Could not build player weapon {}", choice, error);
            return bowKit();
        }
    }

    private static Kit bowKit() {
        return new Kit(new ItemStack(Items.BOW), new ItemStack(Items.ARROW, 32), PlayerKit.BOW);
    }

    /** Detached display only. Never borrow the active battle's builder, counters, or inventory. */
    public static ItemStack preview(BattleMenu.View view, BattleMenu.Role role,
                                    net.minecraft.core.HolderLookup.Provider registries) {
        if (view == null || !view.ready() || registries == null
                || (role != BattleMenu.Role.NATO && role != BattleMenu.Role.EDC)) return ItemStack.EMPTY;
        Side side = role == BattleMenu.Role.NATO ? Side.NATO : Side.EDC;
        PlayerKit selection = view.playerKits().get(role);
        if (selection == null || !PlayerKit.choices(role, view.rifleKits()).contains(selection))
            return ItemStack.EMPTY;
        Kit display = new Weapons(registries).playerKit(side, selection);
        return display.issued() == selection ? display.weapon().copy() : ItemStack.EMPTY;
    }

    private ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("tacz", path); }

    void equip(Soldier soldier) {
        Kit kit = kit(soldier.side);
        soldier.arm(kit.weapon(), kit.rifle());
        if (kit.rifle()) {
            try {
                draw.invoke(operator.invoke(null, soldier), (Supplier<ItemStack>)soldier::getMainHandItem);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) {
                disable(error);
                soldier.arm(new ItemStack(Items.BOW), false);
            }
        }
        // A failed setup or draw is a fallback even if this bot never gets a shot.
        if (taczLoaded && !soldier.rifle) fallbacks++;
    }

    void fire(Soldier soldier, LivingEntity target) {
        if (soldier.rifle && ready) {
            if (soldier.battle.holdFire(soldier, target, true)) return;
            try {
                Object op = operator.invoke(null, soldier);
                String result = shoot.invoke(op, (Supplier<Float>)soldier::getXRot,
                        (Supplier<Float>)soldier::getYRot).toString();
                switch (soldier.shotPolicy.accept(result)) {
                    case FIRED -> { shots++; return; }
                    case WAIT -> { waits++; return; }
                    case DRAW -> {
                        draw.invoke(op, (Supplier<ItemStack>)soldier::getMainHandItem);
                        return;
                    }
                    case BOLT -> { bolt.invoke(op); return; }
                    case RESUPPLY -> {
                        resupplies++;
                        equip(soldier);
                        soldier.cooldown = 50;
                        return;
                    }
                    case FALLBACK -> {
                        BrokenAccord.LOG.warn("Switching soldier {} to bow after repeated TaCZ failure: {}",
                                soldier.getUUID(), result);
                    }
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError error) { disable(error); }
        }
        // The fallback arrow has its own launch height, spread and trajectory.
        if (soldier.battle.holdFire(soldier, target, false)) return;
        if (soldier.rifle) {
            fallbacks++;
            soldier.arm(new ItemStack(Items.BOW), false);
        }
        soldier.arrow(target);
        arrows++;
    }

    private void disable(Throwable error) {
        ready = false;
        BrokenAccord.LOG.warn("TaCZ unavailable, falling back to bows", error);
    }
    boolean available() { return ready; }
    boolean requiresRifle() { return taczLoaded; }
    String status() {
        return "TaCZ=" + ready + " rifleShots=" + shots + " arrows=" + arrows
                + " waits=" + waits + " resupplies=" + resupplies + " soldierFallbacks=" + fallbacks
                + " activeragdoll=" + ragdoll;
    }
}
