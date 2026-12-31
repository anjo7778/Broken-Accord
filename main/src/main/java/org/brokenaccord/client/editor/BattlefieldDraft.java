package org.brokenaccord.client.editor;

import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.brokenaccord.battlefield.BattlefieldPlan;
import org.brokenaccord.battlefield.BattlefieldPlan.*;
import org.brokenaccord.battlefield.SpawnPreview.Column;
import org.brokenaccord.client.editor.EditorGateway.*;

import static org.brokenaccord.client.editor.BattlefieldDraft.Field.*;

/** Client-thread form state. No game classes, world reads or persistence. */
final class BattlefieldDraft {
    enum Field {
        PLAN("Plan name"), NAME("Sector name"), X("X"), Y("Y"), Z("Z"), RADIUS("Radius"),
        MIN_X("Min X"), MIN_Y("Min Y"), MIN_Z("Min Z"),
        MAX_X("Max X"), MAX_Y("Max Y"), MAX_Z("Max Z"),
        GAP("Gap"), RIGHT("Right"), UP("Up"), COLUMNS("Columns"), ROWS("Rows");

        final String label;
        Field(String label) { this.label = label; }
    }

    private BattlefieldPlan plan;
    private int selected;
    private List<Issue> issues;
    // Keep incomplete numbers and inverted corners across screen resizes. Neither
    // can be represented in a plan, so navigation waits for correction or undo.
    private final EnumMap<Field, String> inputs = new EnumMap<>(Field.class);
    private String inputError = "";
    private Access access;
    private Request pending;
    private Preview preview;

    BattlefieldDraft(BattlefieldPlan plan, Access access) {
        this.access = Objects.requireNonNull(access);
        install(plan, 0);
    }

    BattlefieldPlan plan() { return plan; }
    int selected() { return selected; }
    int size() { return plan.sectors().size(); }
    Sector sector() { return plan.sectors().get(selected); }
    List<Issue> issues() { return issues; }
    String inputError() { return inputError; }
    boolean busy() { return pending != null; }
    boolean editable() { return !busy() && inputError.isEmpty(); }
    boolean valid() { return inputError.isEmpty() && issues.isEmpty(); }
    Access access() { return access; }
    Optional<Preview> preview() { return Optional.ofNullable(preview); }

    private void install(BattlefieldPlan next, int index) {
        plan = next;
        selected = next.sectors().isEmpty() ? -1 : index;
        issues = next.issues();
        preview = null;
        resetInputs();
    }

    void resetInputs() {
        inputs.clear();
        inputError = "";
    }

    void select(int index) {
        if (!editable() || index < 0 || index >= size()) return;
        selected = index;
        resetInputs();
    }

    void move(int delta) {
        int target = selected + delta;
        if (editable() && selected >= 0 && target >= 0 && target < size())
            install(plan.move(selected, target), target);
    }

    void remove() {
        if (editable() && selected >= 0)
            install(plan.remove(selected), Math.min(selected, size() - 2));
    }

    void add() {
        if (!editable() || size() >= BattlefieldPlan.MAX_SECTORS) return;
        Bounds bounds = plan.bounds();
        Point low = bounds.min(), high = bounds.max();
        Point center = new Point(mid(low.x(), high.x()), mid(low.y(), high.y()), mid(low.z(), high.z()));
        Facing facing = Facing.NORTH;
        if (selected >= 0) {
            facing = sector().facing();
            Point p = sector().center();
            // An out-of-bounds suggestion stays visible for correction. Never
            // enlarge the supplied bounds or wrap around an integer limit.
            int dx = facing == Facing.EAST ? 32 : facing == Facing.WEST ? -32 : 0;
            int dz = facing == Facing.SOUTH ? 32 : facing == Facing.NORTH ? -32 : 0;
            try {
                center = new Point(Math.addExact(p.x(), dx), p.y(), Math.addExact(p.z(), dz));
            } catch (ArithmeticException overflow) {
                center = p;
            }
        }
        int index = selected + 1;
        install(plan.insert(index, new Sector("Sector " + (size() + 1), center, facing, 6)), index);
    }

    private static int mid(int a, int b) { return (int) (((long) a + b) / 2); }

    void rotate() {
        if (!editable() || selected < 0) return;
        Sector s = sector();
        Facing[] facings = Facing.values();
        Facing next = facings[(s.facing().ordinal() + 1) % facings.length];
        install(plan.replace(selected, new Sector(s.name(), s.center(), next, s.radius(), s.nato(), s.edc())), selected);
    }

    String value(Field field, Team team) {
        if (inputs.containsKey(field)) return inputs.get(field);
        Point min = plan.bounds().min(), max = plan.bounds().max();
        Deployment grid = selected < 0 ? null : team == Team.NATO ? sector().nato() : sector().edc();
        return switch (field) {
            case PLAN -> plan.name();
            case NAME -> sector().name();
            case X -> Integer.toString(sector().center().x());
            case Y -> Integer.toString(sector().center().y());
            case Z -> Integer.toString(sector().center().z());
            case RADIUS -> Integer.toString(sector().radius());
            case MIN_X -> Integer.toString(min.x());
            case MIN_Y -> Integer.toString(min.y());
            case MIN_Z -> Integer.toString(min.z());
            case MAX_X -> Integer.toString(max.x());
            case MAX_Y -> Integer.toString(max.y());
            case MAX_Z -> Integer.toString(max.z());
            case GAP -> Integer.toString(grid.gap());
            case RIGHT -> Integer.toString(grid.right());
            case UP -> Integer.toString(grid.up());
            case COLUMNS -> Integer.toString(grid.columns());
            case ROWS -> Integer.toString(grid.rows());
        };
    }

    private int number(Field field, Team team) {
        try {
            return Integer.parseInt(value(field, team));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException(field.label + " needs a whole number within the integer range.");
        }
    }

    void edit(Field field, String text, Team team) {
        if (busy()) return;
        preview = null;
        inputs.put(field, text);
        try {
            BattlefieldPlan next = switch (field) {
                case PLAN -> new BattlefieldPlan(text, plan.dimension(), plan.bounds(), plan.sectors());
                case MIN_X, MIN_Y, MIN_Z, MAX_X, MAX_Y, MAX_Z -> {
                    Point low = new Point(number(MIN_X, team), number(MIN_Y, team), number(MIN_Z, team));
                    Point high = new Point(number(MAX_X, team), number(MAX_Y, team), number(MAX_Z, team));
                    yield new BattlefieldPlan(plan.name(), plan.dimension(), new Bounds(low, high), plan.sectors());
                }
                case NAME, X, Y, Z, RADIUS -> {
                    Sector s = sector();
                    Point center = new Point(number(X, team), number(Y, team), number(Z, team));
                    yield plan.replace(selected, new Sector(value(NAME, team), center, s.facing(),
                            number(RADIUS, team), s.nato(), s.edc()));
                }
                case GAP, RIGHT, UP, COLUMNS, ROWS -> {
                    Sector s = sector();
                    Deployment grid = new Deployment(number(GAP, team), number(RIGHT, team), number(UP, team),
                            number(COLUMNS, team), number(ROWS, team));
                    yield plan.replace(selected, new Sector(s.name(), s.center(), s.facing(), s.radius(),
                            team == Team.NATO ? grid : s.nato(), team == Team.EDC ? grid : s.edc()));
                }
            };
            install(next, selected);
        } catch (IllegalArgumentException invalid) {
            inputError = invalid.getMessage();
        }
    }

    void refresh(Access current) {
        if (!access.equals(current)) {
            preview = null;
            access = current;
        }
    }

    String blocked(Action action, Optional<UUID> preset) {
        if (busy()) return "Waiting for the server.";
        if (!access.allowed().contains(action))
            return access.reason().isBlank() ? "Unavailable on this server." : access.reason();
        if (action == Action.LOAD) {
            if (!inputError.isEmpty()) return inputError;
            return access.presets().stream().anyMatch(p -> preset.filter(p.id()::equals).isPresent())
                    ? "" : "Select an available preset.";
        }
        if (!valid()) return "Resolve the draft issues first.";
        if (action == Action.APPLY) {
            if (preview == null) return "Request a fresh server preview first.";
            for (int i = 0; i < size(); i++)
                if (!preview.reports().get(i).clear()) return "Check deployment capacity in sector " + (i + 1) + ".";
        }
        return "";
    }

    /** Only the screen's explicit confirmation path calls begin for LOAD and APPLY. */
    Request begin(Action action, Optional<UUID> preset) {
        String reason = blocked(action, preset);
        if (!reason.isEmpty()) throw new IllegalStateException(reason);
        Optional<UUID> ref = switch (action) {
            case APPLY -> Optional.of(preview.ticket());
            case LOAD -> preset;
            default -> Optional.empty();
        };
        preview = null;
        pending = new Request(action, access.revision(), plan, ref);
        return pending;
    }

    void detach() {
        pending = null;
        preview = null;
    }

    String finish(Request request, Reply reply) {
        if (pending != request || request == null) return "";
        pending = null;
        if (request.revision() != access.revision() || !access.allowed().contains(request.action()))
            return "Server state changed. Check the current plan again.";
        if (reply instanceof Notice notice) return notice.message();
        if (request.action() == Action.LOAD && reply instanceof Loaded loaded && loaded.plan() != null
                && loaded.plan().issues().isEmpty()) {
            install(loaded.plan(), 0);
            return loaded.message();
        }
        if (request.action() == Action.PREVIEW && reply instanceof Preview report && matches(report)) {
            preview = report;
            return report.message();
        }
        return "Invalid server response. Draft unchanged.";
    }

    private boolean matches(Preview report) {
        if (report.reports().size() != size()) return false;
        for (int i = 0; i < size(); i++) {
            SectorReport sector = report.reports().get(i);
            for (Team team : Team.values()) {
                Grid grid = team == Team.NATO ? sector.nato() : sector.edc();
                List<Column> columns = grid.result().columns();
                if (columns.stream().anyMatch(c -> c.status() == null)
                        || !columns.stream().map(Column::nominal).toList().equals(plan.grid(i, team))) return false;
            }
        }
        return true;
    }
}
