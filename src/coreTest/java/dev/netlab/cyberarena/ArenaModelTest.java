package dev.netlab.cyberarena;

/** Focused model checks for arena partitioning and match phase timing. */
public final class ArenaModelTest {
    private static int checks;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    private static void throwsType(Class<? extends Throwable> expected, Runnable action, String message) {
        try {
            action.run();
        } catch (Throwable error) {
            if (expected.isInstance(error)) {
                checks++;
                return;
            }
            throw new AssertionError(message + ": expected " + expected.getSimpleName() + ", got " + error, error);
        }
        throw new AssertionError(message + ": expected " + expected.getSimpleName());
    }

    public static int run() {
        checks = 0;

        var reversed = ArenaRegion.ofCorners(5, 9, 0, 4, ArenaRegion.Axis.AUTO);
        check(reversed.minX() == 0 && reversed.minZ() == 4 && reversed.maxX() == 5 && reversed.maxZ() == 9,
                "corner factory normalizes reversed corners");
        check(reversed.width() == 6 && reversed.depth() == 6 && reversed.area() == 36,
                "inclusive dimensions and area");
        check(reversed.axis() == ArenaRegion.Axis.X, "AUTO tie selects X");
        check(reversed.contains(0, 4) && reversed.contains(5, 9), "all inclusive bounds are contained");
        check(!reversed.contains(-1, 4) && !reversed.contains(6, 9) && !reversed.contains(0, 10),
                "points beyond every edge are excluded");
        check(reversed.side(2, 4) == ArenaRegion.Side.A && reversed.side(3, 4) == ArenaRegion.Side.B,
                "even X split separates adjacent edge blocks");
        check(reversed.side(0, 4) == ArenaRegion.Side.A && reversed.side(5, 9) == ArenaRegion.Side.B,
                "split assigns both outer edges");
        check(reversed.side(-1, 4) == ArenaRegion.Side.OUTSIDE, "outside point has no side");

        var odd = ArenaRegion.ofCorners(0, 0, 4, 2, ArenaRegion.Axis.AUTO);
        check(odd.axis() == ArenaRegion.Axis.X, "AUTO chooses longer X dimension");
        check(odd.side(1, 1) == ArenaRegion.Side.A && odd.side(2, 1) == ArenaRegion.Side.B
                        && odd.side(4, 1) == ArenaRegion.Side.B,
                "odd split gives extra block to B");
        var zSplit = ArenaRegion.ofCorners(0, 0, 1, 4, ArenaRegion.Axis.AUTO);
        check(zSplit.axis() == ArenaRegion.Axis.Z && zSplit.side(0, 1) == ArenaRegion.Side.A
                        && zSplit.side(0, 2) == ArenaRegion.Side.B,
                "AUTO and side selection work on Z");
        throwsType(IllegalArgumentException.class,
                () -> ArenaRegion.ofCorners(3, 0, 3, 4, ArenaRegion.Axis.X), "cannot split one-block X axis");
        throwsType(IllegalArgumentException.class,
                () -> ArenaRegion.ofCorners(0, 3, 4, 3, ArenaRegion.Axis.Z), "cannot split one-block Z axis");
        throwsType(IllegalArgumentException.class,
                () -> new ArenaRegion(2, 0, 1, 4, ArenaRegion.Axis.AUTO), "reversed direct bounds rejected");

        var clock = new MatchClock();
        check(clock.state() == MatchClock.State.IDLE && clock.remainingTicks(0) == -1, "idle state is untimed");
        throwsType(IllegalStateException.class,
                () -> clock.transition(MatchClock.State.ATTACK, 0, 20), "illegal phase transition rejected");
        clock.transition(MatchClock.State.LOBBY, 100);
        check(clock.remainingTicks(109) == -1, "lobby is untimed");
        throwsType(IllegalArgumentException.class,
                () -> clock.transition(MatchClock.State.PREPARATION, 109), "timed destination requires duration");
        clock.transition(MatchClock.State.PREPARATION, 110, 20);
        check(clock.remainingTicks(115) == 15, "preparation countdown");
        clock.pause(115);
        check(clock.state() == MatchClock.State.PAUSED && clock.remainingTicks(10_000) == 15,
                "pause freezes exact remaining ticks");
        check(clock.advance(10_000, 7) == MatchClock.State.PAUSED, "paused clock does not expire");
        throwsType(IllegalStateException.class, () -> clock.pause(10_000), "double pause rejected");
        throwsType(IllegalStateException.class,
                () -> clock.transition(MatchClock.State.ATTACK, 10_000, 10), "transition while paused rejected");
        clock.resume(10_000);
        check(clock.state() == MatchClock.State.PREPARATION && clock.remainingTicks(10_014) == 1,
                "resume restores phase and deadline");
        check(clock.advance(10_014, 7) == MatchClock.State.PREPARATION,
                "preparation remains active before deadline");
        check(clock.advance(10_015, 7) == MatchClock.State.ATTACK && clock.remainingTicks(10_015) == 7,
                "preparation expiry starts attack with its duration");
        check(clock.advance(10_021, 7) == MatchClock.State.ATTACK, "attack remains active before deadline");
        check(clock.advance(10_022, 7) == MatchClock.State.FINISHED, "attack phase expires");
        check(clock.remainingTicks(10_022) == -1, "finished state is untimed");
        clock.transition(MatchClock.State.RESETTING, 10_022);
        check(clock.remainingTicks(10_022) == -1, "resetting is untimed");
        clock.transition(MatchClock.State.IDLE, 10_023);

        var noAttackDuration = new MatchClock();
        noAttackDuration.transition(MatchClock.State.LOBBY, 1);
        noAttackDuration.transition(MatchClock.State.PREPARATION, 2, 1);
        throwsType(IllegalArgumentException.class,
                () -> noAttackDuration.advance(3, 0), "expired preparation requires positive attack duration");
        check(noAttackDuration.state() == MatchClock.State.PREPARATION,
                "invalid attack duration leaves preparation unchanged");

        var fresh = new MatchClock();
        fresh.transition(MatchClock.State.LOBBY, 0);
        throwsType(IllegalArgumentException.class,
                () -> fresh.transition(MatchClock.State.PREPARATION, 0, 0), "zero duration rejected");
        throwsType(IllegalArgumentException.class,
                () -> fresh.transition(MatchClock.State.PREPARATION, 0, -1), "negative duration rejected");
        throwsType(IllegalArgumentException.class,
                () -> fresh.transition(MatchClock.State.RESETTING, 0, 1), "untimed state rejects duration");
        throwsType(IllegalStateException.class, () -> fresh.resume(0), "resume outside pause rejected");
        throwsType(IllegalStateException.class, () -> fresh.pause(0), "pause outside timed phase rejected");
        throwsType(ArithmeticException.class,
                () -> fresh.transition(MatchClock.State.PREPARATION, Long.MAX_VALUE, 1), "deadline overflow rejected");
        fresh.transition(MatchClock.State.PREPARATION, 100, 1200);
        var afterRestart = MatchClock.restore(fresh.snapshot(800), 10);
        check(afterRestart.remainingTicks(10) == 500, "restart preserves remaining preparation time");
        afterRestart.pause(110);
        var pausedRestart = MatchClock.restore(afterRestart.snapshot(900), 0);
        check(pausedRestart.state() == MatchClock.State.PAUSED && pausedRestart.activePhase() == MatchClock.State.PREPARATION,
                "restarting a paused preparation retains the dividing wall phase");
        pausedRestart.resume(40);
        check(pausedRestart.advance(440, 300) == MatchClock.State.ATTACK, "restored pause resumes at correct deadline");
        return checks;
    }

    public static void main(String[] args) {
        System.out.println("ArenaModelTest: " + run() + " checks passed");
    }
}
