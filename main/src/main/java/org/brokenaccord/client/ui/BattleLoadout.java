package org.brokenaccord.client.ui;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.fml.loading.FMLPaths;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.PlayerKit;
import org.brokenaccord.equipment.Faction;
import org.brokenaccord.equipment.Finish;
import org.brokenaccord.equipment.GearItem;
import org.brokenaccord.equipment.Kit;
import org.brokenaccord.equipment.KitCatalog;
import org.brokenaccord.equipment.KitValidator;
import org.brokenaccord.equipment.Slot;

/**
 * The gear shown on the player's preview soldier for each side, kept in this installation's config folder and never in
 * a world. It is not worn in a match. Weapons are separate and belong to {@link org.brokenaccord.client.PlayerLoadouts}.
 */
public final class BattleLoadout {
    private BattleLoadout() {}

    private static final KitCatalog CATALOG = KitCatalog.standard();

    /** Replaced as a whole, so a reader on another thread always sees complete kits. */
    private record Stored(Map<Faction, Kit> kits, Set<Faction> repaired) {}

    private static volatile Stored stored;

    /**
     * The kit last saved for a side, or the side's default. Never null, immutable, valid for the current catalog and
     * safe to read from any thread. Unsaved edits are not included. The first call reads one small file.
     */
    public static Kit saved(Faction side) { return stored().kits.get(side); }

    private static Stored stored() {
        Stored now = stored;
        if (now != null) return now;
        synchronized (BattleLoadout.class) {
            if (stored == null) stored = load();
            return stored;
        }
    }

    /** True when saved gear could not be used and defaults took its place. The file stays as it is until the next save. */
    static boolean repaired(Faction side) { return stored().repaired.contains(side); }

    static Kit standard(Faction side) {
        Kit preset = CATALOG.rifleman(side);
        return new Kit("player_" + key(side), preset.label(), side, preset.choices());
    }

    static boolean valid(Kit kit) { return KitValidator.check(CATALOG, kit).isEmpty(); }

    static List<Finish> finishes(Kit kit, Slot slot) {
        Kit.Choice choice = kit.choices().get(slot);
        if (choice == null) return List.of();
        return CATALOG.item(choice.item()).map(item -> CATALOG.finishes(item, kit.faction())).orElse(List.of());
    }

    // ---- Sides ----

    static Faction faction(Role role) { return role == Role.EDC ? Faction.EDC : Faction.NATO; }
    static Role role(Faction side) { return side == Faction.EDC ? Role.EDC : Role.NATO; }

    // ---- Choices ----

    /**
     * One row of the editor. Item is null for an empty slot. Kit is the whole valid result, or null when the item cannot
     * be worn, in which case the problem says why. Dropped lists other gear that has to come off for it.
     */
    record Pick(GearItem item, Kit kit, List<Slot> dropped, Component problem) {}

    /** Everything the side can wear in this slot. Every offered result passes the catalog's own validator. */
    static List<Pick> picks(Kit kit, Slot slot) {
        List<Pick> picks = new ArrayList<>();
        if (!slot.required()) picks.add(pick(kit.without(slot), slot, null));
        for (KitCatalog.Option option : CATALOG.options(kit, slot))
            picks.add(pick(kit.with(slot, option.item().id(), option.finish()), slot, option.item()));
        return List.copyOf(picks);
    }

    /**
     * Slots that may be emptied to make room, least important first. Uniform and boots are required, and the helmet and
     * carrier are never taken off as a side effect of another choice.
     */
    private static final List<Slot> LOOSE = List.of(Slot.HELMET_COVER, Slot.EYEWEAR, Slot.HEADSET, Slot.FACE, Slot.PLATES,
            Slot.RADIO, Slot.MEDICAL, Slot.PACK, Slot.BELT, Slot.MAGAZINES);

    private static Pick pick(Kit wanted, Slot kept, GearItem item) {
        List<KitValidator.Issue> issues = KitValidator.check(CATALOG, wanted);
        if (issues.isEmpty()) return new Pick(item, wanted, List.of(), Component.empty());
        List<Slot> loose = LOOSE.stream().filter(slot -> slot != kept && wanted.choices().containsKey(slot)).toList();
        // The fewest items come off. Emptying the carrier is the largest case and takes four.
        for (int count = 1; count <= Math.min(4, loose.size()); count++) {
            EnumSet<Slot> dropped = drop(wanted, loose, 0, count);
            if (dropped == null) continue;
            Kit kit = wanted;
            for (Slot slot : dropped) kit = kit.without(slot);
            return new Pick(item, kit, List.copyOf(dropped), Component.empty());
        }
        return new Pick(item, null, List.of(), problem(issues.getFirst(), kept, item));
    }

    private static EnumSet<Slot> drop(Kit kit, List<Slot> loose, int from, int count) {
        if (count == 0) return valid(kit) ? EnumSet.noneOf(Slot.class) : null;
        for (int i = from; i <= loose.size() - count; i++) {
            EnumSet<Slot> rest = drop(kit.without(loose.get(i)), loose, i + 1, count - 1);
            if (rest == null) continue;
            rest.add(loose.get(i));
            return rest;
        }
        return null;
    }

    private static Component problem(KitValidator.Issue issue, Slot slot, GearItem item) {
        Component subject = item == null ? name(slot) : name(item);
        return switch (issue.code()) {
            case ZONE_CONFLICT -> BattleTheme.text("loadout.covered", "%s does not fit together with gear you are wearing.", subject);
            case MOUNT_EXCEEDED -> BattleTheme.text("loadout.no_mount", "%s has nothing to attach to on the gear you are wearing.", subject);
            default -> Component.literal(issue.message());
        };
    }

    // ---- Wording ----

    private static String key(Enum<?> value) { return value.name().toLowerCase(Locale.ROOT); }

    static Component name(Slot slot) { return BattleTheme.text("gear.slot." + key(slot), slot.label); }
    static Component name(GearItem item) { return BattleTheme.text("gear.item." + item.id(), item.label()); }
    static Component about(GearItem item) { return BattleTheme.text("gear.about." + item.id(), item.silhouette()); }
    static Component name(Finish finish) { return BattleTheme.text("gear.finish." + key(finish), finish.label); }
    static Component name(PlayerKit weapon) { return BattleTheme.text("loadout.weapon." + key(weapon), weapon.label()); }
    static Component nothing() { return BattleTheme.text("loadout.none", "None"); }

    static Component worn(Kit kit, Slot slot) {
        Kit.Choice choice = kit.choices().get(slot);
        return choice == null ? nothing()
                : CATALOG.item(choice.item()).map(BattleLoadout::name).orElseGet(() -> Component.literal(choice.item()));
    }

    /** Names of the slots, separated by commas. */
    static Component list(List<Slot> slots) {
        List<Component> names = new ArrayList<>();
        for (Slot slot : slots) names.add(name(slot));
        return join(names);
    }

    static Component join(List<Component> parts) {
        MutableComponent text = Component.empty();
        for (int i = 0; i < parts.size(); i++) text.append(i == 0 ? "" : ", ").append(parts.get(i));
        return text;
    }

    /** The four pieces that set the soldier's outline, for pages with little room. */
    static Component summary(Kit kit) {
        MutableComponent text = Component.empty();
        boolean first = true;
        for (Slot slot : List.of(Slot.HEADWEAR, Slot.CARRIER, Slot.MAGAZINES, Slot.PACK)) {
            if (!kit.choices().containsKey(slot)) continue;
            if (!first) text.append(", ");
            text.append(worn(kit, slot));
            first = false;
        }
        return first ? worn(kit, Slot.UNIFORM) : text;
    }

    // ---- Storage ----

    private static Path file() { return FMLPaths.CONFIGDIR.get().resolve("brokenaccord-loadout.properties"); }

    private static Stored load() {
        Properties lines = new Properties();
        Path file = file();
        if (Files.isRegularFile(file)) try (var in = Files.newBufferedReader(file)) {
            lines.load(in);
        } catch (IOException | IllegalArgumentException error) {
            LogUtils.getLogger().warn("Could not read saved Broken Accord loadouts. Defaults are used", error);
            lines.clear();
        }
        Map<Faction, Kit> kits = new EnumMap<>(Faction.class);
        Set<Faction> repaired = EnumSet.noneOf(Faction.class);
        for (Faction side : Faction.values()) kits.put(side, read(lines, side, repaired));
        return new Stored(Collections.unmodifiableMap(kits), Collections.unmodifiableSet(repaired));
    }

    /** Entries that no longer fit the catalog fall back one slot at a time, or as a whole if the rest does not fit together. */
    private static Kit read(Properties lines, Faction side, Set<Faction> repaired) {
        Kit standard = standard(side);
        String prefix = key(side) + ".";
        if (!Boolean.parseBoolean(lines.getProperty(prefix + "saved"))) return standard;
        Kit kit = new Kit(standard.id(), standard.label(), side, Map.of());
        for (Slot slot : Slot.values()) {
            String line = lines.getProperty(prefix + key(slot), "").trim();
            if (line.isEmpty() && !slot.required()) continue;
            Kit.Choice choice = parse(line, side, slot);
            if (choice == null) {
                repaired.add(side);
                choice = standard.choices().get(slot);
                if (choice == null) continue;
            }
            kit = kit.with(slot, choice.item(), choice.finish());
        }
        if (valid(kit)) return kit;
        repaired.add(side);
        return standard;
    }

    /** Reads "item:FINISH". Null when the side cannot wear exactly that in this slot. */
    private static Kit.Choice parse(String line, Faction side, Slot slot) {
        int colon = line.indexOf(':');
        if (colon < 0) return null;
        GearItem item = CATALOG.item(line.substring(0, colon).trim()).orElse(null);
        if (item == null || item.slot() != slot || !item.factions().contains(side)) return null;
        String wanted = line.substring(colon + 1).trim();
        for (Finish finish : CATALOG.finishes(item, side))
            if (finish.name().equalsIgnoreCase(wanted)) return new Kit.Choice(item.id(), finish);
        return null;
    }

    /** Keeps the given kits, one per side. After a failed write it returns false and the earlier kits stay in use. */
    static synchronized boolean save(Map<Faction, Kit> changed) {
        Map<Faction, Kit> kits = new EnumMap<>(stored().kits);
        for (var entry : changed.entrySet()) {
            if (entry.getValue().faction() != entry.getKey() || !valid(entry.getValue()))
                throw new IllegalArgumentException("Not a usable kit for " + entry.getKey());
            kits.put(entry.getKey(), entry.getValue());
        }
        Properties lines = new Properties();
        for (Kit kit : kits.values()) {
            // An unchanged default is left out, so it follows the catalog if the default itself changes later.
            if (kit.choices().equals(standard(kit.faction()).choices())) continue;
            String prefix = key(kit.faction()) + ".";
            lines.setProperty(prefix + "saved", "true");
            kit.choices().forEach((slot, choice) ->
                    lines.setProperty(prefix + key(slot), choice.item() + ":" + choice.finish().name()));
        }
        Path file = file();
        Path fresh = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            Files.createDirectories(file.getParent());
            // Written beside the old file first, so an interrupted save cannot leave half a loadout.
            try (var out = Files.newBufferedWriter(fresh)) {
                lines.store(out, "Broken Accord player loadouts");
            }
            Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING);
            stored = new Stored(Collections.unmodifiableMap(kits), Set.of());
            return true;
        } catch (IOException error) {
            LogUtils.getLogger().warn("Could not save Broken Accord loadouts", error);
            return false;
        }
    }
}
