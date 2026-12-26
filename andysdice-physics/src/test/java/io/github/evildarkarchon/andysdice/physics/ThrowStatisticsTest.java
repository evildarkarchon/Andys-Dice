package io.github.evildarkarchon.andysdice.physics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import io.github.evildarkarchon.andysdice.core.facevalue.FaceValueGenerator;
import io.github.evildarkarchon.andysdice.core.planner.RollPlan;
import io.github.evildarkarchon.andysdice.core.planner.ThrowPlanner;
import io.github.evildarkarchon.andysdice.core.simulation.Ending;
import io.github.evildarkarchon.andysdice.core.simulation.Simulator;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

/**
 * The soak's statistics over planned Rolls (ADR-0013, ADR-0014): Attempts per Throw, time to rest, Cocked
 * Rethrows and Failed Rolls, as the planner reports them over {@link ScriptedSimulator} without starting Jolt.
 */
class ThrowStatisticsTest {

    /** Plans one Roll of {@code text} through {@code simulator}. */
    private static RollPlan plan(Simulator simulator, String text) {
        return new ThrowPlanner(simulator, Scenarios.BOX, Scenarios.FELT).plan(text,
                new FaceValueGenerator(new SplittableRandom(7)), new SplittableRandom(8));
    }

    @Test
    void eachRollsThrowCountsItsAttemptsAndTheMeanIsOverThrows() {
        ThrowStatistics stats = new ThrowStatistics();

        stats.add(plan(new ScriptedSimulator().then(2, Ending.ESCAPED), "2d6"));
        stats.add(plan(new ScriptedSimulator(), "2d6"));
        stats.add(plan(new ScriptedSimulator().then(1, Ending.TIMED_OUT).then(2, Ending.COCKED), "2d6"));

        assertThat(stats.throwCount()).isEqualTo(3);
        // 3, 1 and 4 Attempts.
        assertThat(stats.meanAttempts()).isCloseTo(8 / 3.0, within(1e-9));
        assertThat(stats.maxAttempts()).isEqualTo(4);
        assertThat(stats.cockedRethrows()).isZero();
        assertThat(stats.failedRolls()).isZero();
    }

    @Test
    void theP95TimeToRestIsTheNearestRankOverThrows() {
        ThrowStatistics stats = new ThrowStatistics();
        // Twenty Throws resting at 0.1, 0.2, ..., 2.0 s: the 95th percentile by nearest rank is the 19th, 1.9 s.
        for (int i = 1; i <= 20; i++) {
            stats.add(plan(ScriptedSimulator.restingAt(i / 10f), "1d6"));
        }

        assertThat(stats.p95RestTime()).isCloseTo(1.9f, within(1e-5f));
        assertThat(stats.meanRestTime()).isCloseTo(1.05, within(1e-5));
    }

    @Test
    void aCockedRethrowIsCountedButIsNotAThrowOfItsOwn() {
        ThrowStatistics stats = new ThrowStatistics();

        stats.add(plan(new ScriptedSimulator().thenCocked(ThrowPlanner.ATTEMPTS_PER_THROW, 1), "3d6"));

        assertThat(stats.cockedRethrows()).isEqualTo(1);
        assertThat(stats.throwCount()).isEqualTo(1);
        assertThat(stats.meanAttempts()).isEqualTo(ThrowPlanner.ATTEMPTS_PER_THROW);
    }

    @Test
    void aFailedRollIsCountedAndAddsNoThrow() {
        ThrowStatistics stats = new ThrowStatistics();

        stats.add(plan(new ScriptedSimulator().then(ThrowPlanner.ATTEMPTS_PER_THROW, Ending.ESCAPED), "2d6"));

        assertThat(stats.failedRolls()).isEqualTo(1);
        assertThat(stats.throwCount()).isZero();
    }

    @Test
    void aRerollThrowIsAThrowOfItsOwn() {
        ThrowStatistics stats = new ThrowStatistics();
        int[] drawn = {1, 4};
        int[] next = {0};
        RandomGenerator faceValues = new RandomGenerator() {
            @Override
            public int nextInt(int origin, int bound) {
                return drawn[next[0]++];
            }

            @Override
            public long nextLong() {
                throw new UnsupportedOperationException();
            }
        };

        // A d6 that shows 1 and is rerolled once: a first Throw, then one Reroll Throw.
        RollPlan roll = new ThrowPlanner(new ScriptedSimulator(), Scenarios.BOX, Scenarios.FELT).plan("1d6ro1",
                new FaceValueGenerator(faceValues), new SplittableRandom(8));
        stats.add(roll);

        assertThat(stats.throwCount()).isEqualTo(2);
    }

    @Test
    void anInvalidExpressionIsNotASoakRoll() {
        ThrowStatistics stats = new ThrowStatistics();
        RollPlan invalid = plan(new ScriptedSimulator(), "1d7");

        assertThatThrownBy(() -> stats.add(invalid)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void emptyStatisticsHaveNoThrows() {
        ThrowStatistics stats = new ThrowStatistics();

        assertThat(stats.throwCount()).isZero();
        assertThat(stats.meanAttempts()).isNaN();
        assertThat(stats.p95RestTime()).isNaN();
    }
}
