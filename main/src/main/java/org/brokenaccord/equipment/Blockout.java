package org.brokenaccord.equipment;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/**
 * Original proxy geometry for each visible item. Units are sixteenths of a block, relative to the
 * humanoid part pivot, with Y down and the front facing negative Z.
 */
public final class Blockout {
    public static final String RESOURCE = "/assets/brokenaccord/equipment/blockout.properties";

    public enum Part { HEAD, BODY, RIGHT_ARM, LEFT_ARM, RIGHT_LEG, LEFT_LEG }

    public enum Tint {
        PRIMARY, SECONDARY, ACCENT, MARK;

        public int rgb(Finish finish, Faction faction) {
            return switch (this) {
                case PRIMARY -> finish.primary;
                case SECONDARY -> finish.secondary;
                case ACCENT -> finish.accent;
                case MARK -> faction.markRgb;
            };
        }
    }

    public record Box(Part part, Tint tint, float x, float y, float z, float width, float height, float depth) {
        public Box {
            if (!(width > 0 && height > 0 && depth > 0)) throw new IllegalArgumentException("Box has no volume");
            if (!(x >= -16 && y >= -16 && z >= -16 && x + width <= 16 && y + height <= 16 && z + depth <= 16)) {
                throw new IllegalArgumentException("Box is outside the model envelope");
            }
        }
    }

    private Blockout() {}

    /** Reads the bundled resource on each call. Load once and keep the immutable result. */
    public static Map<String, List<Box>> load() {
        try (InputStream stream = Blockout.class.getResourceAsStream(RESOURCE)) {
            if (stream == null) throw new IllegalStateException("Missing " + RESOURCE);
            return parse(new InputStreamReader(stream, StandardCharsets.UTF_8));
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    static Map<String, List<Box>> parse(Reader reader) throws IOException {
        Properties source = new Properties();
        source.load(reader);
        Map<String, List<Box>> result = new TreeMap<>();
        for (String id : source.stringPropertyNames()) {
            List<Box> boxes = new ArrayList<>();
            for (String line : source.getProperty(id).split(";")) {
                try {
                    boxes.add(box(line.trim().split("\\s+")));
                } catch (IllegalArgumentException error) {
                    throw new IllegalArgumentException("Bad box for " + id + ": " + line.trim(), error);
                }
            }
            result.put(id, List.copyOf(boxes));
        }
        return Map.copyOf(result);
    }

    private static Box box(String[] field) {
        if (field.length != 8) throw new IllegalArgumentException("Expected part, tint and six numbers");
        float[] value = new float[6];
        for (int i = 0; i < value.length; i++) value[i] = Float.parseFloat(field[i + 2]);
        return new Box(Part.valueOf(field[0]), Tint.valueOf(field[1]),
                value[0], value[1], value[2], value[3], value[4], value[5]);
    }
}
