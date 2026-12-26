package io.github.evildarkarchon.andysdice.app;

import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.await;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.fromFx;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.onFx;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSets;
import io.github.evildarkarchon.andysdice.core.planner.RollPlan;
import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.render.Look;
import io.github.evildarkarchon.andysdice.render.QualityPreset;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javafx.collections.ListChangeListener;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unified Roll UI assembly through {@link RollSession#prepare} (#86): verifies the full 15-step assembly order,
 * single-use {@link RollSession.Opener}, immutable {@link RollSession.Adapters}, {@link RollSession.Probe}, runtime
 * failure reporting, unattended quit, ordered idempotent shutdown, partial-open rollback, start-up Notices, and
 * isolated {@code stateFolder} vs {@code dataFolder}.
 */
class RollSessionTest {

    private static final Instant WALL_START = Instant.parse("2026-10-25T12:00:00Z");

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
    void prepareOpensFullRollUiWithQualityPresetAboveSoundAndInitialLookBeforeWindowOpens() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        ScriptedSimulator simulator = new ScriptedSimulator();
        HeldPhysics physics = new HeldPhysics(simulator);
        physics.setHolding(false);
        Generators generators = Generators.seededFrom(new SplittableRandom(42));
        SettableClock wallClock = new SettableClock(WALL_START, ZoneOffset.UTC);
        FakeSoundOutput sound = new FakeSoundOutput();

        AtomicBoolean stageShowingWhenLookApplied = new AtomicBoolean(true);
        AtomicBoolean attachSessionCalled = new AtomicBoolean();
        AtomicBoolean panToCalled = new AtomicBoolean();

        stage = fromFx(Stage::new);
        StandInTray baseTray = fromFx(() -> new StandInTray(clock));
        TraySurface spyTray = new DelegatingTray(baseTray) {
            @Override
            public void attachSession(BooleanSupplier resting, Consumer<Notice> notices) {
                attachSessionCalled.set(true);
                super.attachSession(resting, notices);
            }

            @Override
            public void panTo(Consumer<? super CameraPanning> listener) {
                panToCalled.set(true);
                super.panTo(listener);
            }

            @Override
            public void showLook(Look look) {
                if (baseTray.looks().isEmpty()) {
                    stageShowingWhenLookApplied.set(stage.isShowing());
                }
                super.showLook(look);
            }
        };

        session = fromFx(() -> RollSession.prepare(stage, dataFolder, clock, spyTray, physics)
                .adapters(a -> a.withPulses(new HandPulses())
                        .withGenerators(generators)
                        .withWallClock(wallClock)
                        .withSound(sound::start))
                .open());
        onFx(() -> {});

        assertThat(fromFx(stage::isShowing)).isTrue();
        assertThat(stageShowingWhenLookApplied.get()).as("initial Look applied before MainWindow.open").isFalse();
        assertThat(attachSessionCalled.get()).isTrue();
        assertThat(panToCalled.get()).isTrue();
        assertThat(baseTray.qualityPresets()).containsExactly(QualityPreset.DEFAULT);
        assertThat(baseTray.look()).isNotNull();

        RollSession.Probe probe = session.probe();
        assertThat(probe.notices()).isNotNull();
        assertThat(probe.entry()).isNotNull();
        assertThat(probe.history()).isNotNull();
        assertThat(probe.saved()).isNotNull();
        assertThat(probe.look()).isNotNull();
        assertThat(probe.qualityPreset()).isNotNull();
        assertThat(probe.soundSettings()).isNotNull();
        assertThat(probe.flushPersistence()).isNotNull();
        assertThat(sound.muted()).isFalse();
        assertThat(sound.volume()).isEqualTo(0.7);
        assertThat(fromFx(() -> List.copyOf(probe.notices().all()))).isEmpty();

        assertThat(fromFx(() -> HeadlessUiTest.settingsHeadings(session.ui())))
                .containsExactly("Quality Preset", "Sound");
    }

    @Test
    void prepareAndOpenerRejectNullArgumentsEagerly() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        stage = fromFx(Stage::new);
        StandInTray tray = fromFx(() -> new StandInTray(clock));

        assertThatThrownBy(() -> RollSession.prepare(null, dataFolder, clock, tray, physics))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RollSession.prepare(stage, null, clock, tray, physics))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RollSession.prepare(stage, dataFolder, null, tray, physics))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RollSession.prepare(stage, dataFolder, clock, null, physics))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> RollSession.prepare(stage, dataFolder, clock, tray, null))
                .isInstanceOf(NullPointerException.class);

        RollSession.Opener opener = RollSession.prepare(stage, dataFolder, clock, tray, physics);
        FailureGuard guard = new FailureGuard(null);
        assertThatThrownBy(() -> opener.stateFolder(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> opener.onFailure(null, () -> {})).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> opener.onFailure(guard, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> opener.onFailure(null, () -> {}, true)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> opener.onFailure(guard, null, true)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> opener.adapters(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> opener.adapters(current -> null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void adaptersWithersRejectNullAndLeaveLiveUnchanged() {
        RollSession.Adapters live = RollSession.Adapters.LIVE;
        assertThatThrownBy(() -> live.withPulses(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> live.withGenerators(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> live.withWallClock(null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> live.withSound(null)).isInstanceOf(NullPointerException.class);

        assertThat(live.withPulses(new HandPulses())).isNotSameAs(live);
        assertThat(live.withGenerators(Generators.seededFrom(new SplittableRandom(1)))).isNotSameAs(live);
        assertThat(live.withWallClock(new SettableClock(WALL_START, ZoneOffset.UTC))).isNotSameAs(live);
        assertThat(live.withSound(FakeSoundOutput::silent)).isNotSameAs(live);
    }

    @Test
    void openerComposesSuccessiveAdaptersCallsInOrder() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        ScriptedSimulator simulator = new ScriptedSimulator();
        HeldPhysics physics = new HeldPhysics(simulator);
        physics.setHolding(false);
        ScriptedRandom faces = new ScriptedRandom().orElse(new SplittableRandom(1));
        faces.then(5);
        Generators generators = new Generators(faces, new SplittableRandom(7), new SplittableRandom(9));
        SettableClock wallClock = new SettableClock(WALL_START, ZoneOffset.UTC);
        AtomicInteger firstSoundStarts = new AtomicInteger();
        AtomicInteger secondSoundStarts = new AtomicInteger();

        stage = fromFx(Stage::new);
        StandInTray tray = fromFx(() -> new StandInTray(clock));

        session = fromFx(() -> RollSession.prepare(stage, dataFolder, clock, tray, physics)
                .adapters(a -> a.withPulses(new HandPulses())
                        .withGenerators(generators)
                        .withWallClock(wallClock)
                        .withSound((c, r, l) -> {
                            firstSoundStarts.incrementAndGet();
                            return new FakeSoundOutput();
                        }))
                .adapters(a -> a.withSound((c, r, l) -> {
                    secondSoundStarts.incrementAndGet();
                    return new FakeSoundOutput();
                }))
                .open());

        assertThat(secondSoundStarts.get()).isEqualTo(1);
        assertThat(firstSoundStarts.get()).as("second adapters() sound override replaced the first")
                .isZero();

        // First adapters() overrides (generators and wallClock) remained intact after the second call.
        onFx(() -> session.controller().roll(RollExpressions.valid("1d6")));
        onFx(() -> {});
        playToRest(clock, session.controller());

        assertThat(fromFx(() -> session.probe().history().list().getItems())).singleElement().satisfies(roll -> {
            assertThat(roll.total()).isEqualTo(5);
            assertThat(roll.at()).isEqualTo(WALL_START);
        });
    }

    @Test
    void doubleOpenOnOpenerThrowsIllegalStateException() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        stage = fromFx(Stage::new);
        StandInTray tray = fromFx(() -> new StandInTray(clock));

        RollSession.Opener opener = RollSession.prepare(stage, dataFolder, clock, tray, physics)
                .adapters(a -> a.withPulses(new HandPulses())
                        .withGenerators(Generators.seededFrom(new SplittableRandom(1)))
                        .withWallClock(new SettableClock(WALL_START, ZoneOffset.UTC))
                        .withSound(FakeSoundOutput::silent));

        session = fromFx(opener::open);

        assertThatThrownBy(() -> onFx(opener::open)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> opener.stateFolder(dataFolder)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> opener.onFailure(new FailureGuard(null), () -> {}))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> opener.adapters(a -> a)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void throwingPhysicsJobShowsFailurePanelAndTurnsInFlightRollIntoLostRoll() throws Exception {
        runAsyncPhysicsFailure(
                new IllegalStateException("Jolt crashed"),
                "IllegalStateException: Jolt crashed");
    }

    @Test
    void completionExceptionWrappedPhysicsJobUnwrapsRootCauseOnFailurePanel() throws Exception {
        // Matches PhysicsWorker.submit (CompletableFuture.supplyAsync), which wraps job exceptions in
        // CompletionException.
        FailurePanel panel = runAsyncPhysicsFailure(
                new CompletionException(new IllegalStateException("Jolt solver crashed")),
                "IllegalStateException: Jolt solver crashed");
        assertThat(fromFx(() -> panel.cause().getText())).doesNotContain("CompletionException");
    }

    @Test
    void synchronousPhysicsSubmitThrowShowsFailurePanelInInteractiveSessionAndLosesTheRoll() throws Exception {
        AtomicInteger quits = new AtomicInteger();
        FailureGuard guard = triggerSynchronousPhysicsThrow(quits, false);

        assertThat(await(() -> FailurePanel.panelOf(session.ui()) != null, Duration.ofSeconds(10))).isTrue();
        onFx(() -> {});

        FailurePanel panel = assertPhysicsFailureLostRoll(guard, "RejectedExecutionException: physics worker closed");
        assertThat(quits.get()).as("interactive mode waits for the Quit button").isZero();

        onFx(() -> panel.quitButton().fire());
        assertThat(quits.get()).isEqualTo(1);
    }

    @Test
    void synchronousPhysicsSubmitThrowInUnattendedSessionInvokesOnQuitImmediately() throws Exception {
        AtomicInteger quits = new AtomicInteger();
        FailureGuard guard = triggerSynchronousPhysicsThrow(quits, true);

        assertThat(await(() -> quits.get() == 1, Duration.ofSeconds(10))).isTrue();
        assertPhysicsFailureLostRoll(guard, "RejectedExecutionException: physics worker closed");
    }

    @Test
    void unattendedFailureInvokesOnQuitImmediatelyWithoutWaitingForQuitButton() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        ScriptedSimulator simulator = new ScriptedSimulator();
        HeldPhysics physics = new HeldPhysics(simulator);
        physics.setHolding(false);
        FailureGuard guard = new FailureGuard(null);
        AtomicInteger quits = new AtomicInteger();

        openSessionWithFailure(clock, physics, guard, quits::incrementAndGet, true);

        // Put a Roll in motion before the runtime failure arrives.
        onFx(() -> session.controller().roll(RollExpressions.valid("1d6")));
        onFx(() -> {});
        onFx(() -> clock.advance(HeadlessUiTest.FRAME));
        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Playing.class);

        guard.report(FailureGuard.RENDER_THREAD, new IllegalStateException("GPU lost"));

        assertThat(await(() -> quits.get() == 1, Duration.ofSeconds(10))).isTrue();
        assertThat(fromFx(() -> FailurePanel.panelOf(session.ui()))).isNotNull();
        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.Lost.class);
        assertThat(fromFx(() -> session.probe().history().list().getItems())).isEmpty();
    }

    private void openSessionWithFailure(PlaybackClock clock, RollController.PhysicsJobs physics, FailureGuard guard,
            Runnable onQuit, boolean unattended) throws Exception {
        stage = fromFx(Stage::new);
        StandInTray tray = fromFx(() -> new StandInTray(clock));
        session = fromFx(() -> {
            RollSession.Opener opener = RollSession.prepare(stage, dataFolder, clock, tray, physics);
            if (unattended) {
                opener.onFailure(guard, onQuit, true);
            } else {
                opener.onFailure(guard, onQuit);
            }
            return opener.adapters(a -> a.withPulses(new HandPulses())
                            .withGenerators(Generators.seededFrom(new SplittableRandom(1)))
                            .withWallClock(new SettableClock(WALL_START, ZoneOffset.UTC))
                            .withSound(FakeSoundOutput::silent))
                    .open();
        });
    }

    private FailurePanel runAsyncPhysicsFailure(Throwable error, String expectedCause) throws Exception {
        FailureGuard guard = new FailureGuard(null);
        AtomicInteger quits = new AtomicInteger();
        AtomicReference<CompletableFuture<RollPlan>> inFlight = new AtomicReference<>();
        RollController.PhysicsJobs throwingPhysics = job -> {
            CompletableFuture<RollPlan> planned = new CompletableFuture<>();
            inFlight.set(planned);
            return planned;
        };
        openSessionWithFailure(new PlaybackClock(), throwingPhysics, guard, quits::incrementAndGet, false);

        // Start a Roll and queue a second behind it while pre-simulation is in flight.
        onFx(() -> {
            session.controller().roll(RollExpressions.valid("2d6"));
            session.controller().roll(RollExpressions.valid("1d8"));
        });
        assertThat(fromFx(() -> session.controller().state().status())).isInstanceOf(RollStatus.PreSimulating.class);
        assertThat(fromFx(() -> session.controller().state().queued())).isPresent();

        // The physics job throws asynchronously (as PhysicsWorker does when pre-simulation crashes).
        inFlight.get().completeExceptionally(error);

        assertThat(await(() -> FailurePanel.panelOf(session.ui()) != null, Duration.ofSeconds(10))).isTrue();
        onFx(() -> {});

        FailurePanel panel = assertPhysicsFailureLostRoll(guard, expectedCause);
        assertThat(guard.failure().cause()).contains(expectedCause).doesNotContain("CompletionException");
        assertThat(quits.get()).as("interactive mode waits for the Quit button").isZero();

        onFx(() -> panel.quitButton().fire());
        assertThat(quits.get()).isEqualTo(1);
        return panel;
    }

    private FailureGuard triggerSynchronousPhysicsThrow(AtomicInteger quits, boolean unattended) throws Exception {
        FailureGuard guard = new FailureGuard(null);
        RollController.PhysicsJobs throwingPhysics = job -> {
            throw new RejectedExecutionException("physics worker closed");
        };
        openSessionWithFailure(new PlaybackClock(), throwingPhysics, guard, quits::incrementAndGet, unattended);

        // Queue a Roll during PreSimulating before submit throws, and attempt another right after roll() returns.
        onFx(() -> {
            session.controller().addStateListener(RollState.statusChanges(status -> {
                if (status instanceof RollStatus.PreSimulating) {
                    session.controller().roll(RollExpressions.valid("1d8"));
                }
            }));
            session.controller().roll(RollExpressions.valid("2d6"));
            session.controller().roll(RollExpressions.valid("1d4"));
        });
        return guard;
    }

    private FailurePanel assertPhysicsFailureLostRoll(FailureGuard guard, String expectedCause) throws Exception {
        FailurePanel panel = fromFx(() -> FailurePanel.panelOf(session.ui()));
        assertThat(panel).isNotNull();
        assertThat(fromFx(() -> panel.cause().getText()))
                .contains(expectedCause)
                .contains(FailureGuard.PHYSICS_THREAD);
        assertThat(guard.failure()).isNotNull();
        assertThat(fromFx(() -> session.ui().tray().getScene())).isNull();
        assertThat(fromFx(() -> session.ui().sidebar().isDisabled())).isTrue();
        assertThat(fromFx(() -> session.ui().toolbar().isDisabled())).isTrue();
        assertThat(fromFx(() -> session.controller().state().status()))
                .isEqualTo(new RollStatus.Lost(RollExpressions.valid("2d6")));
        assertThat(fromFx(() -> session.ui().resultStrip().text())).isEmpty();
        assertThat(fromFx(() -> session.controller().state().queued())).isEmpty();
        assertThat(fromFx(() -> session.probe().entry().nextChip().isVisible())).isFalse();
        assertThat(fromFx(() -> session.probe().history().list().getItems())).isEmpty();
        return panel;
    }

    @Test
    void closeSavesWindowGeometryFlushesPersistenceClosesSoundLeavesStageOpenAndIsIdempotent() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        ScriptedSimulator simulator = new ScriptedSimulator();
        HeldPhysics physics = new HeldPhysics(simulator);
        physics.setHolding(false);
        ScriptedRandom faces = new ScriptedRandom().orElse(new SplittableRandom(1));
        faces.then(4);
        Generators generators = new Generators(faces, new SplittableRandom(7), new SplittableRandom(9));
        AtomicReference<String> settingsWhenSoundClosed = new AtomicReference<>();
        AtomicReference<String> historyWhenSoundClosed = new AtomicReference<>();
        AtomicBoolean writerAliveWhenSoundClosed = new AtomicBoolean(true);
        FakeSoundOutput sound = new FakeSoundOutput().onClose(() -> {
            settingsWhenSoundClosed.set(readIfExists(dataFolder.resolve(Settings.FILE_NAME)));
            historyWhenSoundClosed.set(readIfExists(dataFolder.resolve(RollHistory.FILE_NAME)));
            writerAliveWhenSoundClosed.set(hasAliveThread(Persistence.WRITER_THREAD_NAME));
        });

        stage = fromFx(Stage::new);
        StandInTray tray = fromFx(() -> new StandInTray(clock));
        session = fromFx(() -> RollSession.prepare(stage, dataFolder, clock, tray, physics)
                .adapters(a -> a.withPulses(new HandPulses())
                        .withGenerators(generators)
                        .withWallClock(new SettableClock(WALL_START, ZoneOffset.UTC))
                        .withSound(sound::start))
                .open());

        assertThat(Files.exists(dataFolder.resolve(Settings.FILE_NAME))).isFalse();
        assertThat(sound.closed()).isFalse();

        // Roll so HistoryTab queues a write to persistence, then close session BEFORE closing stage.
        onFx(() -> session.controller().roll(RollExpressions.valid("1d6")));
        onFx(() -> {});
        playToRest(clock, session.controller());

        onFx(session::close);

        // Caller-owned Stage stays open; geometry and persistence finished before sound closed.
        assertThat(fromFx(stage::isShowing)).as("close() never closes caller-owned Stage").isTrue();
        assertThat(sound.closed()).isTrue();
        assertThat(sound.closes()).isEqualTo(1);
        assertThat(settingsWhenSoundClosed.get())
                .as("window geometry saved and flushed before sound closes")
                .isNotNull()
                .contains(WindowGeometry.BOUNDS_KEY + "=")
                .contains(WindowGeometry.MAXIMISED_KEY + "=false");
        assertThat(historyWhenSoundClosed.get())
                .as("Roll History flushed before sound closes")
                .isNotNull()
                .contains("1d6\t\t4");
        assertThat(writerAliveWhenSoundClosed.get())
                .as("persistence writer stopped before sound closes")
                .isFalse();
        assertThat(hasAliveThread(Persistence.WRITER_THREAD_NAME)).isFalse();

        // Calling close() a second time is safe and idempotent.
        onFx(session::close);
        assertThat(fromFx(stage::isShowing)).isTrue();
        assertThat(sound.closes()).as("a second close() does not close sound again").isEqualTo(1);
    }

    @Test
    void partialOpenRollbackClosesPersistenceWhenOpenFailsBeforeSoundStarts() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        AtomicInteger soundStarts = new AtomicInteger();
        stage = fromFx(Stage::new);
        StandInTray baseTray = fromFx(() -> new StandInTray(clock));
        TraySurface failingTray = new DelegatingTray(baseTray) {
            @Override
            public void attachSession(BooleanSupplier resting, Consumer<Notice> notices) {
                throw new IllegalStateException("attachSession failed");
            }
        };

        RollSession.Opener opener = RollSession.prepare(stage, dataFolder, clock, failingTray, physics)
                .adapters(a -> a.withPulses(new HandPulses())
                        .withGenerators(Generators.seededFrom(new SplittableRandom(1)))
                        .withWallClock(new SettableClock(WALL_START, ZoneOffset.UTC))
                        .withSound((c, r, l) -> {
                            soundStarts.incrementAndGet();
                            return new FakeSoundOutput();
                        }));

        assertThatThrownBy(() -> onFx(opener::open))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("attachSession failed");
        assertThat(soundStarts.get()).as("sound starter was never invoked before attachSession failed").isZero();
        assertThat(hasAliveThread(Persistence.WRITER_THREAD_NAME)).isFalse();
        assertThatThrownBy(() -> onFx(opener::open)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void partialOpenRollbackClosesPersistenceAndSoundWhenOpenFailsAfterSoundStarts() throws Exception {
        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        FakeSoundOutput sound = new FakeSoundOutput();
        stage = fromFx(Stage::new);
        StandInTray baseTray = fromFx(() -> new StandInTray(clock));
        TraySurface failingTray = new DelegatingTray(baseTray) {
            @Override
            public void panTo(Consumer<? super CameraPanning> listener) {
                throw new IllegalStateException("panTo failed");
            }
        };

        RollSession.Opener opener = RollSession.prepare(stage, dataFolder, clock, failingTray, physics)
                .adapters(a -> a.withPulses(new HandPulses())
                        .withGenerators(Generators.seededFrom(new SplittableRandom(1)))
                        .withWallClock(new SettableClock(WALL_START, ZoneOffset.UTC))
                        .withSound(sound::start));

        assertThatThrownBy(() -> onFx(opener::open))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("panTo failed");
        assertThat(sound.closed()).isTrue();
        assertThat(hasAliveThread(Persistence.WRITER_THREAD_NAME)).isFalse();
        assertThatThrownBy(() -> onFx(opener::open)).isInstanceOf(IllegalStateException.class);
    }

    private static String readIfExists(Path file) {
        if (!Files.exists(file)) {
            return null;
        }
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean hasAliveThread(String name) {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.isAlive() && name.equals(thread.getName()));
    }

    @Test
    void startupNoticesForSetAsideSettingsAndSkippedPlayerFilesReachTheBellWithoutExtraWiring() throws Exception {
        Files.writeString(dataFolder.resolve(Settings.FILE_NAME), "#andysdice settings.properties 99\n",
                StandardCharsets.UTF_8);
        Path diceSetsDir = Files.createDirectories(dataFolder.resolve(DiceSets.FOLDER));
        Files.writeString(diceSetsDir.resolve("future.diceset"), "format = 99\nname = Future\n",
                StandardCharsets.UTF_8);

        PlaybackClock clock = new PlaybackClock();
        HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
        stage = fromFx(Stage::new);
        StandInTray tray = fromFx(() -> new StandInTray(clock));

        session = fromFx(() -> RollSession.prepare(stage, dataFolder, clock, tray, physics)
                .adapters(a -> a.withPulses(new HandPulses())
                        .withGenerators(Generators.seededFrom(new SplittableRandom(1)))
                        .withWallClock(new SettableClock(WALL_START, ZoneOffset.UTC))
                        .withSound(FakeSoundOutput::silent))
                .open());
        // Persistence's set-aside Notice posts via Platform.runLater from the writer thread.
        onFx(() -> {});

        List<Notice> notices = fromFx(() -> List.copyOf(session.probe().notices().all()));
        assertThat(notices).extracting(Notice::title)
                .containsExactlyInAnyOrder("settings.properties was set aside", "future.diceset was skipped");
        assertThat(fromFx(() -> session.ui().bell().getText())).isEqualTo("2");
    }

    @Test
    void separateStateFolderKeepsPersistedStateOutOfDataFolderWhileLoadingPlayerFilesFromDataFolder(
            @TempDir Path stateFolder) throws Exception {
        Path diceSetsDir = Files.createDirectories(dataFolder.resolve(DiceSets.FOLDER));
        Files.writeString(diceSetsDir.resolve("amber.diceset"),
                "format = 1\nname = Amber\nbase = #102030\n", StandardCharsets.UTF_8);

        PlaybackClock clock = new PlaybackClock();
        ScriptedSimulator simulator = new ScriptedSimulator();
        HeldPhysics physics = new HeldPhysics(simulator);
        physics.setHolding(false);
        ScriptedRandom faces = new ScriptedRandom().orElse(new SplittableRandom(1));
        faces.then(6);
        Generators generators = new Generators(faces, new SplittableRandom(7), new SplittableRandom(9));

        stage = fromFx(Stage::new);
        StandInTray tray = fromFx(() -> new StandInTray(clock));
        session = fromFx(() -> RollSession.prepare(stage, dataFolder, clock, tray, physics)
                .stateFolder(stateFolder)
                .adapters(a -> a.withPulses(new HandPulses())
                        .withGenerators(generators)
                        .withWallClock(new SettableClock(WALL_START, ZoneOffset.UTC))
                        .withSound(FakeSoundOutput::silent))
                .open());

        // Player File loaded from dataFolder appears in Look tab.
        List<String> swatchNames = fromFx(() -> session.probe().look().diceSetButtons().stream()
                .map(Button::getAccessibleText)
                .toList());
        assertThat(swatchNames).contains("Dice Set Amber, yours");

        // Mutate settings and record a Roll, then close so everything flushes.
        onFx(() -> {
            session.probe().qualityPreset().buttons().getLast().fire();
            session.controller().roll(RollExpressions.valid("1d6"));
        });
        onFx(() -> {});
        playToRest(clock, session.controller());
        onFx(session::close);

        // Persisted state lives exclusively in stateFolder, never in dataFolder.
        assertThat(stateFolder.resolve(Settings.FILE_NAME)).exists();
        assertThat(stateFolder.resolve(RollHistory.FILE_NAME)).exists();
        assertThat(dataFolder.resolve(Settings.FILE_NAME)).doesNotExist();
        assertThat(dataFolder.resolve(RollHistory.FILE_NAME)).doesNotExist();
        assertThat(dataFolder.resolve(SavedRolls.FILE_NAME)).doesNotExist();
    }

    @Test
    void resultStripLeadsHistoryTabAttachSessionWiresRestingAndNoticesSoundControlsUpdateSoundOutputAndProbeFlushesPersistence()
            throws Exception {
        PlaybackClock clock = new PlaybackClock();
        ScriptedSimulator simulator = new ScriptedSimulator();
        HeldPhysics physics = new HeldPhysics(simulator);
        physics.setHolding(true);
        ScriptedRandom faces = new ScriptedRandom().orElse(new SplittableRandom(1));
        faces.then(5);
        Generators generators = new Generators(faces, new SplittableRandom(7), new SplittableRandom(9));

        AtomicReference<BooleanSupplier> restingRef = new AtomicReference<>();
        AtomicReference<Consumer<Notice>> trayNoticesRef = new AtomicReference<>();
        stage = fromFx(Stage::new);
        StandInTray baseTray = fromFx(() -> new StandInTray(clock));
        TraySurface spyTray = new DelegatingTray(baseTray) {
            @Override
            public void attachSession(BooleanSupplier resting, Consumer<Notice> notices) {
                restingRef.set(resting);
                trayNoticesRef.set(notices);
                super.attachSession(resting, notices);
            }
        };

        FakeSoundOutput sound = new FakeSoundOutput();
        session = fromFx(() -> RollSession.prepare(stage, dataFolder, clock, spyTray, physics)
                .adapters(a -> a.withPulses(new HandPulses())
                        .withGenerators(generators)
                        .withWallClock(new SettableClock(WALL_START, ZoneOffset.UTC))
                        .withSound(sound::start))
                .open());

        // Observe result-strip text at the exact moment HistoryTab receives the revealed Roll.
        AtomicReference<String> stripTextWhenHistoryUpdated = new AtomicReference<>();
        onFx(() -> session.probe().history().list().getItems().addListener((ListChangeListener<PastRoll>) change -> {
            if (!session.probe().history().list().getItems().isEmpty()) {
                stripTextWhenHistoryUpdated.set(session.ui().resultStrip().text());
            }
        }));

        // Resting check reflects !controller.state().underWay().
        assertThat(fromFx(() -> restingRef.get().getAsBoolean())).isTrue();
        onFx(() -> session.controller().roll(RollExpressions.valid("1d6+2")));
        assertThat(fromFx(() -> restingRef.get().getAsBoolean())).isFalse();
        onFx(physics::finish);
        onFx(() -> {});
        assertThat(fromFx(() -> restingRef.get().getAsBoolean())).isFalse();
        playToRest(clock, session.controller());
        assertThat(fromFx(() -> restingRef.get().getAsBoolean())).isTrue();

        assertThat(stripTextWhenHistoryUpdated.get())
                .as("result strip updated ahead of HistoryTab")
                .contains("7");

        // Tray-originated Notices route through attachSession to the bell.
        onFx(() -> trayNoticesRef.get().accept(new Notice("Slow GPU", "Try Lower quality.")));
        assertThat(fromFx(() -> session.probe().notices().all())).extracting(Notice::title)
                .containsExactly("Slow GPU");
        assertThat(fromFx(() -> session.ui().bell().getText())).isEqualTo("1");

        // Live sound controls update the SoundOutput directly and probe flushes persistence while open.
        onFx(() -> {
            session.probe().soundSettings().mute().fire();
            session.probe().soundSettings().volume().setValue(40);
        });
        assertThat(sound.muted()).isTrue();
        assertThat(sound.volume()).isEqualTo(0.4);
        session.probe().flushPersistence().run();
        assertThat(Files.readString(dataFolder.resolve(Settings.FILE_NAME), StandardCharsets.UTF_8))
                .contains("sound.muted=true", "sound.volume=40");
    }

    private static void playToRest(PlaybackClock clock, RollController controller) throws Exception {
        onFx(() -> {
            double start = clock.time();
            while (controller.state().underWay() && clock.time() - start < 120) {
                clock.advance(HeadlessUiTest.FRAME);
            }
        });
        assertThat(fromFx(() -> controller.state().underWay())).isFalse();
    }

    /** Forwarding {@link TraySurface} so tests can observe seam calls without reimplementing {@link StandInTray}. */
    private static class DelegatingTray implements TraySurface {

        private final TraySurface delegate;

        DelegatingTray(TraySurface delegate) {
            this.delegate = delegate;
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
            return delegate.moving();
        }

        @Override
        public void showLook(Look look) {
            delegate.showLook(look);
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
        public void attachSession(BooleanSupplier resting, Consumer<Notice> notices) {
            delegate.attachSession(resting, notices);
        }
    }
}
