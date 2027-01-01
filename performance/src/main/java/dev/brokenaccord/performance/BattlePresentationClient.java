package dev.brokenaccord.performance;

import java.util.Arrays;
import java.util.HashMap;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundSourceEvent;
import net.neoforged.neoforge.client.event.sound.PlayStreamingSourceEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.lwjgl.glfw.GLFW;

import static dev.brokenaccord.performance.BattlePresentation.Stage;

/** Inactive until an integrated match explicitly opens a session. */
@Mod(value = "brokenaccord_performance", dist = Dist.CLIENT)
public final class BattlePresentationClient {
    private static final boolean TRACE = Boolean.getBoolean("brokenaccord.presentationTrace");
    private BattlePresentation session;
    private BattleSoundBudget budget;
    private volatile BattleSoundBudget.StartProbe gunStarts;
    private int frames;
    private BattlePresentation renderedView;
    private final HashMap<Object, long[]> sounds = new HashMap<>();

    public BattlePresentationClient() {
        var bus = NeoForge.EVENT_BUS;
        bus.addListener(this::level);
        bus.addListener(this::frame);
        bus.addListener(this::hud);
        bus.addListener(this::key);
        bus.addListener(this::sound);
        if (TRACE) {
            bus.addListener(this::staticStarted);
            bus.addListener(this::streamStarted);
        }
        bus.addListener(this::stop);
    }

    private void staticStarted(PlaySoundSourceEvent event) {
        var probe = gunStarts;
        if (probe != null) probe.started(event.getSound());
    }

    private void streamStarted(PlayStreamingSourceEvent event) {
        var probe = gunStarts;
        if (probe != null) probe.started(event.getSound());
    }

    private void stop(ServerStoppingEvent event) {
        var match = BattlePresentation.active;
        if (match != null && event.getServer() == match.owner) match.close();
    }

    private void key(InputEvent.Key event) {
        var match = BattlePresentation.active;
        if (match != null && !match.live() && event.getKey() == GLFW.GLFW_KEY_BACKSPACE
                && event.getAction() == GLFW.GLFW_PRESS && Minecraft.getInstance().screen == null)
            match.cancelled = true;
    }

    private void level(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        var match = BattlePresentation.active;
        if (match != null && match.stage == Stage.VIEW) renderedView = match;
    }

    private void frame(RenderFrameEvent.Post event) {
        var rendered = renderedView;
        renderedView = null;
        var match = BattlePresentation.active;
        if (match != session) {
            var ended = gunStarts;
            gunStarts = null;
            if (ended != null) {
                System.out.println("BA_GUN_CHANNEL tracked=" + ended.tracked()
                        + " confirmed=" + ended.confirmed() + " overwritten=" + ended.overwritten());
            }
            if (TRACE && budget != null) {
                System.out.println("BA_AUDIO enabled=" + session.filterAudio
                        + " requested=" + Arrays.toString(budget.requested)
                        + " admitted=" + Arrays.toString(budget.played));
                sounds.forEach((id, counts) -> System.out.println("BA_CUE id=" + id
                        + " requests=" + counts[0] + " withheld=" + counts[1]));
            }
            var previous = session;
            session = match;
            frames = 0;
            sounds.clear();
            budget = match == null ? null : new BattleSoundBudget(System.nanoTime());
            if (TRACE && match != null) gunStarts = new BattleSoundBudget.StartProbe();
            // Publish only after the old session has detached and its final counters have been emitted.
            if (previous != null && previous.stage == Stage.CLOSED) previous.clientDrained = true;
        }
        if (match == null || match.stage != Stage.VIEW) return;
        var mc = Minecraft.getInstance();
        if (rendered != match || mc.level == null || mc.player == null || mc.getSingleplayerServer() != match.owner
                || mc.getOverlay() != null || mc.screen != null || mc.isPaused()
                || !mc.level.hasChunkAt(match.objective)
                || !mc.levelRenderer.isSectionCompiled(match.objective.below())
                || !armed(mc, match.firstId, match.first) || !armed(mc, match.secondId, match.second)) {
            frames = 0;
            match.readyAt = 0;
            return;
        }
        if (++frames >= 3) match.readyAt = System.nanoTime();
    }

    private boolean armed(Minecraft mc, int id, UUID uuid) {
        return mc.level.getEntity(id) instanceof LivingEntity actor && actor.isAlive()
                && actor.getUUID().equals(uuid) && !actor.getMainHandItem().isEmpty();
    }

    private void hud(RenderGuiEvent.Pre event) {
        var match = BattlePresentation.active;
        if (match == null) return;
        var stage = match.stage;
        var mc = Minecraft.getInstance();
        if (stage == Stage.LIVE || stage == Stage.CLOSED || mc.screen != null
                || mc.getSingleplayerServer() != match.owner) return;
        // The regular HUD and chat previously appeared above the deployment panel.
        event.setCanceled(true);
        GuiGraphics g = event.getGuiGraphics();
        int w = g.guiWidth(), h = g.guiHeight(), x = w / 2, y = h / 2;
        int left = x - Math.min(135, x - 14), right = w - left;
        int gold = 0xffffbc5a, light = 0xffeaf1ef, muted = 0xff9aafaf;
        g.fill(0, 0, w, h, 0xf009141a);
        for (int i = x % 24; i < w; i += 24) g.fill(i, 0, i + 1, h, 0x112e5964);
        for (int j = y % 24; j < h; j += 24) g.fill(0, j, w, j + 1, 0x112e5964);
        var font = mc.font;
        g.fill(left, y - 49, left + 4, y - 33, gold);
        g.drawString(font, "BROKEN ACCORD", left + 10, y - 49, light, false);
        g.drawString(font, "BREAKTHROUGH", left + 10, y - 38, muted, false);
        String label = switch (stage) {
            case TERRAIN -> "Preparing terrain";
            case DEPLOY -> "Deploying forces";
            default -> "Checking battlefield view";
        };
        g.drawString(font, label, left, y - 7, light, false);
        int count = match.deployed;
        String detail = stage == Stage.TERRAIN ? "01 / 03" : stage == Stage.DEPLOY
                ? count + " / " + match.expected : "03 / 03";
        g.drawString(font, detail, right - font.width(detail), y - 7, gold, false);
        int band = Math.max(1, (right - left - 8) / 3);
        for (int i = 0; i < 3; i++) {
            int start = left + (band + 4) * i;
            g.fill(start, y + 10, start + band, y + 13, 0xff294047);
            if (i < stage.ordinal()) g.fill(start, y + 10, start + band, y + 13, gold);
            if (i == stage.ordinal()) {
                if (stage == Stage.DEPLOY) g.fill(start, y + 10, start + band * count / match.expected, y + 13, gold);
                else {
                    int pos = (int)((System.nanoTime() - match.started) / 15_000_000L % band);
                    g.fill(start + pos, y + 10, start + Math.min(pos + 12, band), y + 13, gold);
                }
            }
        }
        g.drawString(font, "Match clock held", left, y + 25, muted, false);
        g.drawString(font, "[Backspace] Cancel", left, y + 42, muted, false);
    }

    private void sound(PlaySoundEvent event) {
        var match = BattlePresentation.active;
        if (match == null || match != session || budget == null || (!match.filterAudio && !TRACE)) return;
        var mc = Minecraft.getInstance();
        var cue = event.getSound();
        if (!mc.isSameThread() || mc.player == null || mc.getSingleplayerServer() != match.owner
                || cue == null || cue.isLooping() || cue.isRelative()) return;
        var id = cue.getLocation();
        long[] trace = null;
        if (TRACE && (sounds.size() < 96 || sounds.containsKey(id))) {
            trace = sounds.computeIfAbsent(id, ignored -> new long[2]);
            trace[0]++;
        }
        int kind = category(cue, mc.player.isSpectator());
        if (kind < 0) return;
        var eye = mc.gameRenderer.getMainCamera().getPosition();
        double dx = cue.getX() - eye.x, dy = cue.getY() - eye.y, dz = cue.getZ() - eye.z;
        if (!mc.player.isSpectator() && dx * dx + dy * dy + dz * dz < 25) return;
        if (!match.filterAudio) {
            budget.observeUnfiltered(kind, dx, dy, dz);
        } else if (!budget.allow(kind, dx, dy, dz, System.nanoTime())) {
            event.setSound(null);
            if (trace != null) trace[1]++;
            return;
        }
        if (TRACE && kind == BattleSoundBudget.GUN && id.getNamespace().equals("tacz")
                && id.getPath().equals("gun")) {
            var probe = gunStarts;
            if (probe != null) probe.admit(cue);
        }
    }

    private static int category(SoundInstance cue, boolean spectator) {
        var id = cue.getLocation();
        String path = id.getPath();
        if (cue.getClass().getName().startsWith("com.tacz.guns.client.sound.")
                || id.getNamespace().equals("tacz")) {
            if (path.contains("hit") || path.contains("impact") || path.contains("whizz"))
                return spectator ? BattleSoundBudget.IMPACT : -1;
            if (spectator || path.contains("shoot_3p") || path.contains("silence_3p"))
                return BattleSoundBudget.GUN;
            return -1;
        }
        if (!id.getNamespace().equals("minecraft")) return -1;
        if (path.startsWith("entity.pillager.")) return BattleSoundBudget.BODY;
        if (path.endsWith(".step") && (spectator || cue.getSource() == SoundSource.HOSTILE))
            return BattleSoundBudget.FOOT;
        if (spectator && (path.endsWith(".hit") || path.endsWith(".hurt") || path.endsWith(".death")
                || path.endsWith(".break") || path.startsWith("item.armor.equip")))
            return BattleSoundBudget.IMPACT;
        return -1;
    }
}
