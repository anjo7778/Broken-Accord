package org.brokenaccord.smoke.control;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.regex.Pattern;
import net.minecraft.commands.CommandSource;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.ModList;

/** Aggregate diagnostic only. No player source, raw feedback, path or exception text escapes. */
public final class HostedRagdollStatus {
    private static final String UNKNOWN = "backend=unknown active=unknown rigged=unknown";

    private HostedRagdollStatus() {}

    public static String read(MinecraftServer server) {
        try {
            if (!allowed(server)) return UNKNOWN;
            var dispatcher = server.getCommands().getDispatcher();
            var root = dispatcher.getRoot().getChild("ragdoll");
            if (!(root instanceof LiteralCommandNode<?>) || root.getRedirect() != null) return UNKNOWN;
            var status = root.getChild("status");
            if (!(status instanceof LiteralCommandNode<?>) || status.getRedirect() != null
                    || status.getCommand() == null) return UNKNOWN;
            var sink = new Sink();
            var source = server.createCommandSourceStack().withSource(sink);
            if (source.getEntity() != null || !root.canUse(source) || !status.canUse(source)) return UNKNOWN;
            if (dispatcher.execute("ragdoll status", source) <= 0) return UNKNOWN;
            return sink.summary();
        } catch (IOException | CommandSyntaxException | RuntimeException unavailable) {
            return UNKNOWN;
        }
    }

    private static boolean allowed(MinecraftServer server) throws IOException {
        if (server == null || !server.isSameThread() || !server.isSingleplayer() || server.isPublished()
                || !Boolean.getBoolean("brokenaccord.clientSmoke") || !Boolean.getBoolean("brokenaccord.expectCompat")
                || !"true".equals(System.getenv("GITHUB_ACTIONS"))
                || !"github-hosted".equals(System.getenv("RUNNER_ENVIRONMENT"))
                || !"Linux".equals(System.getenv("RUNNER_OS"))
                || !ModList.get().isLoaded("activeragdoll") || !ModList.get().isLoaded("tacz")
                || !"Broken Accord Demo".equals(server.getWorldData().getLevelName())) return false;
        var players = server.getPlayerList().getPlayers();
        if (players.size() != 1 || !server.isSingleplayerOwner(players.getFirst().getGameProfile())
                || players.getFirst().level() != server.overworld()) return false;
        Path home = Path.of(System.getenv("BA_CLIENT_HOME")).toRealPath();
        return home.getFileName().toString().startsWith("ba-client-")
                && home.getParent().equals(Path.of(System.getenv("RUNNER_TEMP")).toRealPath())
                && home.resolve("saves/Broken Accord Demo").equals(server.getWorldPath(LevelResource.ROOT).toRealPath());
    }

    private static final class Sink implements CommandSource {
        // No config "enabled" or "on" value establishes successful native initialization.
        private static final Pattern ENGINE = Pattern.compile(
                "\\b(?:jolt(?: physics)?(?: engine| backend| native)?|physics(?: engine| backend)?)"
                + "(?: status)?\\s*(?:[:=]| is )\\s*(?:jolt\\s+)?"
                + "(ready|running|initialized|operational|active|ok|failed|unavailable|error|disabled|off)\\b");
        private static final Pattern COUNT = Pattern.compile(
                "\\b(active|rigged)(?: (?:voxel )?(?:mobs?|ragdolls?|rigs?|bodies|entities))?"
                + "\\s*[:=]\\s*([0-9]{1,6})(?=$|[\\s,;|)\\]])");
        private static final Pattern PAIR = Pattern.compile(
                "\\bactive\\s*/\\s*rigged(?: (?:mobs|ragdolls))?\\s*[:=]\\s*"
                + "([0-9]{1,6})\\s*/\\s*([0-9]{1,6})(?=$|[\\s,;|)\\]])");
        private String backend, active, rigged;
        private int messages;

        @Override public boolean acceptsSuccess() { return true; }
        @Override public boolean acceptsFailure() { return false; }
        @Override public boolean shouldInformAdmins() { return false; }

        @Override public void sendSystemMessage(Component component) {
            if (++messages > 32) return;
            String message = component.getString();
            if (message.length() > 4096) return;
            String text = message.toLowerCase(Locale.ROOT).replaceAll("§[0-9a-fk-or]", "");
            var engine = ENGINE.matcher(text);
            while (engine.find()) {
                backend = merge(backend, switch (engine.group(1)) {
                    case "ready", "running", "initialized", "operational", "active", "ok" -> "ready";
                    case "failed", "unavailable", "error" -> "failed";
                    default -> "disabled";
                });
            }
            var count = COUNT.matcher(text);
            while (count.find()) {
                if (count.group(1).equals("active")) active = merge(active, count.group(2));
                else rigged = merge(rigged, count.group(2));
            }
            var both = PAIR.matcher(text);
            while (both.find()) {
                active = merge(active, both.group(1));
                rigged = merge(rigged, both.group(2));
            }
        }

        private static String merge(String old, String value) {
            return old == null || old.equals(value) ? value : "unknown";
        }

        private String summary() {
            if (messages > 32) return UNKNOWN;
            return "backend=" + value(backend) + " active=" + value(active) + " rigged=" + value(rigged);
        }

        private static String value(String field) { return field == null ? "unknown" : field; }
    }
}
