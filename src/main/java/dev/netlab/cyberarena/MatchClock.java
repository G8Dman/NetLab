package dev.netlab.cyberarena;

/** Deterministic phase clock. Time is supplied by the caller in monotonic ticks. */
public final class MatchClock {
    public enum State { IDLE, LOBBY, PREPARATION, ATTACK, FINISHED, RESETTING, PAUSED }

    private State state = State.IDLE;
    private State pausedState;
    private long deadline;
    private long pausedRemaining;

    public State state() { return state; }

    public State activePhase() { return state == State.PAUSED ? pausedState : state; }

    public record Snapshot(State state, State pausedPhase, long remainingTicks) {}

    public Snapshot snapshot(long now) {
        return new Snapshot(state, pausedState, remainingTicks(now));
    }

    public static MatchClock restore(Snapshot snapshot, long now) {
        var clock = new MatchClock();
        clock.state = snapshot.state();
        if (clock.state == State.PAUSED) {
            if (!isTimed(snapshot.pausedPhase()) || snapshot.remainingTicks() < 0)
                throw new IllegalArgumentException("Invalid paused phase");
            clock.pausedState = snapshot.pausedPhase();
            clock.pausedRemaining = snapshot.remainingTicks();
        } else if (isTimed(clock.state)) {
            if (snapshot.remainingTicks() < 0) throw new IllegalArgumentException("Negative duration");
            clock.deadline = Math.addExact(now, snapshot.remainingTicks());
        }
        return clock;
    }

    /** Remaining ticks; timed phases clamp at zero, while untimed states return -1. */
    public long remainingTicks(long now) {
        if (state == State.PAUSED) return pausedRemaining;
        if (!isTimed(state)) return -1;
        return Math.max(0L, deadline - now);
    }

    /** Enter PREPARATION or ATTACK. Duration must be positive. */
    public void transition(State next, long now, long durationTicks) {
        if (state == State.PAUSED) throw new IllegalStateException("Resume before changing phase");
        if (!allowed(state, next)) throw new IllegalStateException("Illegal match transition: " + state + " -> " + next);
        if (!isTimed(next)) throw new IllegalArgumentException("Destination state is untimed");
        if (durationTicks <= 0) throw new IllegalArgumentException("Duration must be positive");
        deadline = Math.addExact(now, durationTicks);
        state = next;
    }

    /** Enter a legal untimed state such as LOBBY, FINISHED, RESETTING, or IDLE. */
    public void transition(State next, long now) {
        if (state == State.PAUSED) throw new IllegalStateException("Resume before changing phase");
        if (!allowed(state, next)) throw new IllegalStateException("Illegal match transition: " + state + " -> " + next);
        if (isTimed(next)) throw new IllegalArgumentException("Destination state requires a duration");
        state = next;
        deadline = now;
    }

    /** Pause a timed phase and retain its exact remaining duration. */
    public void pause(long now) {
        if (state == State.PAUSED || !isTimed(state)) throw new IllegalStateException("Current state cannot be paused");
        pausedState = state;
        pausedRemaining = Math.max(0L, deadline - now);
        state = State.PAUSED;
    }

    /** Resume the saved phase with its saved remaining duration. */
    public void resume(long now) {
        if (state != State.PAUSED) throw new IllegalStateException("Match is not paused");
        long resumedDeadline = Math.addExact(now, pausedRemaining);
        deadline = resumedDeadline;
        state = pausedState;
        pausedState = null;
        pausedRemaining = 0;
    }

    /** Advance expired timed phases; PREPARATION starts ATTACK, ATTACK ends at FINISHED. */
    public State advance(long now, long attackDurationTicks) {
        if (state == State.PREPARATION && now >= deadline) {
            if (attackDurationTicks <= 0) throw new IllegalArgumentException("Attack duration must be positive");
            deadline = Math.addExact(now, attackDurationTicks);
            state = State.ATTACK;
        } else if (state == State.ATTACK && now >= deadline) {
            state = State.FINISHED;
        }
        return state;
    }

    private static boolean isTimed(State state) {
        return state == State.PREPARATION || state == State.ATTACK;
    }

    private static boolean allowed(State from, State to) {
        return switch (from) {
            case IDLE -> to == State.LOBBY;
            case LOBBY -> to == State.PREPARATION || to == State.RESETTING;
            case PREPARATION -> to == State.ATTACK || to == State.RESETTING || to == State.FINISHED;
            case ATTACK -> to == State.FINISHED || to == State.RESETTING;
            case FINISHED -> to == State.RESETTING;
            case RESETTING -> to == State.IDLE;
            case PAUSED -> false;
        };
    }
}
