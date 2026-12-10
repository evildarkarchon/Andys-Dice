package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.physics.JoltStartupException;
import io.github.evildarkarchon.andysdice.physics.PhysicsWorker;
import io.github.evildarkarchon.andysdice.render.GlDriver;
import io.github.evildarkarchon.andysdice.render.GlUnavailableException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger.Level;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.function.IntConsumer;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;

/**
 * Andy's Dice: the thin JavaFX {@link Application} shell. It owns {@link LaunchMode}, {@link Bench}'s throwaway
 * persisted state folder, {@link PlaybackClock}'s base speed, {@link PhysicsWorker}, {@link GlTray}, start-up
 * failure handling, driver and launch-to-window logging, and the process exit status; the entire Roll UI is
 * assembled and closed inside {@link RollSession}.
 *
 * <p>{@link Main} launches it. Without Jolt's native or an OpenGL 3.3 core context it logs why, naming the
 * requirement and the detected renderer and driver (ADR-0002's fail-fast), shows the same in the failure panel,
 * and the process exits with {@link #STARTUP_FAILED} once the Player quits or closes the window. A failure later
 * in the session (spec §3.2 "Runtime failure") replaces the Tray with that panel, and the process then exits with
 * {@link #RUNTIME_FAILED} whether the Player clicks Quit or closes the window. With {@value SmokeTest#FLAG} it runs
 * the {@link SmokeTest} once the window is up, and either failure exits at once instead of waiting for Quit. With
 * the dev-only {@value Bench#FLAG} it runs the {@link Bench} instead, in the same way.
 */
public final class AndysDice extends Application {

    /** Exit status when Jolt or the GL context couldn't start. */
    static final int STARTUP_FAILED = 1;

    /** Exit status after a runtime failure ended the session (spec §3.2 "Runtime failure"). */
    static final int RUNTIME_FAILED = 3;

    private static final System.Logger LOG = System.getLogger(AndysDice.class.getName());

    private static final Host PRODUCTION = new Host() {
        @Override
        public PhysicsHandle startPhysics() {
            PhysicsWorker started = PhysicsWorker.start();
            return new PhysicsHandle() {
                @Override
                public RollController.PhysicsJobs jobs() {
                    return started::submit;
                }

                @Override
                public void close() {
                    started.close();
                }
            };
        }

        @Override
        public TrayHandle startTray(PlaybackClock clock, FailureGuard guard) {
            return new GlTrayHandle(GlTray.start(clock, guard));
        }

        @Override
        public void runMode(LaunchMode mode, RollSession session, TrayHandle tray, Duration launchToWindow,
                IntConsumer exit) {
            mode.run(session, ((GlTrayHandle) tray).glTray(), launchToWindow, exit);
        }
    };

    // Handed from Main to the instance JavaFX creates, and back: launch() returns only after the toolkit stops.
    private static volatile Instant launched = Instant.now();
    private static volatile FailureGuard failures = new FailureGuard(null);
    private static volatile int exitStatus;
    private static volatile Path dataFolder;
    private static volatile LaunchMode launchMode = LaunchMode.PLAYER;

    private final Host host;
    private LaunchMode mode = LaunchMode.PLAYER;
    private FailureGuard guard;
    /** Where {@link RollSession}'s persistence writes: the data folder, or the bench's throwaway folder. */
    private Path stateFolder;
    private PhysicsHandle worker;
    private TrayHandle glTray;
    private RollSession session;

    /** Created by {@link Application#launch}. */
    public AndysDice() {
        this(PRODUCTION);
    }

    /** Creates an instance with custom runtime boundaries, for headless lifecycle tests. */
    AndysDice(Host host) {
        this.host = Objects.requireNonNull(host, "host");
    }

    /**
     * Runs the application until it quits, on the calling thread.
     *
     * @param launchedAt when the process started, for the launch-to-window time in the log
     * @param data the data folder chosen for this run, where the persisted files live
     * @param launch what this run is for, from the command line {@link Main} has already checked
     * @param guard where failures that end the session go; it shows them in the failure panel once the window
     *     is up
     * @return the process's exit status
     */
    static int launch(Instant launchedAt, Path data, LaunchMode launch, FailureGuard guard) {
        configure(launchedAt, data, launch, guard);
        // No arguments for JavaFX: Main has checked the command line and handed over the mode it picked.
        Application.launch(AndysDice.class);
        return exitStatus;
    }

    /** Sets the launch parameters handed into {@link #start(Stage)} and resets the exit status to 0. */
    static void configure(Instant launchedAt, Path data, LaunchMode launch, FailureGuard guard) {
        launched = Objects.requireNonNull(launchedAt, "launchedAt");
        dataFolder = Objects.requireNonNull(data, "data");
        launchMode = Objects.requireNonNull(launch, "launch");
        failures = Objects.requireNonNull(guard, "guard");
        exitStatus = 0;
    }

    /** Returns the recorded process exit status. */
    static int exitStatus() {
        return exitStatus;
    }

    @Override
    public void start(Stage stage) {
        // The smoke test, the dev-only bench (#61) or the Player's app, as Main's checked command line picked it.
        mode = launchMode;
        guard = failures;
        // Neither hidden mode waits on a person: a failure exits at once.
        boolean unattended = mode.unattended();
        PlaybackClock clock = new PlaybackClock();
        // The base speed's one writer (#66). Fast-forward, installed in every mode, multiplies it by its own factor
        // and never writes it, so letting go of Shift returns an unattended run to this speed, not to real time.
        clock.setBaseSpeed(mode.speed());
        // The bench keeps its state in a throwaway folder, so its Rolls never join the Player's Roll History.
        try {
            stateFolder = host.openState(mode, dataFolder);
        } catch (IOException e) {
            // Only the bench makes a folder; without one it must not fall back to the Player's Roll History.
            throw new UncheckedIOException("Couldn't make the " + mode + " run's state folder", e);
        }

        PhysicsHandle startedWorker;
        TrayHandle startedTray;
        try {
            startedWorker = host.startPhysics();
            try {
                startedTray = host.startTray(clock, guard);
            } catch (Throwable e) {
                try {
                    startedWorker.close();
                } catch (Throwable closeFailure) {
                    e.addSuppressed(closeFailure);
                }
                throw e;
            }
        } catch (JoltStartupException | GlUnavailableException e) {
            // The message names what is missing; for GL, the 3.3 core requirement and the renderer, vendor and
            // version the driver reported (ADR-0002). The log has it, and so does the failure panel.
            LOG.log(Level.ERROR, "Start-up failed: " + e.getMessage(), e);
            // Set before the window opens: closing it is as much a way out as Quit, and exits non-zero too.
            exitStatus = STARTUP_FAILED;
            FailureScreen.startup(stage, Failure.startup(e, guard.logFile()), () -> quit(STARTUP_FAILED));
            if (unattended) {
                // The smoke test and the bench never wait on a person.
                quit(STARTUP_FAILED);
            }
            return;
        }

        worker = startedWorker;
        glTray = startedTray;
        LOG.log(Level.INFO, "Jolt Physics started; OpenGL context: " + glTray.driver() + "; shaders compiled");

        session = RollSession.prepare(stage, dataFolder, clock, glTray.surface(), worker.jobs())
                .stateFolder(stateFolder)
                .onFailure(guard, () -> quit(RUNTIME_FAILED), unattended)
                .open();

        Duration launchToWindow = Duration.between(launched, Instant.now());
        LOG.log(Level.INFO, "Window shown " + launchToWindow.toMillis() + " ms after launch");

        host.runMode(mode, session, glTray, launchToWindow, this::quit);
    }

    @Override
    public void stop() {
        // Preserves non-zero exit status when the Player closes the window via the OS close button after a runtime
        // failure (skipping the failure panel's Quit button).
        FailureGuard activeGuard = guard != null ? guard : failures;
        if (exitStatus == 0 && activeGuard != null && activeGuard.failure() != null) {
            exitStatus = RUNTIME_FAILED;
        }
        Throwable failure = null;
        RollSession activeSession = session;
        session = null;
        if (activeSession != null) {
            try {
                activeSession.close();
            } catch (Throwable t) {
                failure = t;
            }
        }
        Path activeStateFolder = stateFolder;
        stateFolder = null;
        if (activeStateFolder != null) {
            // After session.close() has flushed Persistence: the bench's throwaway folder goes now (the data folder
            // stays).
            try {
                host.closeState(mode, activeStateFolder);
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Couldn't delete " + activeStateFolder + ": " + e);
            } catch (Throwable t) {
                failure = record(failure, t);
            }
        }
        TrayHandle activeTray = glTray;
        glTray = null;
        if (activeTray != null) {
            try {
                activeTray.close();
            } catch (Throwable t) {
                failure = record(failure, t);
            }
        }
        PhysicsHandle activeWorker = worker;
        worker = null;
        if (activeWorker != null) {
            try {
                activeWorker.close();
            } catch (Throwable t) {
                failure = record(failure, t);
            }
        }
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
    }

    /** Stops the toolkit, so {@link #launch} returns and {@link Main} exits with {@code status}. */
    private void quit(int status) {
        exitStatus = status;
        host.exitToolkit();
    }

    private static Throwable record(Throwable existing, Throwable next) {
        if (existing == null) {
            return next;
        }
        existing.addSuppressed(next);
        return existing;
    }

    /** Runtime boundaries of {@link AndysDice} for physics, GL, launch-mode dispatch, and toolkit exit. */
    interface Host {

        PhysicsHandle startPhysics();

        TrayHandle startTray(PlaybackClock clock, FailureGuard guard);

        default Path openState(LaunchMode mode, Path dataFolder) throws IOException {
            return mode.openState(dataFolder);
        }

        default void closeState(LaunchMode mode, Path stateFolder) throws IOException {
            mode.closeState(stateFolder);
        }

        void runMode(LaunchMode mode, RollSession session, TrayHandle tray, Duration launchToWindow, IntConsumer exit);

        default void exitToolkit() {
            Platform.exit();
        }
    }

    /** Caller-owned physics worker handle managed by {@link AndysDice}. */
    interface PhysicsHandle extends AutoCloseable {

        RollController.PhysicsJobs jobs();

        @Override
        void close();
    }

    /** Caller-owned Tray handle managed by {@link AndysDice}. */
    interface TrayHandle extends AutoCloseable {

        TraySurface surface();

        GlDriver driver();

        @Override
        void close();
    }

    private record GlTrayHandle(GlTray glTray) implements TrayHandle {

        @Override
        public TraySurface surface() {
            return glTray;
        }

        @Override
        public GlDriver driver() {
            return glTray.driver();
        }

        @Override
        public void close() {
            glTray.close();
        }
    }
}
