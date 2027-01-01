package org.brokenaccord.client.ui;

import java.util.HashMap;
import java.util.Map;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.client.ui.BattleModel.Builder;
import org.brokenaccord.client.ui.BattleModel.Paint;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector2f;
import org.joml.Vector3f;

/**
 * Original soldier sculpts. Units are sixteenths of a block with Y up, boots at zero and the face toward positive Z,
 * so the soldier's right hand is on negative X. The gear is appearance only and stands for no protection or storage.
 */
final class BattleArt {
    private BattleArt() {}

    /** Rifle arms meet the mount below. Relaxed arms hang at the sides. */
    enum Pose { RIFLE, RELAXED }

    static final float HEIGHT = 39.6F;
    /** Length a rifle is scaled to, stock to muzzle, against this figure. */
    static final float RIFLE_LENGTH = 18;
    /**
     * Most a rifle may extend from the foot of its grip to the muzzle. A rifle without a stock has nearly all of its
     * length in front of the grip, so at full length it would be oversized and its muzzle would leave the view.
     */
    static final float RIFLE_FRONT = 14.2F;
    static final float BOW_LENGTH = 21;

    private static final Vector3f RIFLE_MIDDLE = new Vector3f(1.3F, 20.4F, 6.6F);
    private static final float RIFLE_SLOPE = -0.64F;
    private static final Vector3f GRIP_HAND = new Vector3f(-1.9F, 21.2F, 6.2F);
    private static final Vector3f SUPPORT_HAND = new Vector3f(3.7F, 17.7F, 6.3F);
    private static final Vector3f SIDE_HAND = new Vector3f(7.6F, 15.4F, 2.2F);

    private record Key(Role side, Pose pose, boolean armed) {}
    private static final Map<Key, BattleModel> MODELS = new HashMap<>();

    /** Armed figures carry a sculpted rifle. Only the backdrop uses it. The kit view holds the real item instead. */
    static BattleModel soldier(Role side, Pose pose, boolean armed) {
        return MODELS.computeIfAbsent(new Key(side == Role.EDC ? Role.EDC : Role.NATO, pose, armed), BattleArt::sculpt);
    }

    /** Places a rifle centered on the origin with its muzzle toward positive X. */
    static Matrix4f rifleMount() {
        return new Matrix4f().translation(RIFLE_MIDDLE).rotateZ(RIFLE_SLOPE);
    }

    /**
     * The same mount moved so a measured rifle's pistol grip sits in the right glove. A deep magazine raises the grip
     * above the middle of the outline, which would leave the glove hanging below it. The foot of the grip is given in
     * figure units from the rifle's middle. The move is limited, so an odd shape can never leave the hands entirely.
     * The forward limit is larger because a grip at the very rear needs about 3.2.
     */
    static Matrix4f rifleMount(Vector2f foot) {
        Matrix4f mount = rifleMount();
        if (foot == null) return mount;
        Vector3f hand = rifleMount().invert().transformPosition(new Vector3f(GRIP_HAND));
        // The palm closes a little above the foot and, because grips lean back, slightly ahead of it.
        float along = Math.clamp(hand.x - foot.x - 0.35F, -2.5F, 4);
        float up = Math.clamp(hand.y - foot.y - 1, -2.5F, 2.5F);
        return mount.translate(along, up, 0);
    }

    /** Places a bow centered on the origin whose tips run from lower left to upper right. */
    static Matrix4f bowMount() {
        return new Matrix4f().translation(-SIDE_HAND.x, SIDE_HAND.y - 0.6F, SIDE_HAND.z + 0.6F)
                .rotateY(0.9F).rotateZ((float) Math.PI / 4).translate(0.8F, -0.8F, 0);
    }

    /** Everything that differs between the two sides. */
    private record Colors(Paint cloth, Paint cuff, Paint gear, Paint pouch, Paint helmet, Paint boot, Paint glove,
                          Paint face, Paint mark) {}

    static final Paint DARK = new Paint(1, 0.08F, 0x2B2F31);
    static final Paint METAL = new Paint(1, 0.06F, 0x6E767A);
    static final Paint SOLE = new Paint(1, 0.05F, 0x1D1C1B);
    static final Paint LENS = new Paint(1, 0.10F, 0x1A2730);
    static final Paint SHINE = new Paint(1, 0.02F, 0x7F9BA8);
    static final Paint SKIN = new Paint(1, 0.04F, 0xB98A68);
    static final Paint NATO_MARK = new Paint(1, 0.03F, 0x3D86D8);
    static final Paint EDC_MARK = new Paint(1, 0.03F, 0xD8483E);

    private static final Colors NATO = new Colors(
            new Paint(2.1F, 0.07F, 0x8A8463, 0x6E7152, 0x5A5B40, 0x9A9272),
            new Paint(1, 0.08F, 0x5D5D45),
            new Paint(1, 0.07F, 0x8E7A57),
            new Paint(1, 0.09F, 0x7C6A4B),
            new Paint(2.4F, 0.06F, 0x837E5D, 0x6C6E50, 0x8F8867),
            new Paint(1, 0.09F, 0x6F563B),
            new Paint(1, 0.08F, 0x6B5C43),
            new Paint(1, 0.08F, 0x5F6149),
            NATO_MARK);

    private static final Colors EDC = new Colors(
            new Paint(2.3F, 0.07F, 0x6F6D69, 0x595855, 0x7F7B74, 0x4B4B4A),
            new Paint(1, 0.08F, 0x474645),
            new Paint(1, 0.08F, 0x34383B),
            new Paint(1, 0.09F, 0x6B4636),
            new Paint(2.6F, 0.06F, 0x5E605F, 0x505352),
            new Paint(1, 0.08F, 0x2A2725),
            new Paint(1, 0.08F, 0x303233),
            new Paint(1, 0.07F, 0x26292B),
            EDC_MARK);

    private static BattleModel sculpt(Key key) {
        boolean nato = key.side == Role.NATO;
        Colors c = nato ? NATO : EDC;
        Builder b = new Builder();
        Matrix4f body = new Matrix4f();

        leg(b, c, 1, 0.075F, 0.03F);
        leg(b, c, -1, -0.085F, -0.13F);

        // Hips, belt and jacket.
        b.box(body, -4.2F, 14.4F, -2.3F, 4.2F, 18, 2.3F, c.cloth);
        b.box(body, -4.6F, 17.3F, -2.7F, 4.6F, 18.7F, 2.7F, c.gear);
        b.box(body, -0.8F, 17.4F, 2.7F, 0.8F, 18.6F, 3.05F, METAL);
        b.pair(body, 3.5F, 15.1F, -1.7F, 5.5F, 18.1F, 1.3F, c.pouch);
        b.pair(body, 3.4F, 17.4F, -1.8F, 5.7F, 18.3F, 1.45F, c.gear);
        b.box(body, -4.4F, 18, -2.4F, 4.4F, 28.4F, 2.4F, c.cloth);
        b.box(body, -3.2F, 28.2F, -1.9F, 3.2F, 29.4F, 1.9F, c.cloth);
        // The scarf continues down into the collar. Squares are left out when their middle is buried, so this is one row
        // high with its middle in the opening. It stays behind the collar's faces and inside the turned scarf.
        if (nato) b.box(body, -2.95F, 29.05F, -1.85F, 2.95F, 30.05F, 1.85F, c.face);
        else b.box(body, -1.6F, 28.8F, -1.6F, 1.6F, 31, 1.6F, c.face);
        if (nato) natoCarrier(b, body, c); else edcCarrier(b, body, c);

        Matrix4f head = head(nato);
        if (nato) natoHead(b, head, c); else edcHead(b, head, c);

        arm(b, c, nato, 1, key.pose);
        arm(b, c, nato, -1, key.pose);
        if (key.armed) rifle(b, rifleMount(), c);
        return b.build();
    }

    // ---- Frames shared with the player's own outfit, so every soldier stands and holds a weapon the same way ----

    /** Bottom of the chin, turned slightly to one side. */
    static Matrix4f head(boolean nato) {
        return new Matrix4f().translation(0, 30.4F, 0).rotateY(nato ? 0.16F : -0.14F).rotateX(0.05F);
    }

    /** Hip joint. Side is one for the soldier's left leg and minus one for the right. */
    static Matrix4f leg(int side, float lean, float step) {
        return new Matrix4f().translation(side * 2.3F, 16, 0).rotateZ(lean).rotateX(step);
    }

    /** The foot stays flat on the ground however the leg leans. */
    static Matrix4f foot(Matrix4f leg, int side) {
        Vector3f ankle = leg.transformPosition(new Vector3f(0, -13.6F, 0));
        return new Matrix4f().translation(ankle.x, 0, ankle.z).rotateY(side * 0.22F);
    }

    private static void leg(Builder b, Colors c, int side, float lean, float step) {
        Matrix4f leg = leg(side, lean, step);
        b.box(leg, -2.2F, -8, -2.2F, 2.2F, 0.6F, 2.2F, c.cloth);
        b.box(leg, -1.9F, -13, -1.9F, 1.9F, -7.6F, 1.9F, c.cloth);
        b.box(leg, side * 2.2F, -6.6F, -1.5F, side * 2.9F, -3, 1.6F, c.cloth);
        b.box(leg, side * 2.2F, -3.7F, -1.6F, side * 3.05F, -2.9F, 1.75F, c.cuff);
        b.box(leg, -1.7F, -9.3F, 1.8F, 1.7F, -6.5F, 2.9F, c.gear);
        b.box(leg, -1.2F, -8.7F, 2.9F, 1.2F, -7.1F, 3.2F, DARK);
        b.box(leg, -2.25F, -8.5F, -2.25F, 2.25F, -7.9F, 2.25F, c.cuff);
        b.box(leg, -2.1F, -12.7F, -2.1F, 2.1F, -11.7F, 2.1F, c.cuff);
        Matrix4f foot = foot(leg, side);
        b.box(foot, -1.95F, 1.6F, -1.95F, 1.95F, 4, 2, c.boot);
        b.box(foot, -2.05F, 0.4F, -2.2F, 2.05F, 2, 3.5F, c.boot);
        b.box(foot, -1.1F, 2, 1.9F, 1.1F, 3.5F, 2.3F, c.cuff);
        b.box(foot, -2.15F, 0, -2.3F, 2.15F, 0.5F, 3.7F, SOLE);
    }

    /** Compact plate carrier, three open magazine pouches, a slim pack and a back radio. */
    private static void natoCarrier(Builder b, Matrix4f body, Colors c) {
        b.box(body, -3.7F, 19.4F, 2.2F, 3.7F, 27.1F, 3.5F, c.gear);
        b.box(body, -3.7F, 19.4F, -3.6F, 3.7F, 27.1F, -2.2F, c.gear);
        b.box(body, -4.9F, 19.7F, -2.7F, 4.9F, 23.1F, 2.7F, c.gear);
        b.pair(body, 1.9F, 26.6F, -2.9F, 3.4F, 28.95F, 2.9F, c.gear);
        for (float y = 24.4F; y < 26; y += 0.9F) b.box(body, -3.4F, y, 3.4F, 3.4F, y + 0.4F, 3.75F, c.pouch);
        for (int i = -1; i <= 1; i++) {
            float x = i * 2.45F;
            b.box(body, x - 1.05F, 19.7F, 3.4F, x + 1.05F, 23, 4.9F, c.pouch);
            b.box(body, x - 0.8F, 22.8F, 3.6F, x + 0.8F, 24.1F, 4.6F, DARK);
            b.box(body, x - 0.25F, 21, 4.8F, x + 0.25F, 24.3F, 5.05F, c.gear);
        }
        // Blue frame badge, the same shape as the menu's NATO mark.
        b.box(body, -1.5F, 25.4F, 3.5F, 1.5F, 26.9F, 3.95F, c.mark);
        b.box(body, -0.9F, 25.85F, 3.9F, 0.9F, 26.45F, 4.1F, DARK);

        b.box(body, -3.2F, 19.8F, -6.2F, 1.9F, 27.6F, -3.4F, c.cloth);
        b.box(body, -2.6F, 20.4F, -7.1F, 1.3F, 24, -6, c.pouch);
        b.box(body, -3.4F, 26.4F, -6.4F, 2.1F, 27.9F, -3.4F, c.gear);
        b.box(body, 2.3F, 21.6F, -5, 4.2F, 26.8F, -3.4F, DARK);
        b.box(body, 3.4F, 26.8F, -4.4F, 3.75F, 36, -4.05F, DARK);
    }

    /** Long carrier over a smock skirt, four low flap pouches, a folded hood and a roll-top pack. */
    private static void edcCarrier(Builder b, Matrix4f body, Colors c) {
        b.box(body, -4.75F, 12.6F, -2.8F, 4.75F, 17.4F, 2.8F, c.cloth);
        b.box(body, -4.1F, 17.9F, 2.2F, 4.1F, 26.4F, 3.4F, c.gear);
        b.box(body, -4.1F, 17.9F, -3.5F, 4.1F, 26.4F, -2.2F, c.gear);
        b.box(body, -5, 18.6F, -2.8F, 5, 22.4F, 2.8F, c.gear);
        b.pair(body, 2.1F, 26, -2.8F, 3.3F, 28.9F, 2.8F, c.gear);
        for (int i = 0; i < 4; i++) {
            float x = -3.15F + i * 2.1F;
            b.box(body, x - 0.92F, 18, 3.3F, x + 0.92F, 21, 4.7F, c.pouch);
            b.box(body, x - 1, 20.4F, 3.3F, x + 1, 21.7F, 5, c.gear);
            b.box(body, x - 0.2F, 20.1F, 4.9F, x + 0.2F, 20.7F, 5.15F, METAL);
        }
        b.box(body, -3.6F, 22.6F, 3.3F, 3.6F, 23.1F, 3.7F, c.pouch);
        // Red diamond badge, the same shape as the menu's EDC mark.
        Matrix4f badge = new Matrix4f().translation(0, 24.9F, 0).rotateZ((float) Math.PI / 4);
        b.box(badge, -0.95F, -0.95F, 3.3F, 0.95F, 0.95F, 3.9F, c.mark);

        b.box(body, -2.8F, 28.2F, -2.4F, 2.8F, 30.2F, 2.4F, c.cloth);
        b.box(body, -2.7F, 26.8F, -4.6F, 2.7F, 30, -2.2F, c.cloth);
        b.box(body, -3.8F, 18.8F, -6.2F, 3.8F, 25.4F, -3.4F, c.pouch);
        b.box(body, -4.7F, 25, -6.4F, 4.7F, 27.2F, -4, c.cloth);
        b.pair(body, 2.2F, 24.8F, -6.6F, 2.8F, 27.4F, -3.8F, DARK);
    }

    /** High-cut helmet with exposed ear cups, side rails and clear-framed glasses over a scarf. */
    private static void natoHead(Builder b, Matrix4f head, Colors c) {
        b.box(head, -3.1F, 0, -3, 3.1F, 6.6F, 3, SKIN);
        b.box(head, -3.25F, -0.6F, -3.15F, 3.25F, 2.3F, 3.25F, c.face);
        b.box(head, -3.2F, 3, 2.9F, 3.2F, 4.4F, 3.5F, LENS);
        b.box(head, -2.7F, 3.8F, 3.4F, -1, 4.15F, 3.6F, SHINE);
        b.pair(head, 3.1F, 3.4F, -1, 3.3F, 4, 3, DARK);
        b.box(head, -3.9F, 4.9F, -3.9F, 3.9F, 8.1F, 3.9F, c.helmet);
        b.box(head, -3.2F, 8.1F, -3.2F, 3.2F, 8.95F, 3.2F, c.helmet);
        b.box(head, -3.5F, 4.6F, 3.4F, 3.5F, 5.4F, 4.35F, c.helmet);
        b.box(head, -3.6F, 2.8F, -3.95F, 3.6F, 5, -2.8F, c.helmet);
        b.pair(head, 3.9F, 5.3F, -2.6F, 4.2F, 6.3F, 2.2F, DARK);
        b.box(head, -1, 5.8F, 3.8F, 1, 7.5F, 4.65F, DARK);
        b.box(head, -1.2F, 5.8F, -4.7F, 1.2F, 7.4F, -3.8F, c.pouch);
        b.pair(head, 3.05F, 1.5F, -1.6F, 4.35F, 4.8F, 1.5F, DARK);
        b.pair(head, 4.3F, 2.1F, -1, 4.6F, 4.2F, 0.9F, c.gear);
        b.pair(head, 3.2F, -0.3F, 1.6F, 3.4F, 4.9F, 2.1F, DARK);
    }

    /** Ridged helmet with a flared neck guard, balaclava and sealed goggles. */
    private static void edcHead(Builder b, Matrix4f head, Colors c) {
        b.box(head, -3.15F, -0.6F, -3.05F, 3.15F, 6.6F, 3.05F, c.face);
        b.box(head, -3.3F, 2.6F, 2.9F, 3.3F, 4.8F, 3.9F, DARK);
        b.box(head, -2.7F, 3, 3.8F, 2.7F, 4.4F, 4.1F, LENS);
        b.box(head, 0.6F, 3.8F, 4, 2.2F, 4.15F, 4.2F, SHINE);
        b.box(head, -4.1F, 5, -4.1F, 4.1F, 8.1F, 4.1F, c.helmet);
        b.box(head, -3.4F, 8.1F, -3.4F, 3.4F, 8.7F, 3.4F, c.helmet);
        b.box(head, -0.9F, 8, -4.4F, 0.9F, 9.3F, 3.9F, c.helmet);
        b.box(head, -4.25F, 4.7F, 3.6F, 4.25F, 5.4F, 4.8F, c.helmet);
        b.pair(head, 3.2F, 1.9F, -3.9F, 4.3F, 5.2F, 1.8F, c.helmet);
        b.box(head, -4.4F, 1.7F, -4.7F, 4.4F, 5.2F, -3, c.helmet);
        b.box(head, -4.2F, 6, -4.2F, 4.2F, 6.7F, 4.2F, c.gear);
        b.pair(head, 3.1F, -0.4F, 1, 3.35F, 2.2F, 1.6F, DARK);
    }

    /** Shoulder and elbow frames, with the elbow bent so the hand reaches its place in this pose. */
    static Matrix4f[] arm(Pose pose, int side) {
        boolean left = side > 0;
        Vector3f hand = pose == Pose.RELAXED ? new Vector3f(side * SIDE_HAND.x, SIDE_HAND.y, SIDE_HAND.z)
                : new Vector3f(left ? SUPPORT_HAND : GRIP_HAND);
        Vector3f bend = pose == Pose.RELAXED ? new Vector3f(side * 0.4F, 0, -1)
                : left ? new Vector3f(1, -0.5F, -0.3F) : new Vector3f(-1, -0.7F, -0.2F);
        Vector3f shoulder = new Vector3f(side * 5.7F, 27, 0);
        float upper = 6.5F;
        float lower = 6.4F;
        Vector3f reach = new Vector3f(hand).sub(shoulder);
        float length = Math.min(reach.length(), upper + lower - 0.05F);
        reach.normalize();
        float along = (upper * upper - lower * lower + length * length) / (2 * length);
        Vector3f out = new Vector3f(bend).fma(-bend.dot(reach), reach).normalize();
        Vector3f elbow = new Vector3f(shoulder).fma(along, reach)
                .fma((float) Math.sqrt(Math.max(0, upper * upper - along * along)), out);
        return new Matrix4f[] {bone(shoulder, elbow), bone(elbow, hand)};
    }

    /** Both sides carry a colored band and their own badge shape on the outer arm. */
    static void armBadge(Builder b, Matrix4f top, boolean nato, int side) {
        Paint mark = nato ? NATO_MARK : EDC_MARK;
        b.box(top, -2, -4.3F, -2, 2, -3.6F, 2, mark);
        if (nato) {
            b.box(top, side * 1.8F, -3, -1.2F, side * 2.15F, -0.9F, 1.2F, mark);
            b.box(top, side * 2.1F, -2.5F, -0.7F, side * 2.3F, -1.4F, 0.7F, DARK);
        } else {
            Matrix4f badge = new Matrix4f(top).translate(0, -1.7F, 0).rotateX((float) Math.PI / 4);
            b.box(badge, side * 1.8F, -0.85F, -0.85F, side * 2.2F, 0.85F, 0.85F, mark);
        }
    }

    private static void arm(Builder b, Colors c, boolean nato, int side, Pose pose) {
        Matrix4f[] frames = arm(pose, side);
        Matrix4f top = frames[0];
        b.box(top, -1.9F, -5.4F, -1.9F, 1.9F, 1.7F, 1.9F, c.cloth);
        b.box(top, -1.75F, -7.2F, -1.75F, 1.75F, -5, 1.75F, c.cuff);
        armBadge(b, top, nato, side);

        Matrix4f fore = frames[1];
        b.box(fore, -1.55F, -4.9F, -1.55F, 1.55F, 0.6F, 1.55F, c.cloth);
        b.box(fore, -1.7F, -5.4F, -1.7F, 1.7F, -4.5F, 1.7F, c.cuff);
        b.box(fore, -1.5F, -7.4F, -1.5F, 1.5F, -5, 1.5F, c.glove);
        b.box(fore, -1.25F, -8.3F, -1.35F, 1.25F, -7, 1.2F, c.glove);
    }

    /** Frame whose negative Y axis runs from one joint to the next. */
    private static Matrix4f bone(Vector3f from, Vector3f to) {
        Vector3f way = new Vector3f(to).sub(from).normalize();
        return new Matrix4f().translation(from).rotate(new Quaternionf().rotationTo(0, -1, 0, way.x, way.y, way.z));
    }

    /** Generic original rifle for the backdrop figures. It copies no real or modded weapon. */
    private static void rifle(Builder b, Matrix4f gun, Colors c) {
        b.box(gun, -9, -1.7F, -0.6F, -8.2F, 1.2F, 0.6F, DARK);
        b.box(gun, -8.3F, -0.9F, -0.5F, -5, 1, 0.5F, c.gear);
        b.box(gun, -5.1F, -0.1F, -0.4F, -3.4F, 0.8F, 0.4F, DARK);
        b.box(gun, -3.6F, -0.9F, -0.75F, 1.8F, 1.1F, 0.75F, DARK);
        b.box(gun, 1.8F, -0.6F, -0.8F, 5.9F, 0.9F, 0.8F, c.gear);
        b.box(gun, 5.8F, -0.1F, -0.3F, 8.4F, 0.5F, 0.3F, METAL);
        b.box(gun, 8.1F, -0.3F, -0.45F, 9, 0.7F, 0.45F, DARK);
        b.box(gun, -3.2F, 1.1F, -0.35F, 5.6F, 1.45F, 0.35F, DARK);
        b.box(gun, -2, 1.4F, -0.6F, 0.4F, 2.7F, 0.6F, DARK);
        b.box(gun, 0.3F, 1.7F, -0.4F, 0.55F, 2.5F, 0.4F, SHINE);
        Matrix4f grip = new Matrix4f(gun).translate(-2.6F, -0.8F, 0).rotateZ(-0.35F);
        b.box(grip, -0.6F, -2.4F, -0.5F, 0.6F, 0, 0.5F, DARK);
        Matrix4f magazine = new Matrix4f(gun).translate(0.4F, -0.8F, 0).rotateZ(0.18F);
        b.box(magazine, -0.8F, -3.2F, -0.45F, 0.8F, 0, 0.45F, METAL);
    }
}
