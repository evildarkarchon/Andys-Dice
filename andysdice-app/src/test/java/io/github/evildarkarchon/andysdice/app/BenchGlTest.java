package io.github.evildarkarchon.andysdice.app;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.physics.PhysicsWorker;
import io.github.evildarkarchon.andysdice.render.GlDriver;
import io.github.evildarkarchon.andysdice.render.GpuBench;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link Bench#run} end to end against real Jolt ({@link PhysicsWorker}) and real GL ({@link GlTray}) over 2 Rolls
 * (1 cold + 1 warm), stubbing only {@link Bench.Target#gpuBench()} so CI does not run a slow 1080p software-rasterized
 * GPU sweep (ADR-0005, ADR-0014, ticket #116).
 *
 * <p>Verifies invariants rather than Mesa {@code llvmpipe} wall-clock budgets: real Enter in the Roll Expression box,
 * real Jolt pre-simulation, real GL frame presentation on screen, positive real wall-clock Enter-to-first-motion times,
 * playback and camera settle-in driven through {@link HandPulses}, second Roll, {@link GlTray#driver()} and off-FX
 * {@code gpuBench()} handoff, printed report, {@code onFramePresented(null)} cleanup, and exit status 0.
 *
 * <p>Needs an OpenGL 3.3 context, so it is {@code gl}-tagged and runs in its own JVM (ADR-0002).
 */
@Tag("gl")
class BenchGlTest {

    private static final Duration WAIT = Duration.ofSeconds(60);

    @TempDir
    private static Path dataFolder;

    private static PlaybackClock clock;
    private static HandPulses pulses;
    private static PhysicsWorker worker;
    private static GlTray glTray;
    private static Stage stage;
    private static RollSession session;

    @BeforeAll
    static void startTheApp() throws Exception {
        HeadlessUiTest.startToolkit();
        clock = new PlaybackClock();
        clock.setBaseSpeed(Bench.SPEED);
        pulses = new HandPulses();
        Generators generators = new Generators(new SplittableRandom(3), new SplittableRandom(5),
                new SplittableRandom(7));
        AtomicBoolean firstRunShown = new AtomicBoolean();
        worker = PhysicsWorker.start();
        HeadlessUiTest.onFx(() -> {
            glTray = GlTray.start(clock, new FailureGuard(null));
            // Set on the JavaFX thread before it can present the first-run frame, so that frame is heard.
            glTray.onFramePresented(() -> firstRunShown.set(true));
            stage = new Stage();
            session = RollSession.prepare(stage, dataFolder, clock, glTray, worker::submit)
                    .adapters(a -> a.withPulses(pulses)
                            .withGenerators(generators)
                            .withSound(FakeSoundOutput::silent))
                    .open();
        });
        // The empty first-run Tray is on screen before the bench starts.
        assertThat(HeadlessUiTest.await(firstRunShown::get, WAIT)).isTrue();
        HeadlessUiTest.onFx(() -> glTray.onFramePresented(null));
    }

    @AfterAll
    static void stopTheApp() throws Exception {
        HeadlessUiTest.onFx(() -> Shutdown.run(
                stage != null ? stage::close : null,
                session != null ? session::close : null,
                glTray != null ? glTray::close : null,
                worker != null ? worker::close : null));
    }

    @Test
    void runsTwoRealRollsThroughGlTrayStubsOnlyGpuBenchAndExitsZero() throws Exception {
        StubGpuBenchTarget target = new StubGpuBenchTarget(glTray);
        BoundedRealTimers timers = new BoundedRealTimers(Duration.ofMillis(100));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        AtomicInteger exitStatus = new AtomicInteger(-1);
        CountDownLatch done = new CountDownLatch(1);

        HeadlessUiTest.onFx(() -> Bench.run(session, target, Duration.ofMillis(1200), out, 2, timers, status -> {
            exitStatus.set(status);
            done.countDown();
        }));

        ChainPlayback previousChain = null;
        for (int roll = 0; roll < 2; roll++) {
            ChainPlayback prior = previousChain;
            // Wait until Jolt has handed a fresh chain to GlTray AND GlTray has presented its first frame and Bench
            // has synchronously cleared onFramePresented(null).
            assertThat(HeadlessUiTest.await(() -> glTray.showing() != prior && target.frameCallback() == null, WAIT))
                    .isTrue();

            ChainPlayback shown = HeadlessUiTest.fromFx(glTray::showing);
            assertThat(shown).isNotNull().isNotSameAs(prior);
            assertThat(shown.plan().dice()).hasSize(20);
            assertThat(shown.plan().throwChain().getFirst().thrown()).hasSize(20);
            previousChain = shown;

            // Advance playback and camera settle-in via HandPulses so the Roll rests and the app settles.
            HeadlessUiTest.onFx(() -> {
                double start = clock.time();
                while ((pulses.running || !session.controller().state().settled()) && clock.time() - start < 300) {
                    clock.advance(HeadlessUiTest.FRAME);
                }
            });
            assertThat(HeadlessUiTest.fromFx(() -> session.controller().state().settled())).isTrue();
            assertThat(pulses.running).isFalse();
        }

        assertThat(done.await(WAIT.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(exitStatus.get()).isZero();
        assertThat(target.driverRead()).isTrue();
        assertThat(target.gpuBenchCalls()).isEqualTo(1);
        assertThat(target.gpuBenchOnFx()).isFalse();
        assertThat(target.gpuBenchThread()).isEqualTo("andysdice-bench");
        assertThat(target.frameCallbackAtGpuBench()).isNull();
        assertThat(target.frameCallback()).isNull();
        assertThat(HeadlessUiTest.fromFx(() -> session.ui().expressionBox().getText())).isEqualTo(Bench.EXPRESSION);

        // Four nanoTime() readings (Enter 1, Frame 1, Enter 2, Frame 2) yield three real wall-clock deltas:
        // index 0 is Roll 1's real Enter-to-first-motion time and index 2 is Roll 2's.
        List<Long> realDeltas = timers.realDeltas();
        assertThat(realDeltas).hasSize(3);
        assertThat(realDeltas.get(0)).as("Roll 1 real Enter-to-first-motion nanos").isPositive();
        assertThat(realDeltas.get(2)).as("Roll 2 real Enter-to-first-motion nanos").isPositive();

        String printed = bytes.toString(StandardCharsets.UTF_8);
        assertThat(printed)
                .contains("Launch to window: 1200 ms (budget 3000 ms: met; not a bench gate)")
                .contains("Enter to first motion, 20d20rr<=10: median ")
                .contains(" of 1 warm Rolls (budget 150 ms: met)")
                .contains("Medium 0.400 ms")
                .contains("Bench: met");
    }

    /** Thin {@link Bench.Target} delegating presentation and driver to real {@link GlTray}, stubbing only GPU bench. */
    private static final class StubGpuBenchTarget implements Bench.Target {

        private final GlTray glTray;
        private final AtomicReference<Runnable> frameCallback = new AtomicReference<>();
        private final AtomicBoolean driverRead = new AtomicBoolean();
        private final AtomicInteger gpuBenchCalls = new AtomicInteger();
        private final AtomicBoolean gpuBenchOnFx = new AtomicBoolean(true);
        private final AtomicReference<String> gpuBenchThread = new AtomicReference<>();
        private final AtomicReference<Runnable> frameCallbackAtGpuBench = new AtomicReference<>();

        StubGpuBenchTarget(GlTray glTray) {
            this.glTray = Objects.requireNonNull(glTray, "glTray");
        }

        @Override
        public void onFramePresented(Runnable callback) {
            frameCallback.set(callback);
            glTray.onFramePresented(callback);
        }

        @Override
        public GlDriver driver() {
            GlDriver driver = glTray.driver();
            assertThat(driver.renderer()).isNotBlank();
            assertThat(driver.vendor()).isNotBlank();
            assertThat(driver.version()).isNotBlank();
            driverRead.set(true);
            return driver;
        }

        @Override
        public GpuBench.Report gpuBench() {
            frameCallbackAtGpuBench.set(frameCallback.get());
            gpuBenchCalls.incrementAndGet();
            gpuBenchOnFx.set(Platform.isFxApplicationThread());
            gpuBenchThread.set(Thread.currentThread().getName());
            return fastGpuReport();
        }

        Runnable frameCallback() {
            return frameCallback.get();
        }

        boolean driverRead() {
            return driverRead.get();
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

        private static GpuBench.Report fastGpuReport() {
            GpuBench.Scene scene = GpuBench.scenes().getFirst();
            Map<QualityPreset, GpuBench.GpuTime> byPreset = new EnumMap<>(QualityPreset.class);
            byPreset.put(QualityPreset.LOW, new GpuBench.GpuTime(scene, QualityPreset.LOW, 0.20, 240));
            byPreset.put(QualityPreset.MEDIUM, new GpuBench.GpuTime(scene, QualityPreset.MEDIUM, 0.40, 240));
            byPreset.put(QualityPreset.HIGH, new GpuBench.GpuTime(scene, QualityPreset.HIGH, 0.80, 240));
            return new GpuBench.Report(List.of(byPreset.get(QualityPreset.MEDIUM)), byPreset);
        }
    }

    /**
     * Monotonic {@link Bench.Timers} backed by real {@link System#nanoTime()} and real FX scheduling, recording every
     * real wall-clock delta while capping each synthetic step to {@code maxStep} so slow software rasterizers (Mesa
     * {@code llvmpipe}, ADR-0005) never flake the 150 ms budget verdict.
     */
    private static final class BoundedRealTimers implements Bench.Timers {

        private final long maxStepNanos;
        private boolean initialized;
        private long lastRealNanos;
        private long syntheticNanos;
        private final List<Long> realDeltas = new ArrayList<>();

        BoundedRealTimers(Duration maxStep) {
            this.maxStepNanos = maxStep.toNanos();
        }

        @Override
        public synchronized long nanoTime() {
            long now = System.nanoTime();
            if (!initialized) {
                initialized = true;
                lastRealNanos = now;
                syntheticNanos = now;
                return syntheticNanos;
            }
            long realDelta = now - lastRealNanos;
            lastRealNanos = now;
            realDeltas.add(realDelta);
            long bounded = Math.min(Math.max(1L, realDelta), maxStepNanos);
            syntheticNanos += bounded;
            return syntheticNanos;
        }

        @Override
        public Runnable schedule(Duration delay, Runnable onFx) {
            Objects.requireNonNull(delay, "delay");
            Objects.requireNonNull(onFx, "onFx");
            AtomicBoolean cancelled = new AtomicBoolean();
            long nanos = Math.max(0L, delay.toNanos());
            CompletableFuture.delayedExecutor(nanos, TimeUnit.NANOSECONDS, Platform::runLater).execute(() -> {
                if (!cancelled.get()) {
                    onFx.run();
                }
            });
            return () -> cancelled.set(true);
        }

        synchronized List<Long> realDeltas() {
            return List.copyOf(realDeltas);
        }
    }
}
