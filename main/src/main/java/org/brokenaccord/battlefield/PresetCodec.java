package org.brokenaccord.battlefield;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.brokenaccord.battlefield.BattlefieldPlan.*;

/** Versioned UTF-8 plan data only. No world path, runtime state or spawn verdicts. */
public final class PresetCodec {
    public static final int MAX_BYTES = 8192;
    private static final String HEADER = "BA-PLAN\t1";

    private PresetCodec() {}

    public static byte[] encode(BattlefieldPlan plan) {
        plan.requireValid();
        var text = new StringBuilder(HEADER).append('\n');
        text.append("plan\t").append(plan.name()).append('\t').append(plan.dimension())
                .append('\t').append(plan.sectors().size()).append('\n');
        text.append("bounds");
        appendPoint(text, plan.bounds().min());
        appendPoint(text, plan.bounds().max());
        text.append('\n');
        for (Sector sector : plan.sectors()) {
            text.append("sector\t").append(sector.name());
            appendPoint(text, sector.center());
            text.append('\t').append(sector.facing()).append('\t').append(sector.radius());
            appendGrid(text, sector.nato());
            appendGrid(text, sector.edc());
            text.append('\n');
        }
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Preset is too large.");
        return bytes;
    }

    private static void appendPoint(StringBuilder text, Point point) {
        text.append('\t').append(point.x()).append('\t').append(point.y()).append('\t').append(point.z());
    }

    private static void appendGrid(StringBuilder text, Deployment grid) {
        text.append('\t').append(grid.gap()).append('\t').append(grid.right()).append('\t').append(grid.up())
                .append('\t').append(grid.columns()).append('\t').append(grid.rows());
    }

    public static BattlefieldPlan decode(byte[] bytes) {
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Preset is too large.");
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IllegalArgumentException("Preset must be UTF-8.", invalid);
        }
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        if (!HEADER.equals(lines[0])) throw new IllegalArgumentException("Unsupported battlefield preset or version.");
        if (lines.length < 5 || !lines[lines.length - 1].isEmpty())
            throw new IllegalArgumentException("Incomplete battlefield preset.");
        String[] header = fields(lines[1], "plan", 4);
        int count = number(header[3]);
        if (count < 1 || count > BattlefieldPlan.MAX_SECTORS || lines.length != count + 4)
            throw new IllegalArgumentException("Invalid sector count or extra data.");
        String[] corners = fields(lines[2], "bounds", 7);
        Bounds bounds = new Bounds(point(corners, 1), point(corners, 4));
        var sectors = new ArrayList<Sector>(count);
        for (int i = 0; i < count; i++) {
            String[] row = fields(lines[i + 3], "sector", 17);
            sectors.add(new Sector(row[1], point(row, 2), Facing.valueOf(row[5]), number(row[6]),
                    grid(row, 7), grid(row, 12)));
        }
        var plan = new BattlefieldPlan(header[1], header[2], bounds, sectors);
        plan.requireValid();
        return plan;
    }

    private static String[] fields(String line, String tag, int size) {
        String[] values = line.split("\t", -1);
        if (values.length != size || !tag.equals(values[0]))
            throw new IllegalArgumentException("Invalid " + tag + " row.");
        return values;
    }

    private static int number(String token) {
        if (!token.matches("-?[0-9]{1,10}")) throw new IllegalArgumentException("Expected a block integer.");
        return Integer.parseInt(token);
    }

    private static Point point(String[] row, int start) {
        return new Point(number(row[start]), number(row[start + 1]), number(row[start + 2]));
    }

    private static Deployment grid(String[] row, int start) {
        return new Deployment(number(row[start]), number(row[start + 1]), number(row[start + 2]),
                number(row[start + 3]), number(row[start + 4]));
    }
}
