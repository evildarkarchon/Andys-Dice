package io.github.evildarkarchon.andysdice.app;

import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.FRAME;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.await;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.fromFx;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.onFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import io.github.evildarkarchon.andysdice.core.planner.RollPlan;
import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link SmokeTest#run(RollSession, java.util.function.IntConsumer)} on a unified {@link RollSession} (#87):
 * rolls {@link SmokeTest#EXPRESSION}, exits 0 once the Roll rests, and stays silent when a runtime failure turns
 * the Roll into a Lost Roll.
 */
class SmokeTestTest {

    @TempDir
    Path dataFolder;

    private Stage stage;
    private RollSession session;

    @BeforeAll
    static void startToolkit() {
        HeadlessUiTest.startToolkit();
    }

    @AfterEach
    void tearDown() throws Exception {
        try {
            if (stage != null) {
                onFx(stage::close);
            }
        } finally {
            if (session != null) {
                onFx(session::close);
            }
        }
    }

    @Test
    void runRollsTheFixedExpressionAndExitsZeroOnceAtRest() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        openSession(clock, physics, opener -> {});

        List<Integer> exits = new ArrayList<>();
        onFx(() -> SmokeTest.run(session, exits::add));
        onFx(() -> {});

        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Playing.class);
        assertThat(exits).isEmpty();

        onFx(() -> {
            double start = clock.time();
            while (session.controller().state().underWay() && clock.time() - start < 120) {
                clock.advance(FRAME);
            }
        });

        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Rested.class);
        assertThat(fromFx(() -> session.ui().resultStrip().text())).startsWith(SmokeTest.EXPRESSION + " = ");
        assertThat(exits).containsExactly(0);
    }

    @Test
    void runDoesNotOverrideExitStatusWhenRuntimeFailureAbandonsTheRoll() throws Exception {
        AtomicReference<CompletableFuture<RollPlan>> inFlight = new AtomicReference<>();
        RollController.PhysicsJobs failingPhysics = job -> {
            CompletableFuture<RollPlan> planned = new CompletableFuture<>();
            inFlight.set(planned);
            return planned;
        };

        assertRuntimeFailureNotOverridden(failingPhysics, () -> {
            assertThat(inFlight.get()).isNotNull();
            inFlight.get().completeExceptionally(new IllegalStateException("physics boom"));
        });
    }

    @Test
    void runDoesNotOverrideExitStatusWhenSynchronousPhysicsFailureLosesTheRoll() throws Exception {
        RollController.PhysicsJobs throwingPhysics = job -> {
            throw new RejectedExecutionException("physics worker closed");
        };

        assertRuntimeFailureNotOverridden(throwingPhysics, () -> {});
    }

    @Test
    void runRejectsNullArguments() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        openSession(clock, physics, opener -> {});

        assertThatNullPointerException().isThrownBy(() -> SmokeTest.run(null, status -> {}));
        assertThatNullPointerException().isThrownBy(() -> SmokeTest.run(session, null));
    }

    private void openSession(PlaybackClock clock, RollController.PhysicsJobs physics,
            Consumer<RollSession.Opener> configure) throws Exception {
        stage = fromFx(Stage::new);
        StandInTray tray = fromFx(() -> new StandInTray(clock));
        session = fromFx(() -> {
            RollSession.Opener opener = RollSession.prepare(stage, dataFolder, clock, tray, physics)
                    .adapters(a -> a.withPulses(new HandPulses())
                            .withGenerators(Generators.seededFrom(new SplittableRandom(7)))
                            .withSound(FakeSoundOutput::silent));
            configure.accept(opener);
            return opener.open();
        });
    }

    private void assertRuntimeFailureNotOverridden(RollController.PhysicsJobs physics, Runnable afterRun)
            throws Exception {
        PlaybackClock clock = new PlaybackClock();
        FailureGuard guard = new FailureGuard(null);
        List<Integer> failureQuits = new ArrayList<>();
        openSession(clock, physics,
                opener -> opener.onFailure(guard, () -> failureQuits.add(AndysDice.RUNTIME_FAILED), true));

        List<Integer> smokeExits = new ArrayList<>();
        onFx(() -> SmokeTest.run(session, smokeExits::add));
        afterRun.run();

        assertThat(await(() -> !failureQuits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        onFx(() -> {});

        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Lost.class);
        assertThat(failureQuits).containsExactly(AndysDice.RUNTIME_FAILED);
        assertThat(smokeExits).isEmpty();
    }
}
