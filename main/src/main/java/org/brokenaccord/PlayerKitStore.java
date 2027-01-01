package org.brokenaccord;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;
import net.neoforged.fml.loading.FMLPaths;
import org.brokenaccord.BattleMenu.Role;
import org.brokenaccord.PlayerKit.Selection;

/** Installation preferences shared by the physical client and its private integrated server. */
public final class PlayerKitStore {
    private static final class Holder {
        static final PlayerKitStore LOCAL = new PlayerKitStore(
                FMLPaths.CONFIGDIR.get().resolve("brokenaccord-player-weapons.properties"));
    }
    public static PlayerKitStore local() { return Holder.LOCAL; }

    private final Path file;
    private volatile Selection saved;
    private boolean unreadable;

    PlayerKitStore(Path file) {
        this.file = file;
        saved = read();
    }

    public Selection snapshot() { return saved; }

    private static PlayerKit parse(String id) {
        if (id == null || "BOW".equals(id)) return null;
        try { return PlayerKit.valueOf(id); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    private Selection read() {
        Properties fields = new Properties();
        if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            try {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 4096)
                    throw new IOException("Not a small preferences file");
                try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                    fields.load(input);
                }
            } catch (IOException | SecurityException | IllegalArgumentException error) {
                unreadable = true;
                System.getLogger("brokenaccord").log(System.Logger.Level.WARNING, "Could not read player weapons, leaving the file untouched", error);
                return new Selection(null, null);
            }
        }
        return new Selection(parse(fields.getProperty("NATO")), parse(fields.getProperty("EDC")));
    }

    /** A failed write leaves both the committed snapshot and previous file in place. */
    public synchronized boolean save(Role role, PlayerKit kit) {
        if (unreadable || kit == null || !PlayerKit.choices(role, true).contains(kit)) return false;
        Selection next = role == Role.NATO ? new Selection(kit, saved.edc()) : new Selection(saved.nato(), kit);
        Properties fields = new Properties();
        fields.setProperty("NATO", next.nato().name());
        fields.setProperty("EDC", next.edc().name());
        try {
            Files.createDirectories(file.getParent());
            if (Files.isSymbolicLink(file)) return false;
            Path pending = Files.createTempFile(file.getParent(), "ba-weapons-", ".tmp");
            try {
                try (var out = Files.newOutputStream(pending)) {
                    fields.store(out, "Broken Accord player weapons");
                }
                Files.move(pending, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | SecurityException error) {
                try { Files.deleteIfExists(pending); }
                catch (IOException | SecurityException cleanup) { error.addSuppressed(cleanup); }
                throw error;
            }
            saved = next;
            return true;
        } catch (IOException | SecurityException error) {
            System.getLogger("brokenaccord").log(System.Logger.Level.WARNING, "Could not save player weapons", error);
            return false;
        }
    }
}
