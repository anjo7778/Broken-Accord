package org.brokenaccord.client.ui;

import java.util.LinkedHashMap;
import java.util.Map;
import org.brokenaccord.client.ui.BattleArt.Pose;
import org.brokenaccord.client.ui.BattleModel.Builder;
import org.brokenaccord.client.ui.BattleModel.Paint;
import org.brokenaccord.equipment.Faction;
import org.brokenaccord.equipment.Finish;
import org.brokenaccord.equipment.Kit;
import org.brokenaccord.equipment.Slot;
import org.joml.Matrix4f;

/**
 * Original sculpt of a soldier wearing exactly the pieces and finishes of one kit. Shapes follow the silhouette notes in
 * the equipment catalog. Units and joints are those of {@link BattleArt}. An item without a shape here is not drawn.
 */
final class BattleOutfit {
    private final Kit kit;
    private final Pose pose;
    private final boolean nato;
    private final Builder b = new Builder();

    private BattleOutfit(Kit kit, Pose pose) {
        this.kit = kit;
        this.pose = pose;
        nato = kit.faction() == Faction.NATO;
    }

    private record Key(Map<Slot, Kit.Choice> choices, Faction side, Pose pose) {}

    /** Recent looks only. The editor creates a new one with every change. */
    private static final Map<Key, BattleModel> MODELS = new LinkedHashMap<>(16, 0.75F, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Key, BattleModel> eldest) { return size() > 8; }
    };

    static BattleModel soldier(Kit kit, Pose pose) {
        Key key = new Key(kit.choices(), kit.faction(), pose);
        BattleModel model = MODELS.get(key);
        if (model == null) {
            model = new BattleOutfit(kit, pose).sculpt();
            MODELS.put(key, model);
        }
        return model;
    }

    // ---- Paint ----

    private static final Paint HAIR = new Paint(1, 0.12F, 0x4A3728);
    private static final Paint EYE = new Paint(1, 0.02F, 0x2C2520);

    private static Paint solid(int color) { return new Paint(1, 0.08F, color); }

    /** Field finishes are patterned. The plain ones both sides share are a single color. */
    private static Paint cloth(Finish finish) {
        if (finish.allows(Faction.NATO) && finish.allows(Faction.EDC)) return solid(finish.primary);
        return new Paint(2.2F, 0.07F, finish.primary, finish.primary, finish.secondary, finish.accent);
    }

    /** Catalog id worn in the slot, or an empty text. */
    private String item(Slot slot) {
        Kit.Choice choice = kit.choices().get(slot);
        return choice == null ? "" : choice.item();
    }

    private boolean wears(Slot slot) { return kit.choices().containsKey(slot); }

    /** Only for worn slots. */
    private Finish finish(Slot slot) { return kit.choices().get(slot).finish(); }

    // ---- Body ----

    private BattleModel sculpt() {
        Finish uniform = wears(Slot.UNIFORM) ? finish(Slot.UNIFORM) : Finish.CHARCOAL;
        Paint cloth = cloth(uniform);
        Paint cuff = solid(uniform.secondary);
        leg(cloth, cuff, 1, 0.075F, 0.03F);
        leg(cloth, cuff, -1, -0.085F, -0.13F);

        Matrix4f body = new Matrix4f();
        b.box(body, -4.2F, 14.4F, -2.3F, 4.2F, 18, 2.3F, cloth);
        b.box(body, -4.4F, 18, -2.4F, 4.4F, 28.4F, 2.4F, cloth);
        b.box(body, -3.2F, 28.2F, -1.9F, 3.2F, 29.4F, 1.9F, cloth);
        neck(body);
        switch (item(Slot.UNIFORM)) {
            case "edc_uniform_smock" -> {
                b.box(body, -4.75F, 12.6F, -2.8F, 4.75F, 17.4F, 2.8F, cloth);
                b.box(body, -2.8F, 28.2F, -2.4F, 2.8F, 30.2F, 2.4F, cloth);
                b.box(body, -2.7F, 26.8F, -4.6F, 2.7F, 30, -2.2F, cloth);
            }
            case "edc_uniform_field" -> {
                b.box(body, -2.78F, 28.6F, -2.3F, 2.78F, 30.9F, 2.3F, cuff);
                b.box(body, -0.3F, 18.2F, 2.3F, 0.3F, 28.6F, 2.6F, cuff);
            }
            case "nato_uniform_field" -> b.box(body, -2.85F, 28.6F, -2.1F, 2.85F, 29.9F, 2.1F, cuff);
            default -> b.box(body, -2.85F, 28.6F, -2, 2.85F, 29.6F, 2, cuff);
        }
        belt(body, cuff);
        carrier(body);
        magazines(body);
        medical(body);
        radio(body);
        pack(body);

        Matrix4f head = BattleArt.head(nato);
        head(head);
        face(head);
        eyewear(head);
        headset(head);
        headwear(head);
        cover(head);

        arm(cloth, cuff, 1);
        arm(cloth, cuff, -1);
        return b.build();
    }

    /**
     * Joins jacket and head without a gap. It starts inside the jacket and ends inside the head. It is square to the body,
     * so it stays within the carrier straps, and narrow enough that the turned head still encloses its upper corners.
     */
    private void neck(Matrix4f body) {
        switch (item(Slot.FACE)) {
            // The loose end of the gaiter lies over the collar, inside the straps.
            case "neck_gaiter" -> b.box(body, -2.95F, 28.2F, -2.55F, 2.95F, 30, 2.55F, solid(finish(Slot.FACE).secondary));
            // The knit is tucked into the collar.
            case "edc_balaclava" -> b.box(body, -2.97F, 28.2F, -1.8F, 2.97F, 30.8F, 1.8F, solid(finish(Slot.FACE).primary));
            default -> b.box(body, -2.75F, 28.2F, -1.8F, 2.75F, 30.8F, 1.8F, BattleArt.SKIN);
        }
    }

    private void leg(Paint cloth, Paint cuff, int side, float lean, float step) {
        Matrix4f leg = BattleArt.leg(side, lean, step);
        b.box(leg, -2.2F, -8, -2.2F, 2.2F, 0.6F, 2.2F, cloth);
        b.box(leg, -1.9F, -13, -1.9F, 1.9F, -7.6F, 1.9F, cloth);
        switch (item(Slot.UNIFORM)) {
            case "nato_uniform_combat" -> {
                // Pads stand out from the knee.
                b.box(leg, -1.7F, -9.4F, 1.8F, 1.7F, -6.4F, 3, cuff);
                b.box(leg, -1.2F, -8.7F, 3, 1.2F, -7.1F, 3.4F, BattleArt.DARK);
                b.box(leg, -2.25F, -8.4F, -2.25F, 2.25F, -7.8F, 2.25F, cuff);
            }
            case "nato_uniform_field" -> {
                b.box(leg, side * 2, -6.8F, -1.7F, side * 3.1F, -2.8F, 1.8F, cloth);
                b.box(leg, side * 2, -3.6F, -1.8F, side * 3.25F, -2.7F, 1.95F, cuff);
            }
            default -> { }
        }

        Matrix4f foot = BattleArt.foot(leg, side);
        boolean shod = wears(Slot.BOOTS);
        Paint boot = shod ? solid(finish(Slot.BOOTS).primary) : BattleArt.SKIN;
        Paint lace = shod ? solid(finish(Slot.BOOTS).accent) : BattleArt.SKIN;
        b.box(foot, -1.95F, 1.6F, -1.95F, 1.95F, 4, 2, boot);
        b.box(foot, -2.05F, 0.4F, -2.2F, 2.05F, 2, 3.5F, boot);
        b.box(foot, -1.1F, 2, 1.9F, 1.1F, 3.5F, 2.3F, lace);
        b.box(foot, -2.15F, 0, -2.3F, 2.15F, 0.5F, 3.7F, BattleArt.SOLE);
        if (item(Slot.BOOTS).equals("boots_tall")) {
            b.box(leg, -2.15F, -13.4F, -2.15F, 2.15F, -9.2F, 2.15F, boot);
            b.box(leg, -2.3F, -10, -2.3F, 2.3F, -9.3F, 2.3F, lace);
        } else b.box(leg, -2.1F, -12.7F, -2.1F, 2.1F, -11.7F, 2.1F, cuff);
    }

    private void arm(Paint cloth, Paint cuff, int side) {
        Matrix4f[] frames = BattleArt.arm(pose, side);
        Matrix4f top = frames[0];
        b.box(top, -1.9F, -5.4F, -1.9F, 1.9F, 1.7F, 1.9F, cloth);
        b.box(top, -1.75F, -7.2F, -1.75F, 1.75F, -5, 1.75F, cuff);
        BattleArt.armBadge(b, top, nato, side);

        Matrix4f fore = frames[1];
        Paint glove = wears(Slot.GLOVES) ? solid(finish(Slot.GLOVES).primary) : BattleArt.SKIN;
        boolean covered = item(Slot.GLOVES).equals("gloves_full");
        b.box(fore, -1.55F, -4.9F, -1.55F, 1.55F, 0.6F, 1.55F, cloth);
        if (covered) b.box(fore, -1.85F, -5.9F, -1.85F, 1.85F, -4.3F, 1.85F, solid(finish(Slot.GLOVES).secondary));
        else b.box(fore, -1.7F, -5.4F, -1.7F, 1.7F, -4.5F, 1.7F, cuff);
        b.box(fore, -1.5F, -7.4F, -1.5F, 1.5F, -5, 1.5F, glove);
        b.box(fore, -1.25F, -8.3F, -1.35F, 1.25F, -7, 1.2F, covered ? glove : BattleArt.SKIN);
    }

    // ---- Load ----

    private void belt(Matrix4f body, Paint cuff) {
        if (!wears(Slot.BELT)) {
            b.box(body, -4.45F, 17.6F, -2.55F, 4.45F, 18.2F, 2.55F, cuff);
            return;
        }
        Finish finish = finish(Slot.BELT);
        Paint band = solid(finish.primary);
        switch (item(Slot.BELT)) {
            case "nato_belt" -> {
                b.box(body, -4.75F, 16.9F, -2.95F, 4.75F, 18.8F, 2.95F, band);
                b.box(body, -0.9F, 17.2F, 2.9F, 0.9F, 18.5F, 3.3F, BattleArt.METAL);
            }
            case "edc_belt" -> {
                b.box(body, -4.85F, 17.4F, -2.95F, 4.85F, 18.3F, 2.95F, solid(finish.secondary));
                b.box(body, -0.6F, 17.3F, 2.9F, 0.6F, 18.4F, 3.2F, BattleArt.METAL);
                b.pair(body, 1.9F, 14.9F, 2.4F, 4.3F, 17.7F, 4.1F, band);
                b.pair(body, 1.8F, 16.9F, 2.4F, 4.4F, 17.9F, 4.35F, solid(finish.secondary));
            }
            default -> { }
        }
    }

    private void carrier(Matrix4f body) {
        if (!wears(Slot.CARRIER)) return;
        Finish finish = finish(Slot.CARRIER);
        Paint panel = solid(finish.primary);
        Paint web = solid(finish.secondary);
        switch (item(Slot.CARRIER)) {
            case "nato_carrier" -> {
                b.box(body, -3.7F, 19.4F, 2.2F, 3.7F, 27.1F, 3.5F, panel);
                b.box(body, -3.7F, 19.4F, -3.6F, 3.7F, 27.1F, -2.2F, panel);
                b.box(body, -4.9F, 19.7F, -2.7F, 4.9F, 23.1F, 2.7F, panel);
                b.pair(body, 1.9F, 26.6F, -2.9F, 3.4F, 28.95F, 2.9F, panel);
                for (float y = 24.4F; y < 26; y += 0.9F) b.box(body, -3.4F, y, 3.4F, 3.4F, y + 0.4F, 3.75F, web);
                b.box(body, -1.5F, 25.4F, 3.5F, 1.5F, 26.9F, 3.95F, BattleArt.NATO_MARK);
                b.box(body, -0.9F, 25.85F, 3.9F, 0.9F, 26.45F, 4.1F, BattleArt.DARK);
            }
            case "edc_carrier" -> {
                b.box(body, -4.1F, 17.9F, 2.2F, 4.1F, 26.4F, 3.4F, panel);
                b.box(body, -4.1F, 17.9F, -3.5F, 4.1F, 26.4F, -2.2F, panel);
                b.box(body, -5, 18.6F, -2.8F, 5, 22.4F, 2.8F, panel);
                b.pair(body, 2.1F, 26, -2.8F, 3.3F, 28.9F, 2.8F, panel);
                b.box(body, -3.6F, 22.6F, 3.3F, 3.6F, 23.1F, 3.7F, web);
                diamond(body, 24.9F, 3.3F);
            }
            case "edc_chest_rig" -> {
                b.box(body, -4.6F, 18.6F, 2.2F, 4.6F, 22.4F, 3.4F, panel);
                b.box(body, -5, 19.8F, -2.8F, 5, 21.2F, 2.8F, web);
                b.pair(body, 2.3F, 22, 2.2F, 3, 28.7F, 2.8F, web);
                b.pair(body, 2.3F, 20.8F, -2.8F, 3, 28.7F, -2.2F, web);
                b.pair(body, 2.3F, 28.1F, -2.6F, 3, 28.8F, 2.6F, web);
                diamond(body, 24.9F, 2.2F);
            }
            default -> { }
        }
    }

    /** The menu's EDC badge. */
    private void diamond(Matrix4f body, float y, float z) {
        Matrix4f badge = new Matrix4f(body).translate(0, y, 0).rotateZ((float) Math.PI / 4);
        b.box(badge, -0.95F, -0.95F, z, 0.95F, 0.95F, z + 0.6F, BattleArt.EDC_MARK);
    }

    private void magazines(Matrix4f body) {
        if (!wears(Slot.MAGAZINES)) return;
        Finish finish = finish(Slot.MAGAZINES);
        Paint pouch = solid(finish.primary);
        Paint strap = solid(finish.secondary);
        switch (item(Slot.MAGAZINES)) {
            case "nato_mags_stacked" -> {
                for (int i = -1; i <= 1; i++) {
                    float x = i * 2.45F;
                    b.box(body, x - 1.05F, 19.7F, 3.3F, x + 1.05F, 23.4F, 4.4F, pouch);
                    b.box(body, x - 0.8F, 23.2F, 3.5F, x + 0.8F, 24.6F, 4.2F, BattleArt.DARK);
                    b.box(body, x - 0.95F, 19.5F, 4.3F, x + 0.95F, 22.1F, 5.4F, strap);
                    b.box(body, x - 0.7F, 21.9F, 4.5F, x + 0.7F, 23.1F, 5.2F, BattleArt.DARK);
                }
            }
            case "nato_mags_flat" -> {
                for (int i = -1; i <= 1; i++) {
                    float x = i * 2.45F;
                    b.box(body, x - 1.05F, 19.7F, 3.3F, x + 1.05F, 22.9F, 4.4F, pouch);
                    b.box(body, x - 0.8F, 22.7F, 3.5F, x + 0.8F, 24, 4.2F, BattleArt.DARK);
                }
            }
            case "edc_mags_flap" -> {
                for (int i = 0; i < 4; i++) {
                    float x = -3.15F + i * 2.1F;
                    b.box(body, x - 0.92F, 18, 3.3F, x + 0.92F, 21, 4.7F, pouch);
                    b.box(body, x - 0.2F, 20.1F, 4.9F, x + 0.2F, 20.7F, 5.15F, BattleArt.METAL);
                }
                b.box(body, -4.15F, 20.4F, 3.3F, 4.15F, 21.7F, 5, strap);
            }
            default -> { }
        }
    }

    private void medical(Matrix4f body) {
        if (!wears(Slot.MEDICAL)) return;
        Finish finish = finish(Slot.MEDICAL);
        boolean large = item(Slot.MEDICAL).equals("medical_large");
        if (!large && !item(Slot.MEDICAL).equals("medical_small")) return;
        float half = large ? 4.2F : 1.8F;
        float back = large ? -5.3F : -4.7F;
        b.box(body, -half, large ? 15.4F : 16, back, half, 19.3F, -2.3F, solid(finish.primary));
        b.box(body, -0.8F, 16.9F, back - 0.35F, 0.8F, 18.5F, back + 0.1F, solid(finish.accent));
    }

    private void radio(Matrix4f body) {
        if (!wears(Slot.RADIO)) return;
        Finish finish = finish(Slot.RADIO);
        Paint shell = solid(finish.primary);
        switch (item(Slot.RADIO)) {
            case "radio_chest" -> {
                b.box(body, 2, 24, 2.3F, 3.9F, 27.2F, 4.6F, shell);
                b.box(body, 2.3F, 25.7F, 4.5F, 3.6F, 26.7F, 4.75F, solid(finish.accent));
                b.box(body, 3.35F, 27.1F, 3.5F, 3.7F, 30.6F, 3.85F, BattleArt.DARK);
            }
            case "radio_back" -> {
                b.box(body, -2.9F, 19.5F, -6, 2.9F, 28.4F, -2.3F, shell);
                b.box(body, -2.4F, 20.2F, -6.4F, 2.4F, 24.2F, -5.9F, solid(finish.secondary));
                b.box(body, -2.4F, 25.6F, -6.3F, 1.2F, 27.4F, -5.9F, solid(finish.accent));
                b.box(body, 2.2F, 28.2F, -5.7F, 2.6F, 39.6F, -5.3F, BattleArt.DARK);
            }
            default -> { }
        }
    }

    private void pack(Matrix4f body) {
        if (!wears(Slot.PACK)) return;
        Finish finish = finish(Slot.PACK);
        Paint cloth = cloth(finish);
        Paint trim = solid(finish.secondary);
        switch (item(Slot.PACK)) {
            case "nato_pack_slim" -> {
                b.box(body, -2.6F, 19.8F, -6.2F, 2.6F, 27.6F, -2.3F, cloth);
                b.box(body, -2, 20.4F, -7.1F, 2, 24, -6, trim);
                b.box(body, -2.8F, 26.4F, -6.4F, 2.8F, 27.9F, -3.2F, trim);
            }
            case "edc_pack_roll" -> {
                b.box(body, -3.8F, 18.8F, -6.2F, 3.8F, 25.4F, -2.3F, cloth);
                b.box(body, -4.7F, 25, -6.4F, 4.7F, 27.2F, -4, trim);
                b.pair(body, 2.2F, 24.8F, -6.6F, 2.8F, 27.4F, -3.8F, BattleArt.DARK);
            }
            default -> { }
        }
    }

    // ---- Head ----

    private void head(Matrix4f head) {
        b.box(head, -3.1F, 0, -3, 3.1F, 6.6F, 3, BattleArt.SKIN);
        b.pair(head, 0.7F, 3.2F, 2.9F, 1.7F, 3.9F, 3.18F, EYE);
        boolean helmet = item(Slot.HEADWEAR).contains("helmet");
        if (helmet || item(Slot.FACE).equals("edc_balaclava")) return;
        // Short hair shows below a cap and on a bare head.
        b.box(head, -3.25F, 2.6F, -3.2F, 3.25F, 6, -0.8F, HAIR);
        if (!wears(Slot.HEADWEAR)) b.box(head, -3.25F, 5.6F, -3.2F, 3.25F, 7.2F, 3.15F, HAIR);
    }

    private void face(Matrix4f head) {
        if (!wears(Slot.FACE)) return;
        Finish finish = finish(Slot.FACE);
        switch (item(Slot.FACE)) {
            case "neck_gaiter" -> b.box(head, -3.35F, -0.9F, -3.25F, 3.35F, 2.3F, 3.35F, cloth(finish));
            case "edc_balaclava" -> {
                // Two pieces leave one opening across the eyes.
                Paint knit = solid(finish.primary);
                b.box(head, -3.25F, -0.6F, -3.15F, 3.25F, 2.9F, 3.25F, knit);
                b.box(head, -3.25F, 4.3F, -3.15F, 3.25F, 6.8F, 3.25F, knit);
                b.box(head, -3.25F, 2.8F, -3.15F, 3.25F, 4.4F, 1.8F, knit);
            }
            case "respirator_full" -> {
                b.box(head, -3.3F, -0.2F, 2.4F, 3.3F, 4.9F, 4, solid(finish.primary));
                b.box(head, -2.7F, 2.3F, 3.9F, 2.7F, 4.6F, 4.3F, BattleArt.LENS);
                b.box(head, 0.5F, 3.8F, 4.2F, 2.1F, 4.2F, 4.4F, BattleArt.SHINE);
                b.box(head, -1.2F, 0, 3.9F, 1, 1.9F, 4.8F, BattleArt.DARK);
                b.box(head, 1.4F, -0.4F, 3.5F, 3.4F, 1.6F, 5.7F, solid(finish.accent));
                b.pair(head, 3, 2.3F, -3, 3.4F, 3.1F, 2.8F, BattleArt.DARK);
            }
            default -> { }
        }
    }

    private void eyewear(Matrix4f head) {
        if (!wears(Slot.EYEWEAR)) return;
        Paint frame = solid(finish(Slot.EYEWEAR).primary);
        switch (item(Slot.EYEWEAR)) {
            case "eyewear_glasses" -> {
                b.box(head, -3.2F, 3, 2.9F, 3.2F, 4.3F, 3.5F, BattleArt.LENS);
                b.box(head, -3.3F, 4.2F, 2.8F, 3.3F, 4.5F, 3.6F, frame);
                b.box(head, -2.7F, 3.7F, 3.4F, -1, 4.05F, 3.6F, BattleArt.SHINE);
                b.pair(head, 3.1F, 3.4F, -1, 3.35F, 4, 3, frame);
            }
            case "eyewear_goggles" -> {
                b.box(head, -3.3F, 2.6F, 2.8F, 3.3F, 4.8F, 3.9F, frame);
                b.box(head, -2.7F, 3, 3.8F, 2.7F, 4.4F, 4.1F, BattleArt.LENS);
                b.box(head, 0.6F, 3.8F, 4, 2.2F, 4.15F, 4.2F, BattleArt.SHINE);
                b.box(head, -3.4F, 3.1F, -3.4F, 3.4F, 4.3F, 2.9F, frame);
            }
            default -> { }
        }
    }

    private void headset(Matrix4f head) {
        if (!item(Slot.HEADSET).equals("headset_cups")) return;
        Finish finish = finish(Slot.HEADSET);
        b.pair(head, 3.05F, 1.5F, -1.6F, 4.35F, 4.8F, 1.5F, solid(finish.primary));
        b.pair(head, 4.3F, 2.1F, -1, 4.6F, 4.2F, 0.9F, solid(finish.accent));
        b.box(head, 3.3F, 1.1F, 1.3F, 3.6F, 1.5F, 3.7F, BattleArt.DARK);
        if (item(Slot.HEADWEAR).contains("helmet")) return;
        b.pair(head, 3.2F, 4.6F, -0.5F, 3.7F, 8.2F, 0.5F, BattleArt.DARK);
        b.box(head, -3.7F, 7.8F, -0.5F, 3.7F, 8.3F, 0.5F, BattleArt.DARK);
    }

    private void headwear(Matrix4f head) {
        if (!wears(Slot.HEADWEAR)) return;
        Finish finish = finish(Slot.HEADWEAR);
        Paint shell = solid(finish.primary);
        Paint trim = solid(finish.secondary);
        switch (item(Slot.HEADWEAR)) {
            case "nato_helmet_high" -> {
                b.box(head, -3.9F, 4.9F, -3.9F, 3.9F, 8.1F, 3.9F, shell);
                b.box(head, -3.2F, 8.1F, -3.2F, 3.2F, 8.95F, 3.2F, shell);
                b.box(head, -3.5F, 4.6F, 3.4F, 3.5F, 5.4F, 4.35F, shell);
                b.box(head, -3.6F, 2.8F, -3.95F, 3.6F, 5, -2.8F, shell);
                b.pair(head, 3.9F, 5.3F, -2.6F, 4.3F, 6.3F, 2.2F, BattleArt.DARK);
                b.box(head, -1, 5.8F, 3.8F, 1, 7.5F, 4.65F, BattleArt.DARK);
                chinStrap(head);
            }
            case "nato_helmet_full" -> {
                b.box(head, -4.1F, 4.7F, -4.1F, 4.1F, 8.1F, 4.1F, shell);
                b.box(head, -3.4F, 8.1F, -3.4F, 3.4F, 8.95F, 3.4F, shell);
                b.pair(head, 3.1F, 1.9F, -3.4F, 4.3F, 5, 1.9F, shell);
                b.box(head, -4.1F, 1.9F, -4.3F, 4.1F, 5, -2.9F, shell);
                b.box(head, -3.7F, 4.6F, 3.6F, 3.7F, 5.2F, 4.9F, shell);
                chinStrap(head);
            }
            case "nato_patrol_cap" -> {
                b.box(head, -3.5F, 5.4F, -3.5F, 3.5F, 7.9F, 3.5F, cloth(finish));
                b.box(head, -3.6F, 4.8F, -3.6F, 3.6F, 5.6F, 3.6F, trim);
                b.box(head, -2.9F, 4.7F, 3.3F, 2.9F, 5.2F, 6.4F, trim);
            }
            case "edc_helmet_ridge" -> {
                b.box(head, -4.1F, 5, -4.1F, 4.1F, 8.1F, 4.1F, shell);
                b.box(head, -3.4F, 8.1F, -3.4F, 3.4F, 8.7F, 3.4F, shell);
                b.box(head, -0.9F, 8, -4.4F, 0.9F, 9.3F, 3.9F, shell);
                b.box(head, -4.25F, 4.7F, 3.6F, 4.25F, 5.4F, 4.8F, shell);
                b.pair(head, 3.2F, 1.9F, -3.9F, 4.3F, 5.2F, 1.8F, shell);
                b.box(head, -4.4F, 1.7F, -4.7F, 4.4F, 5.2F, -3, shell);
                // Lies under a cover, which is slightly larger.
                b.box(head, -4.16F, 6, -4.16F, 4.16F, 6.7F, 4.16F, trim);
                chinStrap(head);
            }
            case "edc_field_cap" -> {
                b.box(head, -3.5F, 5.4F, -3.5F, 3.5F, 7.3F, 3.5F, cloth(finish));
                b.box(head, -3.5F, 7.2F, 0.8F, 3.5F, 9.3F, 3.5F, cloth(finish));
                b.box(head, -3.5F, 7.2F, -1.4F, 3.5F, 8.3F, 0.9F, cloth(finish));
                b.box(head, -3.6F, 4.8F, -3.6F, 3.6F, 5.6F, 3.6F, trim);
                b.box(head, -2.8F, 4.7F, 3.3F, 2.8F, 5.2F, 5, trim);
            }
            default -> { }
        }
    }

    private void chinStrap(Matrix4f head) { b.pair(head, 3.2F, -0.3F, 1.6F, 3.45F, 4.9F, 2.1F, BattleArt.DARK); }

    /** Fabric over the matching dome. Rails, skirts and the neck guard stay visible. */
    private void cover(Matrix4f head) {
        if (!wears(Slot.HELMET_COVER)) return;
        Paint cloth = cloth(finish(Slot.HELMET_COVER));
        switch (item(Slot.HELMET_COVER)) {
            case "nato_cover_high" -> {
                b.box(head, -4.02F, 5.5F, -4.02F, 4.02F, 8.2F, 4.02F, cloth);
                b.box(head, -3.3F, 8.1F, -3.3F, 3.3F, 9.1F, 3.3F, cloth);
            }
            case "nato_cover_full" -> {
                b.box(head, -4.22F, 5.1F, -4.22F, 4.22F, 8.2F, 4.22F, cloth);
                b.box(head, -3.5F, 8.1F, -3.5F, 3.5F, 9.1F, 3.5F, cloth);
            }
            case "edc_cover_ridge" -> {
                b.box(head, -4.24F, 5.5F, -4.24F, 4.24F, 8.2F, 4.24F, cloth);
                b.box(head, -3.5F, 8.1F, -3.5F, 3.5F, 8.85F, 3.5F, cloth);
                b.box(head, -1, 8, -4.5F, 1, 9.45F, 4, cloth);
            }
            default -> { }
        }
    }
}
