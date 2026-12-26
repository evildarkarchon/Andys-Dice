package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.physics.JoltStartupException;
import io.github.evildarkarchon.andysdice.physics.PhysicsWorker;
import io.github.evildarkarchon.andysdice.render.GlUnavailableException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.System.Logger.Level;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;

/**
 * Andy's Dice: the thin JavaFX {@link Application} shell. It dispatches {@link LaunchMode}, owns {@link Bench}'s
 * throwaway persisted state folder, {@link PlaybackClock}'s base speed, {@link PhysicsWorker}, {@link GlTray},
 * start-up failure handling, driver and launch-to-window logging, and the process exit status; the entire Roll UI is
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

    // Handed from Main to the instance JavaFX creates, and back: launch() returns only after the toolkit stops.
    private static volatile Instant launched = Instant.now();
    private static volatile FailureGuard failures = new FailureGuard(null);
    private static volatile int exitStatus;
    private static volatile Path dataFolder;
    private static volatile LaunchMode launchMode = LaunchMode.PLAYER;

    private LaunchMode mode = LaunchMode.PLAYER;
    /** Where {@link RollSession}'s persistence writes: the data folder, or the bench's throwaway folder. */
    private Path stateFolder;
    private PhysicsWorker worker;
    private GlTray glTray;
    private RollSession session;

    /** Created by {@link Application#launch}. */
    public AndysDice() {}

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
        launched = Objects.requireNonNull(launchedAt, "launchedAt");
        dataFolder = Objects.requireNonNull(data, "data");
        launchMode = Objects.requireNonNull(launch, "launch");
        failures = Objects.requireNonNull(guard, "guard");
        exitStatus = 0;
        // No arguments for JavaFX: Main has checked the command line and handed over the mode it picked.
        Application.launch(AndysDice.class);
        return exitStatus;
    }

    @Override
    public void start(Stage stage) {
        // The smoke test, the dev-only bench (#61) or the Player's app, as Main's checked command line picked it.
        mode = launchMode;
        FailureGuard guard = failures;
        // Neither hidden mode waits on a person: a failure exits at once.
        boolean unattended = mode.unattended();
        PlaybackClock clock = new PlaybackClock();
        // The base speed's one writer (#66). Fast-forward, installed in every mode, multiplies it by its own factor
        // and never writes it, so letting go of Shift returns an unattended run to this speed, not to real time.
        clock.setBaseSpeed(mode.speed());
        // The bench keeps its state in a throwaway folder, so its Rolls never join the Player's Roll History.
        try {
            stateFolder = mode.openState(dataFolder);
        } catch (IOException e) {
            // Only the bench makes a folder; without one it must not fall back to the Player's Roll History.
            throw new UncheckedIOException("Couldn't make the " + mode + " run's state folder", e);
        }

        PhysicsWorker startedWorker;
        GlTray startedTray;
        try {
            startedWorker = PhysicsWorker.start();
            try {
                startedTray = GlTray.start(clock, guard);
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
            FailurePanel.startup(stage, Failure.startup(e, guard.logFile()), () -> quit(STARTUP_FAILED));
            if (unattended) {
                // The smoke test and the bench never wait on a person.
                quit(STARTUP_FAILED);
            }
            return;
        }

        worker = startedWorker;
        glTray = startedTray;
        LOG.log(Level.INFO, "Jolt Physics started; OpenGL context: " + glTray.driver() + "; shaders compiled");

        session = RollSession.prepare(stage, dataFolder, clock, glTray, worker::submit)
                .stateFolder(stateFolder)
                .onFailure(guard, () -> quit(RUNTIME_FAILED), unattended)
                .open();

        Duration launchToWindow = Duration.between(launched, Instant.now());
        LOG.log(Level.INFO, "Window shown " + launchToWindow.toMillis() + " ms after launch");

        switch (mode) {
            // Nothing drives the Player's app: the Player does.
            case PLAYER -> { }
            case SMOKE_TEST -> SmokeTest.run(session, this::quit);
            case BENCH -> Bench.run(session, glTray, launchToWindow, this::quit);
        }
    }

    @Override
    public void stop() {
        // Preserves non-zero exit status when the Player closes the window via the OS close button after a runtime
        // failure (skipping the failure panel's Quit button), and ensures a runtime failure beats any competing
        // unattended exit status.
        exitStatus = resolveExitStatus(exitStatus, failures);
        RollSession activeSession = session;
        session = null;
        Path activeStateFolder = stateFolder;
        stateFolder = null;
        GlTray activeTray = glTray;
        glTray = null;
        PhysicsWorker activeWorker = worker;
        worker = null;
        Shutdown.run(
                activeSession != null ? activeSession::close : null,
                activeStateFolder != null ? () -> closeStateFolder(activeStateFolder) : null,
                activeTray != null ? activeTray::close : null,
                activeWorker != null ? activeWorker::close : null);
    }

    private void closeStateFolder(Path folder) {
        // After session.close() has flushed Persistence: the bench's throwaway folder goes now (the data folder stays).
        try {
            mode.closeState(folder);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Couldn't delete " + folder + ": " + e);
        }
    }

    /**
     * Resolves the process exit status against any runtime failure recorded by {@code guard}: once a runtime failure
     * is on record, {@link #RUNTIME_FAILED} wins over every status except {@link #STARTUP_FAILED}.
     *
     * @param recordedStatus the exit status recorded so far
     * @param guard the session's failure guard
     * @return the exit status the process should leave with
     */
    static int resolveExitStatus(int recordedStatus, FailureGuard guard) {
        Objects.requireNonNull(guard, "guard");
        return recordedStatus != STARTUP_FAILED && guard.failure() != null ? RUNTIME_FAILED : recordedStatus;
    }

    /**
     * Stops the toolkit so {@link #launch} returns and {@link Main} exits with the resolved status: {@code status},
     * unless a runtime failure is already on record (which overrides every status except {@link #STARTUP_FAILED}).
     *
     * @param status the exit status requested by the caller
     */
    private void quit(int status) {
        exitStatus = resolveExitStatus(exitStatus == STARTUP_FAILED ? STARTUP_FAILED : status, failures);
        Platform.exit();
    }
}
