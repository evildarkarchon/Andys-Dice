package io.github.evildarkarchon.andysdice.physics;

import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.simulation.Attempt;
import io.github.evildarkarchon.andysdice.core.simulation.AttemptRequest;
import io.github.evildarkarchon.andysdice.core.simulation.DieKindBody;
import io.github.evildarkarchon.andysdice.core.simulation.Ending;
import io.github.evildarkarchon.andysdice.core.simulation.Orientation;
import io.github.evildarkarchon.andysdice.core.simulation.Recording;
import io.github.evildarkarchon.andysdice.core.simulation.Simulator;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Set;

/**
 * Compact Jolt-free scripted {@link Simulator} for the soak unit tests ({@link SoakTest} and
 * {@link ThrowStatisticsTest}): replays queued endings and comes to rest flat at a chosen time once the script
 * runs out.
 */
final class ScriptedSimulator implements Simulator {

    private record Step(Ending ending, Set<Integer> cocked) {
    }

    private final Deque<Step> script = new ArrayDeque<>();
    private final float restTime;

    /** Creates a simulator whose Attempts come to rest after one sample once the script runs out. */
    ScriptedSimulator() {
        this(1f / Recording.SAMPLE_RATE_HZ);
    }

    private ScriptedSimulator(float restTime) {
        this.restTime = restTime;
    }

    /**
     * Creates a simulator whose every Attempt reports {@code restTime} seconds from Release to rest.
     *
     * @param restTime simulated time to rest in seconds
     * @return the simulator
     */
    static ScriptedSimulator restingAt(float restTime) {
        return new ScriptedSimulator(restTime);
    }

    /**
     * Scripts the next {@code times} Attempts to end in {@code ending}.
     *
     * @param times how many Attempts in a row
     * @param ending how each ends
     * @return this simulator
     */
    ScriptedSimulator then(int times, Ending ending) {
        return add(times, ending, ending == Ending.COCKED ? Set.of(0) : Set.of());
    }

    /**
     * Scripts the next {@code times} Attempts to end cocked on the named Die indices.
     *
     * @param times how many Attempts in a row
     * @param cocked indices into each request's Dice
     * @return this simulator
     */
    ScriptedSimulator thenCocked(int times, Integer... cocked) {
        return add(times, Ending.COCKED, Set.of(cocked));
    }

    private ScriptedSimulator add(int times, Ending ending, Set<Integer> cocked) {
        for (int i = 0; i < times; i++) {
            script.add(new Step(ending, cocked));
        }
        return this;
    }

    @Override
    public Attempt simulate(AttemptRequest request) {
        Step step = script.isEmpty() ? new Step(Ending.AT_REST, Set.of()) : script.poll();
        int dice = request.dice().size();
        int samples = Math.max(2, (int) Math.ceil(restTime * Recording.SAMPLE_RATE_HZ - 1e-4) + 1);
        float[] poses = new float[samples * dice * 7];
        for (int die = 0; die < dice; die++) {
            DieKind kind = ((DieKindBody) request.dice().get(die)).kind();
            Orientation flat = Scenarios.flat(kind, 0);
            for (int s = 0; s < samples; s++) {
                int at = (s * dice + die) * 7;
                poses[at + 1] = 1f;
                poses[at + 2] = die;
                poses[at + 3] = flat.x();
                poses[at + 4] = flat.y();
                poses[at + 5] = flat.z();
                poses[at + 6] = flat.w();
            }
        }
        Recording recording = new Recording(dice, poses, restTime, List.of());
        return new Attempt(step.ending(), recording, step.cocked());
    }
}
