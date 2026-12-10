package io.github.evildarkarchon.andysdice.app;

import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.await;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.fromFx;
import static io.github.evildarkarchon.andysdice.app.HeadlessUiTest.onFx;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.physics.JoltStartupException;
import io.github.evildarkarchon.andysdice.render.GlDriver;
import io.github.evildarkarchon.andysdice.render.GlUnavailableException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link AndysDice} as a thin JavaFX {@code Application} shell over {@link RollSession#prepare} (#87): verifies
 * start-up failure cleanup and exit status, {@link PlaybackClock} base speed, throwaway bench {@code stateFolder},
 * {@code RUNTIME_FAILED} preservation when the Player closes the window via the OS close button, unattended failure
 * quit, and strict teardown order {@code session -> mode.closeState -> glTray -> worker}.
 */
class AndysDiceTest {

    private static final GlDriver FAKE_DRIVER = new GlDriver("Fake GPU", "Fake Vendor", "3.3.0");

    @TempDir
    Path dataFolder;

    private Stage stage;
    private AndysDice app;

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
            if (app != null) {
                onFx(app::stop);
                app = null;
            }
        }
    }

    @Test
    void startOpensUnifiedSessionWithModeSpeedAndStateFolderAndStopClosesInStrictOrder() throws Exception {
        Path diceSetsDir = Files.createDirectories(dataFolder.resolve(LookCatalogue.DICE_SETS_FOLDER));
        Files.writeString(diceSetsDir.resolve("cobalt.diceset"),
                "format = 1\nname = Cobalt\nbase = #102060\n", StandardCharsets.UTF_8);

        List<String> closeOrder = new ArrayList<>();
        AtomicReference<PlaybackClock> seenClock = new AtomicReference<>();
        AtomicReference<Path> openedStateFolder = new AtomicReference<>();
        AtomicReference<RollSession> startedSession = new AtomicReference<>();
        AtomicReference<Duration> seenLaunchToWindow = new AtomicReference<>();
        AtomicBoolean settingsFlushedBeforeCloseState = new AtomicBoolean();
        AtomicBoolean persistenceStoppedBeforeCloseState = new AtomicBoolean();
        AtomicBoolean audioStoppedBeforeCloseState = new AtomicBoolean();

        AndysDice.Host host = new AndysDice.Host() {
            @Override
            public AndysDice.PhysicsHandle startPhysics() {
                HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
                return new AndysDice.PhysicsHandle() {
                    @Override
                    public RollController.PhysicsJobs jobs() {
                        return physics;
                    }

                    @Override
                    public void close() {
                        closeOrder.add("worker");
                    }
                };
            }

            @Override
            public AndysDice.TrayHandle startTray(PlaybackClock clock, FailureGuard guard) {
                seenClock.set(clock);
                StandInTray tray = new StandInTray(clock);
                return new AndysDice.TrayHandle() {
                    @Override
                    public TraySurface surface() {
                        return tray;
                    }

                    @Override
                    public GlDriver driver() {
                        return FAKE_DRIVER;
                    }

                    @Override
                    public void close() {
                        closeOrder.add("glTray");
                    }
                };
            }

            @Override
            public Path openState(LaunchMode mode, Path data) throws IOException {
                Path folder = mode.openState(data);
                openedStateFolder.set(folder);
                return folder;
            }

            @Override
            public void closeState(LaunchMode mode, Path state) throws IOException {
                settingsFlushedBeforeCloseState.set(Files.exists(state.resolve(Settings.FILE_NAME)));
                persistenceStoppedBeforeCloseState.set(!hasAliveThread(Persistence.WRITER_THREAD_NAME));
                audioStoppedBeforeCloseState.set(!hasAliveThread("andysdice-audio"));
                closeOrder.add("closeState");
                mode.closeState(state);
            }

            @Override
            public void runMode(LaunchMode mode, RollSession session, AndysDice.TrayHandle tray,
                    Duration launchToWindow, IntConsumer exit) {
                startedSession.set(session);
                seenLaunchToWindow.set(launchToWindow);
            }

            @Override
            public void exitToolkit() {
                // Never stop the shared headless JavaFX toolkit during tests.
            }
        };

        FailureGuard guard = new FailureGuard(null);
        AndysDice.configure(Instant.now().minusMillis(50), dataFolder, LaunchMode.BENCH, guard);
        stage = fromFx(Stage::new);
        app = new AndysDice(host);
        onFx(() -> app.start(stage));

        assertThat(seenClock.get()).isNotNull();
        assertThat(seenClock.get().baseSpeed()).isEqualTo(LaunchMode.BENCH.speed());
        assertThat(startedSession.get()).isNotNull();
        assertThat(fromFx(stage::isShowing)).isTrue();
        assertThat(seenLaunchToWindow.get()).isGreaterThanOrEqualTo(Duration.ZERO);
        assertThat(openedStateFolder.get()).isNotEqualTo(dataFolder).isDirectory();
        // Player Files loaded from dataFolder even while state lives in the bench's throwaway folder.
        assertThat(fromFx(() -> startedSession.get().probe().look().diceSetButtons().stream()
                .map(b -> b.getAccessibleText())
                .toList())).contains("Dice Set Cobalt, yours");

        onFx(stage::close);
        AndysDice toStop = app;
        app = null;
        onFx(toStop::stop);

        assertThat(settingsFlushedBeforeCloseState.get())
                .as("session.close() flushed settings before mode.closeState ran").isTrue();
        assertThat(persistenceStoppedBeforeCloseState.get())
                .as("Persistence writer stopped before mode.closeState ran").isTrue();
        assertThat(audioStoppedBeforeCloseState.get())
                .as("SoundOutput stopped before mode.closeState ran").isTrue();
        assertThat(closeOrder).containsExactly("closeState", "glTray", "worker");
        assertThat(openedStateFolder.get()).doesNotExist();
        assertThat(dataFolder.resolve(Settings.FILE_NAME)).doesNotExist();
        assertThat(AndysDice.exitStatus()).isZero();
    }

    @Test
    void glTrayStartFailureClosesPhysicsWorkerBeforeShowingStartupFailureScreenAndWaitsWhenInteractive()
            throws Exception {
        AtomicInteger workerCloses = new AtomicInteger();
        AtomicBoolean workerClosedBeforeStageShown = new AtomicBoolean();
        AtomicInteger toolkitExits = new AtomicInteger();
        AtomicBoolean modeRan = new AtomicBoolean();

        AndysDice.Host host = new AndysDice.Host() {
            @Override
            public AndysDice.PhysicsHandle startPhysics() {
                HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
                return new AndysDice.PhysicsHandle() {
                    @Override
                    public RollController.PhysicsJobs jobs() {
                        return physics;
                    }

                    @Override
                    public void close() {
                        workerCloses.incrementAndGet();
                    }
                };
            }

            @Override
            public AndysDice.TrayHandle startTray(PlaybackClock clock, FailureGuard guard) {
                throw new GlUnavailableException("GDI Generic 1.1", FAKE_DRIVER);
            }

            @Override
            public void runMode(LaunchMode mode, RollSession session, AndysDice.TrayHandle tray,
                    Duration launchToWindow, IntConsumer exit) {
                modeRan.set(true);
            }

            @Override
            public void exitToolkit() {
                toolkitExits.incrementAndGet();
            }
        };

        FailureGuard guard = new FailureGuard(null);
        AndysDice.configure(Instant.now(), dataFolder, LaunchMode.PLAYER, guard);
        stage = fromFx(() -> {
            Stage s = new Stage();
            s.showingProperty().addListener((obs, was, now) -> {
                if (now) {
                    workerClosedBeforeStageShown.set(workerCloses.get() == 1);
                }
            });
            return s;
        });
        app = new AndysDice(host);
        onFx(() -> app.start(stage));

        assertThat(workerCloses.get()).isEqualTo(1);
        assertThat(workerClosedBeforeStageShown.get())
                .as("PhysicsWorker must close before FailureScreen.startup opens the window").isTrue();
        assertThat(AndysDice.exitStatus()).isEqualTo(AndysDice.STARTUP_FAILED);
        assertThat(toolkitExits.get()).as("interactive start-up failure waits for Quit or OS close").isZero();
        assertThat(modeRan.get()).isFalse();
        assertThat(fromFx(stage::isShowing)).isTrue();
        assertThat(fromFx(stage::getTitle)).isEqualTo(MainWindow.TITLE);

        FailurePanel panel = fromFx(() -> FailureScreen.panelOf((RollUi) stage.getScene().getRoot()));
        assertThat(panel).isNotNull();
        assertThat(fromFx(() -> panel.cause().getText())).contains("OpenGL 3.3 core");

        onFx(() -> panel.quitButton().fire());
        assertThat(toolkitExits.get()).isEqualTo(1);
        assertThat(AndysDice.exitStatus()).isEqualTo(AndysDice.STARTUP_FAILED);

        AndysDice toStop = app;
        app = null;
        onFx(toStop::stop);
        assertThat(workerCloses.get()).as("stop() does not double-close PhysicsWorker").isEqualTo(1);
        assertThat(AndysDice.exitStatus()).isEqualTo(AndysDice.STARTUP_FAILED);
    }

    @Test
    void glTrayStartFailureQuitsImmediatelyWhenUnattendedAndCleansUpBenchStateFolder() throws Exception {
        AtomicInteger workerCloses = new AtomicInteger();
        AtomicInteger toolkitExits = new AtomicInteger();
        AtomicReference<Path> openedState = new AtomicReference<>();

        AndysDice.Host host = new AndysDice.Host() {
            @Override
            public AndysDice.PhysicsHandle startPhysics() {
                HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
                return new AndysDice.PhysicsHandle() {
                    @Override
                    public RollController.PhysicsJobs jobs() {
                        return physics;
                    }

                    @Override
                    public void close() {
                        workerCloses.incrementAndGet();
                    }
                };
            }

            @Override
            public AndysDice.TrayHandle startTray(PlaybackClock clock, FailureGuard guard) {
                throw new GlUnavailableException("No OpenGL 3.3", FAKE_DRIVER);
            }

            @Override
            public Path openState(LaunchMode mode, Path data) throws IOException {
                Path folder = mode.openState(data);
                openedState.set(folder);
                return folder;
            }

            @Override
            public void runMode(LaunchMode mode, RollSession session, AndysDice.TrayHandle tray,
                    Duration launchToWindow, IntConsumer exit) {
                throw new AssertionError("mode must not run after start-up failure");
            }

            @Override
            public void exitToolkit() {
                toolkitExits.incrementAndGet();
            }
        };

        AndysDice.configure(Instant.now(), dataFolder, LaunchMode.BENCH, new FailureGuard(null));
        stage = fromFx(Stage::new);
        app = new AndysDice(host);
        onFx(() -> app.start(stage));

        assertThat(workerCloses.get()).isEqualTo(1);
        assertThat(AndysDice.exitStatus()).isEqualTo(AndysDice.STARTUP_FAILED);
        assertThat(toolkitExits.get()).isEqualTo(1);

        AndysDice toStop = app;
        app = null;
        onFx(toStop::stop);
        assertThat(openedState.get()).doesNotExist();
        assertThat(AndysDice.exitStatus()).isEqualTo(AndysDice.STARTUP_FAILED);
    }

    @Test
    void joltStartupFailureShowsStartupFailureScreenAndSetsStartupFailed() throws Exception {
        AtomicInteger toolkitExits = new AtomicInteger();
        AndysDice.Host host = new AndysDice.Host() {
            @Override
            public AndysDice.PhysicsHandle startPhysics() {
                throw new JoltStartupException("Jolt missing", null);
            }

            @Override
            public AndysDice.TrayHandle startTray(PlaybackClock clock, FailureGuard guard) {
                throw new AssertionError("GlTray.start must not run after JoltStartupException");
            }

            @Override
            public void runMode(LaunchMode mode, RollSession session, AndysDice.TrayHandle tray,
                    Duration launchToWindow, IntConsumer exit) {
                throw new AssertionError("mode must not run after JoltStartupException");
            }

            @Override
            public void exitToolkit() {
                toolkitExits.incrementAndGet();
            }
        };

        AndysDice.configure(Instant.now(), dataFolder, LaunchMode.SMOKE_TEST, new FailureGuard(null));
        stage = fromFx(Stage::new);
        app = new AndysDice(host);
        onFx(() -> app.start(stage));

        assertThat(AndysDice.exitStatus()).isEqualTo(AndysDice.STARTUP_FAILED);
        assertThat(toolkitExits.get()).isEqualTo(1);
        FailurePanel panel = fromFx(() -> FailureScreen.panelOf((RollUi) stage.getScene().getRoot()));
        assertThat(panel).isNotNull();
        assertThat(fromFx(() -> panel.cause().getText())).contains("Jolt missing");
    }

    @Test
    void stopPromotesExitStatusToRuntimeFailedWhenPlayerClosesWindowViaOsCloseAfterRuntimeFailure() throws Exception {
        AtomicInteger toolkitExits = new AtomicInteger();
        AtomicReference<RollSession> startedSession = new AtomicReference<>();
        AndysDice.Host host = headlessHost(startedSession, toolkitExits);

        FailureGuard guard = new FailureGuard(null);
        AndysDice.configure(Instant.now(), dataFolder, LaunchMode.PLAYER, guard);
        stage = fromFx(Stage::new);
        app = new AndysDice(host);
        onFx(() -> app.start(stage));

        guard.report(FailureGuard.RENDER_THREAD, new IllegalStateException("GL context lost"));
        assertThat(await(() -> FailureScreen.panelOf(startedSession.get().ui()) != null, Duration.ofSeconds(10)))
                .isTrue();
        onFx(() -> {});

        // Interactive mode waits for Quit or OS close; exitStatus is still 0 until stop() promotes it.
        assertThat(toolkitExits.get()).isZero();
        assertThat(AndysDice.exitStatus()).isZero();

        // Player closes window via OS close button (never clicks Quit).
        onFx(stage::close);
        AndysDice toStop = app;
        app = null;
        onFx(toStop::stop);

        assertThat(AndysDice.exitStatus()).isEqualTo(AndysDice.RUNTIME_FAILED);
    }

    @Test
    void unattendedRuntimeFailureQuitsImmediatelyWithRuntimeFailed() throws Exception {
        AtomicInteger toolkitExits = new AtomicInteger();
        AtomicReference<RollSession> startedSession = new AtomicReference<>();
        AndysDice.Host host = headlessHost(startedSession, toolkitExits);

        FailureGuard guard = new FailureGuard(null);
        AndysDice.configure(Instant.now(), dataFolder, LaunchMode.SMOKE_TEST, guard);
        stage = fromFx(Stage::new);
        app = new AndysDice(host);
        onFx(() -> app.start(stage));

        guard.report(FailureGuard.RENDER_THREAD, new IllegalStateException("GPU lost"));
        assertThat(await(() -> toolkitExits.get() == 1, Duration.ofSeconds(10))).isTrue();
        assertThat(AndysDice.exitStatus()).isEqualTo(AndysDice.RUNTIME_FAILED);
    }

    @Test
    void stopDoesNotOverwriteExistingNonZeroExitStatusWhenRuntimeFailureAlsoRecorded() throws Exception {
        AtomicInteger toolkitExits = new AtomicInteger();
        AtomicReference<IntConsumer> modeExit = new AtomicReference<>();
        AndysDice.Host host = new AndysDice.Host() {
            @Override
            public AndysDice.PhysicsHandle startPhysics() {
                HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
                return new AndysDice.PhysicsHandle() {
                    @Override
                    public RollController.PhysicsJobs jobs() {
                        return physics;
                    }

                    @Override
                    public void close() {}
                };
            }

            @Override
            public AndysDice.TrayHandle startTray(PlaybackClock clock, FailureGuard guard) {
                StandInTray tray = new StandInTray(clock);
                return new AndysDice.TrayHandle() {
                    @Override
                    public TraySurface surface() {
                        return tray;
                    }

                    @Override
                    public GlDriver driver() {
                        return FAKE_DRIVER;
                    }

                    @Override
                    public void close() {}
                };
            }

            @Override
            public void runMode(LaunchMode mode, RollSession session, AndysDice.TrayHandle tray,
                    Duration launchToWindow, IntConsumer exit) {
                modeExit.set(exit);
            }

            @Override
            public void exitToolkit() {
                toolkitExits.incrementAndGet();
            }
        };

        FailureGuard guard = new FailureGuard(null);
        AndysDice.configure(Instant.now(), dataFolder, LaunchMode.PLAYER, guard);
        stage = fromFx(Stage::new);
        app = new AndysDice(host);
        onFx(() -> app.start(stage));

        onFx(() -> modeExit.get().accept(SmokeTest.FAILED));
        guard.report(FailureGuard.RENDER_THREAD, new IllegalStateException("late shutdown error"));
        onFx(() -> {});

        AndysDice toStop = app;
        app = null;
        onFx(toStop::stop);

        assertThat(AndysDice.exitStatus()).isEqualTo(SmokeTest.FAILED);
        assertThat(toolkitExits.get()).isEqualTo(1);
    }

    private static AndysDice.Host headlessHost(AtomicReference<RollSession> startedSession,
            AtomicInteger toolkitExits) {
        return new AndysDice.Host() {
            @Override
            public AndysDice.PhysicsHandle startPhysics() {
                HeldPhysics physics = new HeldPhysics(new ScriptedSimulator());
                return new AndysDice.PhysicsHandle() {
                    @Override
                    public RollController.PhysicsJobs jobs() {
                        return physics;
                    }

                    @Override
                    public void close() {}
                };
            }

            @Override
            public AndysDice.TrayHandle startTray(PlaybackClock clock, FailureGuard guard) {
                StandInTray tray = new StandInTray(clock);
                return new AndysDice.TrayHandle() {
                    @Override
                    public TraySurface surface() {
                        return tray;
                    }

                    @Override
                    public GlDriver driver() {
                        return FAKE_DRIVER;
                    }

                    @Override
                    public void close() {}
                };
            }

            @Override
            public void runMode(LaunchMode mode, RollSession session, AndysDice.TrayHandle tray,
                    Duration launchToWindow, IntConsumer exit) {
                startedSession.set(session);
            }

            @Override
            public void exitToolkit() {
                toolkitExits.incrementAndGet();
            }
        };
    }

    private static boolean hasAliveThread(String name) {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.isAlive() && name.equals(thread.getName()));
    }
}
