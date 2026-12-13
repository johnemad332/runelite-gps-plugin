package gps.pathfinder;

import gps.ClosedDoors;
import gps.WorldPointUtil;
import gps.transport.Transport;
import gps.transport.parser.VarCheckType;
import gps.transport.parser.VarRequirement;
import java.util.List;
import java.util.function.IntUnaryOperator;
import net.runelite.api.Constants;
import net.runelite.api.gameval.VarPlayerID;

/** Remaining time for the two independently shared teleport timers, in half-ticks (run tiles). */
public final class TravelCooldowns {
    // Each timer fits in 16 bits (6,000 units for Home, 4,000 for Minigame).
    static final TravelCooldowns EMPTY = new TravelCooldowns(0);
    private final int state;
    final int extraWaitTicks;

    private TravelCooldowns(int state) { this.state = state; extraWaitTicks = 0; }

    public TravelCooldowns(TravelCooldowns earlier, List<PathStep> path) {
        int current = state(earlier);
        int extra = 0;
        for (int i = 1; i < path.size(); i++) {
            PathStep step = path.get(i);
            Transport row = step.getTransport();
            var gate = row == null ? null : timer(row);
            int delay = Math.max(0, waitTicks(current, gate) - step.getWaitTicks());
            extra += delay;
            int units = step.getElapsedUnits();
            if (units < 0) units = row == null ? walkedUnits(path.get(i - 1), step)
                : CostUnits.fromTicks(row.getDuration() + step.getWaitTicks());
            current = arrive(current, units + CostUnits.fromTicks(delay), gate);
        }
        state = current;
        extraWaitTicks = extra;
    }

    private static int walkedUnits(PathStep from, PathStep to) {
        if (!to.isWalking() || WorldPointUtil.distanceBetween(from.getPackedPosition(), to.getPackedPosition()) != 1) return 0;
        int withDoor = 1 + CostUnits.fromTicks(ClosedDoors.COST_TICKS);
        return to.getCost() - from.getCost() == withDoor ? withDoor : 1;
    }

    static TravelCooldowns snapshot(IntUnaryOperator read, long nowMillis) {
        int home = remaining(read.applyAsInt(VarPlayerID.AIDE_TELE_TIMER), 30, nowMillis);
        int minigame = remaining(read.applyAsInt(VarPlayerID.SLUG2_REGIONUID), 20, nowMillis);
        return new TravelCooldowns(pack(CostUnits.fromTicks(home), CostUnits.fromTicks(minigame)));
    }

    public static int remainingTicks(Transport row, IntUnaryOperator read, long nowMillis) {
        VarRequirement gate = row == null ? null : timer(row);
        return gate == null ? 0 : remaining(read.applyAsInt(gate.getId()), gate.getValue(), nowMillis);
    }

    private static int remaining(int lastMinute, int minutes, long nowMillis) {
        if (lastMinute <= 0) return 0;
        long length = minutes * 60000L;
        long left = Math.min(length, lastMinute * 60000L + length - nowMillis);
        return (int) Math.max(0, (left + Constants.GAME_TICK_LENGTH - 1) / Constants.GAME_TICK_LENGTH);
    }

    public static VarRequirement timer(Transport row) {
        for (var gate : row.getVarRequirements())
            if (gate.isVarPlayer() && gate.getCheckType() == VarCheckType.COOLDOWN_MINUTES && gate.getAlternatives() == null
                && (gate.getId() == VarPlayerID.AIDE_TELE_TIMER || gate.getId() == VarPlayerID.SLUG2_REGIONUID)) return gate;
        return null;
    }

    static int state(TravelCooldowns timers) { return timers == null ? 0 : timers.state; }

    static int home(int timers) { return timers >>> 16; }

    static int minigame(int timers) { return timers & 0xffff; }

    private static int pack(int home, int minigame) { return home << 16 | minigame; }

    static int waitTicks(int timers, VarRequirement gate) {
        return gate == null ? 0 : ((gate.getId() == VarPlayerID.AIDE_TELE_TIMER ? home(timers) : minigame(timers)) + 1) / 2;
    }

    boolean ready(VarRequirement gate) { return waitTicks(state, gate) == 0; }

    static int arrive(int timers, int units, VarRequirement gate) {
        if (gate == null && timers == 0) return 0;
        int home = Math.max(0, home(timers) - units);
        int minigame = Math.max(0, minigame(timers) - units);
        if (gate != null) {
            int length = CostUnits.fromTicks(100 * gate.getValue());
            if (gate.getId() == VarPlayerID.AIDE_TELE_TIMER) home = length;
            else minigame = length;
        }
        return pack(home, minigame);
    }
}
