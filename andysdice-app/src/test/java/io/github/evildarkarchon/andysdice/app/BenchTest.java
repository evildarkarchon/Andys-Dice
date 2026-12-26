package io.github.evildarkarchon.andysdice.app;

import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.FRAME;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.await;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.fromFx;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.onFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import io.github.evildarkarchon.andysdice.core.expression.ParseResult;
import io.github.evildarkarchon.andysdice.core.expression.RollExpressionParser;
import io.github.evildarkarchon.andysdice.core.planner.RollPlan;
import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.core.simulation.Ending;
import io.github.evildarkarchon.andysdice.render.GlDriver;
import io.github.evildarkarchon.andysdice.render.GpuBench;
import io.github.evildarkarchon.andysdice.render.Look;
import io.github.evildarkarchon.andysdice.render.QualityPreset;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Headless tests for {@link Bench#run} (ADR-0011, ADR-0014): constants, eager argument validation, Enter-to-first-motion
 * timing, warm-Roll medians, budget verdicts, quiet-window restarts, Failed Roll, timeout, off-FX GPU bench, and silent
 * abort on Lost Roll / session abandonment — all driven strictly through {@link Bench#run} with zero sleeps.
 */
class BenchTest {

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
                Stage toClose = stage;
                stage = null;
                onFx(toClose::close);
            }
        } finally {
            if (session != null) {
                RollSession toClose = session;
                session = null;
                onFx(toClose::close);
            }
        }
    }

    @Test
    void constantsMatchAdr0014AndKeepExitStatusesDistinct() {
        assertThat(Bench.FLAG).isEqualTo("--bench").isNotEqualTo(SmokeTest.FLAG);
        assertThat(Bench.EXPRESSION).isEqualTo("20d20rr<=10");
        assertThat(RollExpressionParser.parse(Bench.EXPRESSION)).isInstanceOf(ParseResult.Valid.class);
        assertThat(Bench.FIRST_MOTION_BUDGET).isEqualTo(Duration.ofMillis(150));
        assertThat(Bench.LAUNCH_BUDGET).isEqualTo(Duration.ofSeconds(3));
        assertThat(Bench.ROLLS).isEqualTo(11);
        assertThat(Bench.MISSED).isEqualTo(5)
                .isNotZero()
                .isNotEqualTo(AndysDice.STARTUP_FAILED)
                .isNotEqualTo(AndysDice.RUNTIME_FAILED)
                .isNotEqualTo(SmokeTest.FAILED)
                .isNotEqualTo(AlreadyRunning.EXIT_STATUS)
                .isNotEqualTo(Bench.FAILED);
        assertThat(Bench.FAILED).isEqualTo(6)
                .isNotZero()
                .isNotEqualTo(AndysDice.STARTUP_FAILED)
                .isNotEqualTo(AndysDice.RUNTIME_FAILED)
                .isNotEqualTo(SmokeTest.FAILED)
                .isNotEqualTo(AlreadyRunning.EXIT_STATUS);
    }

    @Test
    void runRejectsNullArgumentsAndFewerThanTwoRollsEagerly() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        FakeBenchTray tray = openSession(clock, new HeldPhysics(new ScriptedSimulator()), opener -> {});
        PrintStream out = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        Duration launch = Duration.ofSeconds(1);

        // Four-argument production entry point.
        assertThatNullPointerException().isThrownBy(() -> Bench.run(null, tray, launch, status -> {}));
        assertThatNullPointerException().isThrownBy(() -> Bench.run(session, null, launch, status -> {}));
        assertThatNullPointerException().isThrownBy(() -> Bench.run(session, tray, null, status -> {}));
        assertThatNullPointerException().isThrownBy(() -> Bench.run(session, tray, launch, null));

        // Seven-argument test overload.
        assertThatNullPointerException().isThrownBy(() -> Bench.run(null, tray, launch, out, 2, timers, status -> {}));
        assertThatNullPointerException().isThrownBy(
                () -> Bench.run(session, null, launch, out, 2, timers, status -> {}));
        assertThatNullPointerException().isThrownBy(
                () -> Bench.run(session, tray, null, out, 2, timers, status -> {}));
        assertThatNullPointerException().isThrownBy(
                () -> Bench.run(session, tray, launch, null, 2, timers, status -> {}));
        assertThatNullPointerException().isThrownBy(
                () -> Bench.run(session, tray, launch, out, 2, null, status -> {}));
        assertThatNullPointerException().isThrownBy(
                () -> Bench.run(session, tray, launch, out, 2, timers, null));

        assertThatIllegalArgumentException().isThrownBy(
                () -> Bench.run(session, tray, launch, out, 1, timers, status -> {}));
        assertThatIllegalArgumentException().isThrownBy(
                () -> Bench.run(session, tray, launch, out, 0, timers, status -> {}));
        assertThatIllegalArgumentException().isThrownBy(
                () -> Bench.run(session, tray, launch, out, -3, timers, status -> {}));
        assertThat(timers.activeTasks()).isEmpty();
    }

    @Test
    void runsAllElevenRollsPrintsReportOffloadsGpuBenchAndExitsZeroWhenBudgetsMet() throws Exception {
        long[] rollMillis = {400, 120, 80, 140, 90, 110, 130, 100, 150, 70, 160};
        RunResult result = runFullBench(Duration.ofMillis(2400), rollMillis, 0.45);

        assertThat(result.exits()).containsExactly(0);
        assertThat(result.tray().gpuBenchCalls()).isEqualTo(1);
        assertThat(result.tray().gpuBenchOnFx()).isFalse();
        assertThat(result.tray().gpuBenchThread()).isEqualTo("andysdice-bench");
        assertThat(result.tray().frameCallbackAtGpuBench()).isNull();
        assertThat(result.tray().frameCallback()).isNull();
        assertThat(result.tray().shows()).isEqualTo(Bench.ROLLS);
        assertThat(result.timers().activeTasks()).isEmpty();
        assertThat(fromFx(() -> session.ui().expressionBox().getText())).isEqualTo(Bench.EXPRESSION);

        String expected = expectedReport(Duration.ofMillis(2400), "met", 115, 10, "met", 400, 160,
                "[400, 120, 80, 140, 90, 110, 130, 100, 150, 70, 160]", gpuReport(0.45), "met");
        assertThat(result.printed()).isEqualTo(expected);
    }

    @Test
    void computesOddAndEvenWarmMediansExcludingColdRollAndChecksBudgetBoundary() throws Exception {
        // Odd warm count (3): warm = [140, 150, 200] -> median 150 ms (exact budget boundary: met).
        RunResult oddMet = runFullBench(Duration.ofMillis(1000), new long[] {300, 140, 150, 200}, 0.40);
        assertThat(oddMet.exits()).containsExactly(0);
        assertThat(oddMet.printed())
                .contains("Enter to first motion, 20d20rr<=10: median 150 ms of 3 warm Rolls (budget 150 ms: met)")
                .contains("  cold 300 ms, slowest 200 ms; every Roll: [300, 140, 150, 200]")
                .contains("Bench: met");

        // Even warm count (4): warm = [90, 200, 100, 110] -> median 105 ms, slowest 200 ms.
        tearDown();
        RunResult evenMet = runFullBench(Duration.ofMillis(1000), new long[] {400, 90, 200, 100, 110}, 0.40);
        assertThat(evenMet.exits()).containsExactly(0);
        assertThat(evenMet.printed())
                .contains("Enter to first motion, 20d20rr<=10: median 105 ms of 4 warm Rolls (budget 150 ms: met)")
                .contains("  cold 400 ms, slowest 200 ms; every Roll: [400, 90, 200, 100, 110]")
                .contains("Bench: met");

        // 1 ms past budget: warm = [151, 160, 90] -> median 151 ms -> MISSED (exit 5).
        tearDown();
        RunResult missed = runFullBench(Duration.ofMillis(1000), new long[] {100, 151, 160, 90}, 0.40);
        assertThat(missed.exits()).containsExactly(Bench.MISSED);
        assertThat(missed.printed())
                .contains("Enter to first motion, 20d20rr<=10: median 151 ms of 3 warm Rolls (budget 150 ms: MISSED)")
                .contains("Bench: MISSED");
    }

    @Test
    void exitsMissedWhenGpuBudgetIsMissed() throws Exception {
        RunResult result = runFullBench(Duration.ofMillis(2000), new long[] {250, 80, 90, 100}, 0.51);

        assertThat(result.exits()).containsExactly(Bench.MISSED);
        assertThat(result.printed())
                .contains("Enter to first motion, 20d20rr<=10: median 90 ms of 3 warm Rolls (budget 150 ms: met)")
                .contains("Medium 0.510 ms", "(budget 0.50 ms: MISSED)")
                .contains("Bench: MISSED");
    }

    @Test
    void launchToWindowOverBudgetPrintsMissedWithoutFailingTheBenchGate() throws Exception {
        RunResult result = runFullBench(Duration.ofMillis(5000), new long[] {300, 80, 90, 100}, 0.45);

        assertThat(result.exits()).containsExactly(0);
        assertThat(result.printed())
                .contains("Launch to window: 5000 ms (budget 3000 ms: MISSED; not a bench gate)")
                .contains("Bench: met");
    }

    @Test
    void ignoresStrayFramesDuringPreSimulationAndFiresEnterSynchronouslyWhenQuietWindowEnds() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(true);
        FakeBenchTray tray = openSession(clock, physics, opener -> {});

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> exits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 2, timers, exits::add));

        // Quiet window completes -> Enter fires synchronously (no extra Platform.runLater hop).
        onFx(() -> {
            timers.fireOnlyActive(Duration.ofMillis(300));
            assertThat(session.controller().state().status()).isInstanceOf(RollStatus.PreSimulating.class);
            assertThat(tray.frameCallback()).isNotNull();
            // Stray frame presented while still PreSimulating must be ignored.
            timers.advanceMillis(50);
            tray.presentFrame();
            assertThat(tray.frameCallback()).isNotNull();
            assertThat(timers.activeTasks()).singleElement().extracting(FakeTimers.ScheduledTask::delay)
                    .isEqualTo(Duration.ofSeconds(60));
        });

        // Finish pre-simulation -> Playing arrives -> first real frame at 130 ms total records 130 ms.
        onFx(physics::finish);
        onFx(() -> {});
        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Playing.class);
        onFx(() -> {
            timers.advanceMillis(80);
            tray.presentFrame();
            assertThat(tray.frameCallback()).isNull();
        });
        playToRest(clock);

        // Second Roll (warm): 90 ms.
        physics.setHolding(false);
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
        onFx(() -> {});
        onFx(() -> {
            timers.advanceMillis(90);
            tray.presentFrame();
        });
        playToRest(clock);
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));

        assertThat(await(() -> !exits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        assertThat(exits).containsExactly(0);
        assertThat(bytes.toString(StandardCharsets.UTF_8))
                .contains("cold 130 ms, slowest 90 ms; every Roll: [130, 90]")
                .contains("Bench: met");
    }

    @Test
    void midWindowCameraStirRestartsQuietWindowBeforeRollAndBeforeGpuBench() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics, opener -> {});

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> exits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 2, timers, exits::add));

        // Camera stirs and settles again inside the initial quiet window.
        onFx(() -> {
            tray.setMoving(true, clock);
            tray.setMoving(false, clock);
            timers.fireOnlyActive(Duration.ofMillis(300));
            // Must NOT start Roll 1; must restart a fresh quiet window instead.
            assertThat(session.controller().state().status()).isInstanceOf(RollStatus.Ready.class);
            assertThat(tray.frameCallback()).isNull();
            assertThat(timers.activeTasks()).singleElement().extracting(FakeTimers.ScheduledTask::delay)
                    .isEqualTo(Duration.ofMillis(300));
        });

        // Clean quiet window starts Roll 1.
        completeTwoRolls(clock, tray, timers, 200, 90);

        // Stir camera during the quiet window before gpuBench().
        onFx(() -> {
            tray.setMoving(true, clock);
            tray.setMoving(false, clock);
            timers.fireOnlyActive(Duration.ofMillis(300));
            assertThat(tray.gpuBenchCalls()).isZero();
            assertThat(timers.activeTasks()).singleElement().extracting(FakeTimers.ScheduledTask::delay)
                    .isEqualTo(Duration.ofMillis(300));
        });

        // Clean quiet window launches gpuBench().
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
        assertThat(await(() -> !exits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        assertThat(exits).containsExactly(0);
        assertThat(tray.gpuBenchCalls()).isEqualTo(1);
    }

    @Test
    void quietWindowEndingUnsettledWaitsForNextSettleThenFreshQuietWindow() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics, opener -> {});

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> exits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 2, timers, exits::add));

        // Unsettled when the first quiet window expires: no Roll and no new quiet window until settled again.
        onFx(() -> {
            tray.setMoving(true, clock);
            timers.fireOnlyActive(Duration.ofMillis(300));
            assertThat(session.controller().state().status()).isInstanceOf(RollStatus.Ready.class);
            assertThat(timers.activeTasks()).isEmpty();
        });

        // Settle now -> starts a fresh quiet window without firing Enter yet.
        onFx(() -> {
            tray.setMoving(false, clock);
            assertThat(session.controller().state().status()).isInstanceOf(RollStatus.Ready.class);
            assertThat(timers.activeTasks()).singleElement().extracting(FakeTimers.ScheduledTask::delay)
                    .isEqualTo(Duration.ofMillis(300));
        });

        completeTwoRolls(clock, tray, timers, 200, 90);
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
        assertThat(await(() -> !exits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        assertThat(exits).containsExactly(0);
    }

    @Test
    void startingBenchWhileUnsettledWaitsForSettlePlusQuietWindowBeforeFirstRoll() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics, opener -> {});

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> exits = new ArrayList<>();

        onFx(() -> {
            tray.setMoving(true, clock);
            Bench.run(session, tray, Duration.ofMillis(1000), out, 2, timers, exits::add);
            assertThat(timers.activeTasks()).isEmpty();
            assertThat(session.controller().state().status()).isInstanceOf(RollStatus.Ready.class);
        });

        onFx(() -> {
            tray.setMoving(false, clock);
            assertThat(session.controller().state().status()).isInstanceOf(RollStatus.Ready.class);
            assertThat(timers.activeTasks()).singleElement().extracting(FakeTimers.ScheduledTask::delay)
                    .isEqualTo(Duration.ofMillis(300));
        });

        completeTwoRolls(clock, tray, timers, 200, 90);
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
        assertThat(await(() -> !exits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        assertThat(exits).containsExactly(0);
    }

    @Test
    void failedRollCancelsTimeoutClearsCallbackPrintsCauseSkipsGpuBenchAndExitsFailed() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        ScriptedSimulator simulator = new ScriptedSimulator();
        simulator.then(24, Ending.TIMED_OUT);
        HeldPhysics physics = new HeldPhysics(simulator);
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics, opener -> {});

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> exits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 3, timers, exits::add));
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
        // Let RollPlan.Failed arrive on FX thread.
        onFx(() -> {});

        assertThat(exits).containsExactly(Bench.FAILED);
        assertThat(timers.activeTasks()).isEmpty();
        assertThat(tray.frameCallback()).isNull();
        assertThat(tray.shows()).isZero();
        assertThat(tray.gpuBenchCalls()).isZero();
        assertThat(bytes.toString(StandardCharsets.UTF_8))
                .startsWith("Bench couldn't finish: ")
                .contains("the Roll of 20d20rr<=10 failed:");
    }

    @Test
    void rollTimeoutClearsCallbackPrintsCauseSkipsRemainingRollsAndGpuBenchAndExitsFailed() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics, opener -> {});

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> exits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 3, timers, exits::add));
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
        // Roll 1 is Playing, but no frame is ever presented before the 60 s timeout fires.
        onFx(() -> {});
        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Playing.class);

        onFx(() -> timers.fireOnlyActive(Duration.ofSeconds(60)));

        assertThat(exits).containsExactly(Bench.FAILED);
        assertThat(timers.activeTasks()).isEmpty();
        assertThat(tray.frameCallback()).isNull();
        assertThat(tray.shows()).isEqualTo(1);
        assertThat(tray.gpuBenchCalls()).isZero();
        assertThat(bytes.toString(StandardCharsets.UTF_8))
                .startsWith("Bench couldn't finish: ")
                .contains("TimeoutException");
    }

    @Test
    void gpuBenchExceptionOnHealthySessionPrintsCauseAndExitsFailed() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics, opener -> {});
        tray.setGpuBench(() -> {
            throw new IllegalStateException("GPU query failed");
        });

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> exits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 2, timers, exits::add));
        completeTwoRolls(clock, tray, timers, 200, 90);
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));

        assertThat(await(() -> !exits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        assertThat(exits).containsExactly(Bench.FAILED);
        assertThat(timers.activeTasks()).isEmpty();
        assertThat(tray.frameCallback()).isNull();
        assertThat(tray.gpuBenchCalls()).isEqualTo(1);
        assertThat(bytes.toString(StandardCharsets.UTF_8))
                .contains("Bench couldn't finish: java.lang.IllegalStateException: GPU query failed");
    }

    @Test
    void abortsSilentlyOnEntryWhenSessionAlreadyFailedOrRollAlreadyLost() throws Exception {
        // Case 1: session.ui().failed() is already true before Bench.run.
        PlaybackClock clock = new PlaybackClock();
        FailureGuard guard = new FailureGuard(null);
        List<Integer> failureQuits = new ArrayList<>();
        FakeBenchTray tray = openSession(clock, new HeldPhysics(new ScriptedSimulator()),
                opener -> opener.onFailure(guard, () -> failureQuits.add(AndysDice.RUNTIME_FAILED), true));
        guard.report(FailureGuard.RENDER_THREAD, new IllegalStateException("already dead"));
        assertThat(await(() -> !failureQuits.isEmpty(), Duration.ofSeconds(10))).isTrue();

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> benchExits = new ArrayList<>();
        onFx(() -> {
            tray.onFramePresented(() -> {});
            Bench.run(session, tray, Duration.ofMillis(1000), out, 2, timers, benchExits::add);
        });
        assertThat(timers.activeTasks()).isEmpty();
        assertThat(tray.frameCallback()).isNull();
        assertThat(tray.gpuBenchCalls()).isZero();
        assertThat(bytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(benchExits).isEmpty();

        // Case 2: controller status is already RollStatus.Lost before Bench.run (even without FailurePanel).
        tearDown();
        PlaybackClock clock2 = new PlaybackClock();
        HeldPhysics physics2 = new HeldPhysics(new ScriptedSimulator());
        physics2.setHolding(true);
        FakeBenchTray tray2 = openSession(clock2, physics2, opener -> {});
        onFx(() -> {
            session.controller().roll(RollExpressions.valid("1d20"));
            session.controller().abandon();
        });
        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Lost.class);

        ByteArrayOutputStream bytes2 = new ByteArrayOutputStream();
        PrintStream out2 = new PrintStream(bytes2, true, StandardCharsets.UTF_8);
        FakeTimers timers2 = new FakeTimers();
        List<Integer> benchExits2 = new ArrayList<>();
        onFx(() -> {
            tray2.onFramePresented(() -> {});
            Bench.run(session, tray2, Duration.ofMillis(1000), out2, 2, timers2, benchExits2::add);
        });
        assertThat(timers2.activeTasks()).isEmpty();
        assertThat(tray2.frameCallback()).isNull();
        assertThat(tray2.gpuBenchCalls()).isZero();
        assertThat(bytes2.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(benchExits2).isEmpty();
    }

    @Test
    void abortsSilentlyAndCancelsTimeoutOnAsyncPhysicsCrashDuringPreSimulation() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        FailureGuard guard = new FailureGuard(null);
        List<Integer> failureQuits = new ArrayList<>();
        AtomicReference<CompletableFuture<RollPlan>> inFlight = new AtomicReference<>();
        RollController.PhysicsJobs failingPhysics = job -> {
            CompletableFuture<RollPlan> planned = new CompletableFuture<>();
            inFlight.set(planned);
            return planned;
        };
        FakeBenchTray tray = openSession(clock, failingPhysics,
                opener -> opener.onFailure(guard, () -> failureQuits.add(AndysDice.RUNTIME_FAILED), true));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> benchExits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 3, timers, benchExits::add));
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
        assertThat(inFlight.get()).isNotNull();

        inFlight.get().completeExceptionally(new IllegalStateException("physics worker crashed"));
        assertThat(await(() -> !failureQuits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        onFx(() -> {});

        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Lost.class);
        assertThat(timers.activeTasks()).isEmpty();
        assertThat(tray.frameCallback()).isNull();
        assertThat(tray.gpuBenchCalls()).isZero();
        assertThat(bytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(failureQuits).containsExactly(AndysDice.RUNTIME_FAILED);
        assertThat(benchExits).isEmpty();
    }

    @Test
    void abortsSilentlyAndCancelsTimeoutOnSynchronousPhysicsThrowDuringPreSimulation() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        FailureGuard guard = new FailureGuard(null);
        List<Integer> failureQuits = new ArrayList<>();
        RollController.PhysicsJobs throwingPhysics = job -> {
            throw new RejectedExecutionException("physics worker closed");
        };
        FakeBenchTray tray = openSession(clock, throwingPhysics,
                opener -> opener.onFailure(guard, () -> failureQuits.add(AndysDice.RUNTIME_FAILED), true));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> benchExits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 3, timers, benchExits::add));
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));

        assertThat(await(() -> !failureQuits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        onFx(() -> {});

        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Lost.class);
        assertThat(timers.activeTasks()).isEmpty();
        assertThat(tray.frameCallback()).isNull();
        assertThat(tray.gpuBenchCalls()).isZero();
        assertThat(bytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(failureQuits).containsExactly(AndysDice.RUNTIME_FAILED);
        assertThat(benchExits).isEmpty();
    }

    @Test
    void abortsSilentlyOnRuntimeFailureWhilePlayingBeforeFirstFrame() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        FailureGuard guard = new FailureGuard(null);
        List<Integer> failureQuits = new ArrayList<>();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics,
                opener -> opener.onFailure(guard, () -> failureQuits.add(AndysDice.RUNTIME_FAILED), true));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> benchExits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 3, timers, benchExits::add));
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
        onFx(() -> {});
        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Playing.class);
        assertThat(tray.frameCallback()).isNotNull();

        guard.report(FailureGuard.RENDER_THREAD, new IllegalStateException("GL context lost before first frame"));
        assertThat(await(() -> !failureQuits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        onFx(() -> {});

        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Lost.class);
        assertThat(timers.activeTasks()).isEmpty();
        assertThat(tray.frameCallback()).isNull();
        assertThat(tray.gpuBenchCalls()).isZero();
        assertThat(bytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(failureQuits).containsExactly(AndysDice.RUNTIME_FAILED);
        assertThat(benchExits).isEmpty();
    }

    @Test
    void abortsSilentlyOnRuntimeFailureWhilePlayingAfterFirstFrameInsteadOfTreatingLostAsSettled() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        FailureGuard guard = new FailureGuard(null);
        List<Integer> failureQuits = new ArrayList<>();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics,
                opener -> opener.onFailure(guard, () -> failureQuits.add(AndysDice.RUNTIME_FAILED), true));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> benchExits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 3, timers, benchExits::add));
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
        onFx(() -> {});
        onFx(() -> {
            timers.advanceMillis(100);
            tray.presentFrame();
        });
        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Playing.class);
        assertThat(timers.activeTasks()).isEmpty();

        // Runtime failure during playback turns the Roll into Lost with settled=true: must abort, NOT start Roll 2.
        guard.report(FailureGuard.RENDER_THREAD, new IllegalStateException("GL context lost during playback"));
        assertThat(await(() -> !failureQuits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        onFx(() -> {});

        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Lost.class);
        assertThat(timers.activeTasks()).isEmpty();
        assertThat(tray.frameCallback()).isNull();
        assertThat(tray.shows()).isEqualTo(1);
        assertThat(tray.gpuBenchCalls()).isZero();
        assertThat(bytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(failureQuits).containsExactly(AndysDice.RUNTIME_FAILED);
        assertThat(benchExits).isEmpty();
    }

    @Test
    void abortsSilentlyOnRuntimeFailureDuringQuietWindowBetweenRollsAndBeforeGpuBench() throws Exception {
        // Case 1: failure during quiet window between Roll 1 and Roll 2.
        PlaybackClock clock = new PlaybackClock();
        FailureGuard guard = new FailureGuard(null);
        List<Integer> failureQuits = new ArrayList<>();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics,
                opener -> opener.onFailure(guard, () -> failureQuits.add(AndysDice.RUNTIME_FAILED), true));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> benchExits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 2, timers, benchExits::add));
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
        onFx(() -> {});
        onFx(() -> {
            timers.advanceMillis(100);
            tray.presentFrame();
        });
        playToRest(clock);

        guard.report(FailureGuard.RENDER_THREAD, new IllegalStateException("GL context lost between Rolls"));
        assertThat(await(() -> !failureQuits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));

        assertThat(timers.activeTasks()).isEmpty();
        assertThat(tray.frameCallback()).isNull();
        assertThat(tray.shows()).isEqualTo(1);
        assertThat(tray.gpuBenchCalls()).isZero();
        assertThat(bytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(failureQuits).containsExactly(AndysDice.RUNTIME_FAILED);
        assertThat(benchExits).isEmpty();

        // Case 2: failure during quiet window after final Roll before gpuBench().
        tearDown();
        PlaybackClock clock2 = new PlaybackClock();
        FailureGuard guard2 = new FailureGuard(null);
        List<Integer> failureQuits2 = new ArrayList<>();
        HeldPhysics physics2 = new HeldPhysics(new ScriptedSimulator());
        physics2.setHolding(false);
        FakeBenchTray tray2 = openSession(clock2, physics2,
                opener -> opener.onFailure(guard2, () -> failureQuits2.add(AndysDice.RUNTIME_FAILED), true));

        ByteArrayOutputStream bytes2 = new ByteArrayOutputStream();
        PrintStream out2 = new PrintStream(bytes2, true, StandardCharsets.UTF_8);
        FakeTimers timers2 = new FakeTimers();
        List<Integer> benchExits2 = new ArrayList<>();

        onFx(() -> Bench.run(session, tray2, Duration.ofMillis(1000), out2, 2, timers2, benchExits2::add));
        completeTwoRolls(clock2, tray2, timers2, 200, 90);

        guard2.report(FailureGuard.RENDER_THREAD, new IllegalStateException("GL context lost before GPU bench"));
        assertThat(await(() -> !failureQuits2.isEmpty(), Duration.ofSeconds(10))).isTrue();
        onFx(() -> timers2.fireOnlyActive(Duration.ofMillis(300)));

        assertThat(timers2.activeTasks()).isEmpty();
        assertThat(tray2.frameCallback()).isNull();
        assertThat(tray2.gpuBenchCalls()).isZero();
        assertThat(bytes2.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(failureQuits2).containsExactly(AndysDice.RUNTIME_FAILED);
        assertThat(benchExits2).isEmpty();
    }

    @Test
    void abortsSilentlyOnDirectControllerAbandonBeforeFirstRollAndBetweenRolls() throws Exception {
        // Case 1: direct controller.abandon() before Roll 1 (no FailurePanel, ui.failed() is still false).
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics, opener -> {});

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> benchExits = new ArrayList<>();

        onFx(() -> {
            session.controller().abandon();
            Bench.run(session, tray, Duration.ofMillis(1000), out, 2, timers, benchExits::add);
        });
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));

        assertThat(timers.activeTasks()).isEmpty();
        assertThat(tray.frameCallback()).isNull();
        assertThat(tray.shows()).isZero();
        assertThat(tray.gpuBenchCalls()).isZero();
        assertThat(bytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(benchExits).isEmpty();

        // Case 2: direct controller.abandon() between Roll 1 and Roll 2.
        tearDown();
        PlaybackClock clock2 = new PlaybackClock();
        HeldPhysics physics2 = new HeldPhysics(new ScriptedSimulator());
        physics2.setHolding(false);
        FakeBenchTray tray2 = openSession(clock2, physics2, opener -> {});

        ByteArrayOutputStream bytes2 = new ByteArrayOutputStream();
        PrintStream out2 = new PrintStream(bytes2, true, StandardCharsets.UTF_8);
        FakeTimers timers2 = new FakeTimers();
        List<Integer> benchExits2 = new ArrayList<>();

        onFx(() -> Bench.run(session, tray2, Duration.ofMillis(1000), out2, 2, timers2, benchExits2::add));
        onFx(() -> timers2.fireOnlyActive(Duration.ofMillis(300)));
        onFx(() -> {});
        onFx(() -> {
            timers2.advanceMillis(100);
            tray2.presentFrame();
        });
        playToRest(clock2);

        onFx(() -> {
            session.controller().abandon();
            timers2.fireOnlyActive(Duration.ofMillis(300));
        });

        assertThat(timers2.activeTasks()).isEmpty();
        assertThat(tray2.frameCallback()).isNull();
        assertThat(tray2.shows()).isEqualTo(1);
        assertThat(tray2.gpuBenchCalls()).isZero();
        assertThat(bytes2.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(benchExits2).isEmpty();
    }

    @Test
    void abortsSilentlyOnRuntimeFailureDuringGpuBenchWhetherGpuBenchThrowsOrReturns() throws Exception {
        assertRuntimeFailureDuringGpuBenchStaysSilent(true);
        tearDown();
        assertRuntimeFailureDuringGpuBenchStaysSilent(false);
    }

    private void assertRuntimeFailureDuringGpuBenchStaysSilent(boolean throwFromGpuBench) throws Exception {
        PlaybackClock clock = new PlaybackClock();
        FailureGuard guard = new FailureGuard(null);
        List<Integer> failureQuits = new ArrayList<>();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics,
                opener -> opener.onFailure(guard, () -> failureQuits.add(AndysDice.RUNTIME_FAILED), true));

        CountDownLatch enteredGpu = new CountDownLatch(1);
        CountDownLatch releaseGpu = new CountDownLatch(1);
        CountDownLatch finishedGpu = new CountDownLatch(1);
        tray.setGpuBench(() -> {
            enteredGpu.countDown();
            try {
                if (!releaseGpu.await(10, TimeUnit.SECONDS)) {
                    throw new AssertionError("releaseGpu timed out");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            try {
                if (throwFromGpuBench) {
                    throw new IllegalStateException("render thread stopped");
                }
                return gpuReport(0.40);
            } finally {
                finishedGpu.countDown();
            }
        });

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> benchExits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, Duration.ofMillis(1000), out, 2, timers, benchExits::add));
        completeTwoRolls(clock, tray, timers, 200, 90);
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));

        assertThat(enteredGpu.await(10, TimeUnit.SECONDS)).isTrue();
        guard.report(FailureGuard.RENDER_THREAD, new IllegalStateException("render thread died during gpuBench"));
        assertThat(await(() -> !failureQuits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        onFx(() -> {});

        releaseGpu.countDown();
        assertThat(finishedGpu.await(10, TimeUnit.SECONDS)).isTrue();
        // Flush any Platform.runLater callbacks posted after gpuBench returned/threw.
        onFx(() -> {});
        onFx(() -> {});

        assertThat(timers.activeTasks()).isEmpty();
        assertThat(tray.frameCallback()).isNull();
        assertThat(bytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(failureQuits).containsExactly(AndysDice.RUNTIME_FAILED);
        assertThat(benchExits).isEmpty();
    }

    private void completeTwoRolls(PlaybackClock clock, FakeBenchTray tray, FakeTimers timers, long firstMs,
            long secondMs) throws Exception {
        for (long millis : new long[] {firstMs, secondMs}) {
            onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
            onFx(() -> {});
            onFx(() -> {
                timers.advanceMillis(millis);
                tray.presentFrame();
            });
            playToRest(clock);
        }
    }

    private RunResult runFullBench(Duration launchToWindow, long[] rollMillis, double gpuMediumMs) throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        physics.setHolding(false);
        FakeBenchTray tray = openSession(clock, physics, opener -> {});
        tray.setGpuBench(() -> gpuReport(gpuMediumMs));

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        FakeTimers timers = new FakeTimers();
        List<Integer> exits = new ArrayList<>();

        onFx(() -> Bench.run(session, tray, launchToWindow, out, rollMillis.length, timers, exits::add));

        for (long millis : rollMillis) {
            // Initial or inter-Roll quiet window -> fires Enter synchronously.
            onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));
            // Let physics completion (Platform.runLater) publish Playing.
            onFx(() -> {});
            assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Playing.class);
            // Present first frame after the chosen duration; verify onFramePresented cleared synchronously.
            onFx(() -> {
                timers.advanceMillis(millis);
                tray.presentFrame();
                assertThat(tray.frameCallback()).isNull();
            });
            // Play the Roll to rest so the app settles.
            playToRest(clock);
        }

        // Final quiet window after last Roll settles -> launches gpuBench() off FX.
        onFx(() -> timers.fireOnlyActive(Duration.ofMillis(300)));

        assertThat(await(() -> !exits.isEmpty(), Duration.ofSeconds(10))).isTrue();
        return new RunResult(exits, bytes.toString(StandardCharsets.UTF_8), tray, timers);
    }

    private void playToRest(PlaybackClock clock) throws Exception {
        onFx(() -> {
            double start = clock.time();
            while (session.controller().state().underWay() && clock.time() - start < 120) {
                clock.advance(FRAME);
            }
        });
        assertThat(fromFx(() -> session.controller().state().settled())).isTrue();
    }

    private static String expectedReport(Duration launch, String launchVerdict, long medianMs, int warmCount,
            String firstMotionVerdict, long coldMs, long slowestMs, String everyRoll, GpuBench.Report gpu,
            String benchVerdict) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        ps.println("Launch to window: " + launch.toMillis() + " ms (budget 3000 ms: " + launchVerdict
                + "; not a bench gate)");
        ps.println("Enter to first motion, 20d20rr<=10: median " + medianMs + " ms of " + warmCount
                + " warm Rolls (budget 150 ms: " + firstMotionVerdict + ")");
        ps.println("  cold " + coldMs + " ms, slowest " + slowestMs + " ms; every Roll: " + everyRoll);
        gpu.print(ps);
        ps.println("Bench: " + benchVerdict);
        return bytes.toString(StandardCharsets.UTF_8);
    }

    private record RunResult(List<Integer> exits, String printed, FakeBenchTray tray, FakeTimers timers) {}

    private FakeBenchTray openSession(PlaybackClock clock, RollController.PhysicsJobs physics,
            Consumer<RollSession.Opener> configure) throws Exception {
        stage = fromFx(Stage::new);
        FakeBenchTray tray = fromFx(() -> new FakeBenchTray(new StandInTray(clock)));
        session = fromFx(() -> {
            RollSession.Opener opener = RollSession.prepare(stage, dataFolder, clock, tray, physics)
                    .adapters(a -> a.withPulses(new HandPulses())
                            .withGenerators(Generators.seededFrom(new SplittableRandom(7)))
                            .withSound(FakeSoundOutput::silent));
            configure.accept(opener);
            return opener.open();
        });
        return tray;
    }

    /** A GPU report whose dearest scene takes {@code medium} ms at Medium. */
    private static GpuBench.Report gpuReport(double medium) {
        GpuBench.Scene scene = GpuBench.scenes().getFirst();
        Map<QualityPreset, GpuBench.GpuTime> byPreset = new EnumMap<>(QualityPreset.class);
        byPreset.put(QualityPreset.LOW, new GpuBench.GpuTime(scene, QualityPreset.LOW, medium / 2, 240));
        byPreset.put(QualityPreset.MEDIUM, new GpuBench.GpuTime(scene, QualityPreset.MEDIUM, medium, 240));
        byPreset.put(QualityPreset.HIGH, new GpuBench.GpuTime(scene, QualityPreset.HIGH, medium * 2, 240));
        return new GpuBench.Report(List.of(byPreset.get(QualityPreset.MEDIUM)), byPreset);
    }

    /**
     * Headless adapter implementing both {@link TraySurface} (delegating to {@link StandInTray} with a controllable
     * {@link #moving()} flag) and {@link Bench.Target}.
     */
    private static final class FakeBenchTray implements TraySurface, Bench.Target {

        private final StandInTray delegate;
        private boolean moving;
        private volatile Runnable frameCallback;
        private Supplier<GpuBench.Report> gpuBench = () -> gpuReport(0.40);
        private GlDriver driver = new GlDriver("Fake RTX 4070", "Fake Vendor", "4.6 Core");
        private final AtomicInteger gpuBenchCalls = new AtomicInteger();
        private final AtomicBoolean gpuBenchOnFx = new AtomicBoolean(true);
        private final AtomicReference<String> gpuBenchThread = new AtomicReference<>();
        private final AtomicReference<Runnable> frameCallbackAtGpuBench = new AtomicReference<>();

        FakeBenchTray(StandInTray delegate) {
            this.delegate = Objects.requireNonNull(delegate, "delegate");
        }

        @Override
        public Node node() {
            return delegate.node();
        }

        @Override
        public void show(ChainPlayback chain) {
            delegate.show(chain);
        }

        @Override
        public void showTime(double seconds) {
            delegate.showTime(seconds);
        }

        @Override
        public void advanced() {
            delegate.advanced();
        }

        @Override
        public boolean moving() {
            return moving;
        }

        @Override
        public void showLook(Look look) {
            delegate.showLook(look);
        }

        @Override
        public void attachSession(BooleanSupplier resting, Consumer<Notice> notices) {
            delegate.attachSession(resting, notices);
        }

        @Override
        public void setQualityPreset(QualityPreset preset) {
            delegate.setQualityPreset(preset);
        }

        @Override
        public void panTo(Consumer<? super CameraPanning> listener) {
            delegate.panTo(listener);
        }

        @Override
        public void onFramePresented(Runnable callback) {
            frameCallback = callback;
        }

        @Override
        public GlDriver driver() {
            return driver;
        }

        void setMoving(boolean moving, PlaybackClock clock) {
            this.moving = moving;
            clock.advance(0);
        }

        void setGpuBench(Supplier<GpuBench.Report> gpuBench) {
            this.gpuBench = Objects.requireNonNull(gpuBench, "gpuBench");
        }

        void presentFrame() {
            Runnable callback = frameCallback;
            if (callback != null) {
                callback.run();
            }
        }

        Runnable frameCallback() {
            return frameCallback;
        }

        int shows() {
            return delegate.shows();
        }

        int gpuBenchCalls() {
            return gpuBenchCalls.get();
        }

        boolean gpuBenchOnFx() {
            return gpuBenchOnFx.get();
        }

        String gpuBenchThread() {
            return gpuBenchThread.get();
        }

        Runnable frameCallbackAtGpuBench() {
            return frameCallbackAtGpuBench.get();
        }

        @Override
        public GpuBench.Report gpuBench() {
            frameCallbackAtGpuBench.set(frameCallback);
            gpuBenchCalls.incrementAndGet();
            gpuBenchOnFx.set(Platform.isFxApplicationThread());
            gpuBenchThread.set(Thread.currentThread().getName());
            return gpuBench.get();
        }
    }

    /** Deterministic, sleep-free {@link Bench.Timers} for headless tests. */
    private static final class FakeTimers implements Bench.Timers {

        private long nanos = 1_000_000_000L;
        private final List<ScheduledTask> tasks = new ArrayList<>();

        void advanceMillis(long millis) {
            nanos += Duration.ofMillis(millis).toNanos();
        }

        @Override
        public long nanoTime() {
            return nanos;
        }

        @Override
        public Runnable schedule(Duration delay, Runnable onFx) {
            ScheduledTask task = new ScheduledTask(Objects.requireNonNull(delay, "delay"),
                    Objects.requireNonNull(onFx, "onFx"));
            tasks.add(task);
            return task::cancel;
        }

        List<ScheduledTask> activeTasks() {
            return tasks.stream().filter(ScheduledTask::isActive).toList();
        }

        void fireOnlyActive(Duration expectedDelay) {
            List<ScheduledTask> active = activeTasks();
            assertThat(active).hasSize(1);
            ScheduledTask task = active.getFirst();
            assertThat(task.delay()).isEqualTo(expectedDelay);
            task.fire();
        }

        static final class ScheduledTask {
            private final Duration delay;
            private final Runnable onFx;
            private boolean cancelled;
            private boolean fired;

            ScheduledTask(Duration delay, Runnable onFx) {
                this.delay = delay;
                this.onFx = onFx;
            }

            Duration delay() {
                return delay;
            }

            boolean isActive() {
                return !cancelled && !fired;
            }

            void cancel() {
                cancelled = true;
            }

            void fire() {
                if (!isActive()) {
                    throw new IllegalStateException("task is no longer active");
                }
                fired = true;
                onFx.run();
            }
        }
    }
}
