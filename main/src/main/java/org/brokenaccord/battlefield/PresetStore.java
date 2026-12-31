package org.brokenaccord.battlefield;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;

/**
 * Save-as snapshots in an existing private mod directory supplied by Main.
 * Never use a directory from an imported plan or a client request. Run disk
 * operations off the game threads and check the server revision on return.
 */
public final class PresetStore {
    private static final String EXTENSION = ".bap";
    private static final Pattern FILENAME = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}[.]bap");
    private final Path directory;

    public PresetStore(Path directory) throws IOException {
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) throw new IOException("Choose a private preset directory.");
        this.directory = directory.toRealPath();
    }

    private void checkDirectory() throws IOException {
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) throw new IOException("Preset directory unavailable.");
    }

    /** Publish only complete snapshots. If atomic moves are unavailable the save fails. */
    public UUID save(BattlefieldPlan plan) throws IOException {
        byte[] bytes = PresetCodec.encode(plan);
        checkDirectory();
        UUID id = UUID.randomUUID();
        Path destination = directory.resolve(id + EXTENSION);
        Path temporary = Files.createTempFile(directory, "ba-", ".tmp");
        try {
            Files.write(temporary, bytes, java.nio.file.StandardOpenOption.WRITE, NOFOLLOW_LINKS);
            Files.move(temporary, destination, ATOMIC_MOVE);
            return id;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public List<UUID> ids() throws IOException {
        checkDirectory();
        try (var entries = Files.list(directory)) {
            return entries.filter(p -> FILENAME.matcher(p.getFileName().toString()).matches())
                    .filter(p -> Files.isRegularFile(p, NOFOLLOW_LINKS))
                    .map(p -> UUID.fromString(p.getFileName().toString().substring(0, 36)))
                    .sorted().toList();
        }
    }

    /** Load a detached draft. Revalidate against the selected world before applying it. */
    public BattlefieldPlan load(UUID id) throws IOException {
        checkDirectory();
        Path file = directory.resolve(java.util.Objects.requireNonNull(id) + EXTENSION);
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) throw new IOException("Preset unavailable.");
        try (var input = Files.newInputStream(file, NOFOLLOW_LINKS)) {
            return PresetCodec.decode(input.readNBytes(PresetCodec.MAX_BYTES + 1));
        }
    }
}
