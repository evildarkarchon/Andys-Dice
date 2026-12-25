package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.render.HeadlessPlatform;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.Pane;
import javafx.scene.layout.VBox;
import javafx.scene.robot.Robot;
import javafx.stage.PopupWindow;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/**
 * The one base class of the Roll UI's headless tests (ADR-0011). Each test gets the real app window, assembled through
 * {@link RollSession#prepare} around the real Layout C {@link RollUi}, wired to the real {@code core} pipeline
 * (parser, {@code ThrowPlanner}, evaluator), with real multi-adapter stand-ins:
 * <ul>
 *   <li>the fake simulator ({@link ScriptedSimulator}) in place of Jolt, run by {@link HeldPhysics} on the JavaFX
 *       thread as soon as a Roll is submitted (call {@code physics.setHolding(true)} to keep it pre-simulating);</li>
 *   <li>the stand-in tray ({@link StandInTray}) in place of the GL renderer behind the Tray seam, reporting Throw
 *       phases, Looks, Quality Presets, and rest on the injected clock;</li>
 *   <li>the injected playback clock ({@link #clock}), which only {@link #advance} moves: tests never sleep and
 *       JavaFX's own pulse never plays a Roll ({@link HandPulses});</li>
 *   <li>the silent audio sink ({@link SilentAudioSink}), so tests never touch the OS sound device unless overridden
 *       via {@link #configureSession}.</li>
 * </ul>
 * Face Values come from {@link #faces}: script the ones a test checks ({@code faces.then(1, 4, 5)}) before it
 * rolls; any draw past the script comes from a fixed seed.
 *
 * <p>Persisted state, Look, Settings, History, Saved Rolls, sound, and window geometry are all assembled by
 * {@link RollSession} over {@link #dataFolder}, dated by {@link #wallClock}. Subclasses that seed persisted settings
 * or Player Files before start-up override {@link #autoOpen()} to return {@code false}, write their fixture files, and
 * call {@link #openApp()} once; subclasses that customize session options or adapters override
 * {@link #configureSession(RollSession.Opener)}. {@link #restartApp()} closes the window and session, then opens the
 * app again on the same folder, wall clock, and Face Value script, as the next run would.
 *
 * <p><b>The headless flags are {@link HeadlessPlatform}'s.</b> This class starts the toolkit through it, once per
 * test JVM, on {@code glass.platform=Headless} and Prism's {@code sw} pipeline, as render's tests do; that render class
 * is the one owner of those flags (ADR-0011). If a JavaFX update breaks or removes the headless platform, delete the
 * two properties there and the same tests run in real windows on the Windows runner. This class also points the
 * data-folder override property ({@value #DATA_FOLDER_PROPERTY}) at a fresh temp folder for every test, so nothing a
 * test persists survives it.
 *
 * <p><b>Threads.</b> JUnit runs on its own thread; everything touching JavaFX goes through {@link #onFx} (or
 * {@link #fromFx} for a result), which runs on the JavaFX Application Thread and waits. Work the app posts with
 * {@code Platform.runLater} (a pre-simulated Roll arriving, for one) runs before the next {@code onFx} block, so
 * successive blocks see it. No GL is used, so these tests run in both CI jobs; a test that needs GL
 * ({@code WalkingSkeletonTest}) is {@code gl}-tagged and uses only the static helpers.
 */
abstract class HeadlessUiTest {

    /**
     * The app's data-folder override system property (spec §3.6, ADR-0007), which {@link DataFolder} reads.
     * Set by this class, never by a test.
     */
    static final String DATA_FOLDER_PROPERTY = DataFolder.OVERRIDE_PROPERTY;

    /** One 60 Hz frame, the step {@link #advance} plays in. */
    static final double FRAME = 1.0 / 60;

    /** How long {@link #onFx} waits for the JavaFX thread before failing the test. */
    private static final Duration FX_TIMEOUT = Duration.ofSeconds(30);

    /** The longest {@link #playToRest} plays before giving up: far past any scripted chain. */
    private static final double PLAY_LIMIT_SECONDS = 120;

    /** A fresh data folder for this test; JUnit deletes it afterwards. */
    @TempDir
    Path dataFolder;

    /** The injected playback clock; only {@link #advance} moves it. */
    protected PlaybackClock clock;
    /** The fake simulator the planner throws with. */
    protected ScriptedSimulator simulator;
    /** Runs pre-simulation on the JavaFX thread; not holding unless a test says so. */
    protected HeldPhysics physics;
    /** The Face Values drawn, scripted first and seeded after. */
    protected ScriptedRandom faces;
    /** What advances the clock in the app; here it only records whether playback wants pulses. */
    protected HandPulses pulses;
    /** The stand-in tray. */
    protected StandInTray tray;
    /** The app under test: controller and Roll UI. */
    protected RollSession session;
    /** The app window. */
    protected Stage stage;
    /**
     * The wall clock the Roll History stamps Rolls with and dates its day headers by (#55): 2026-10-25 12:00 UTC
     * at the start of every test, in UTC, and moved only by the test.
     */
    protected SettableClock wallClock;

    /** Where every test's wall clock starts: a Sunday. */
    static final Instant WALL_CLOCK_START = Instant.parse("2026-10-25T12:00:00Z");

    private String previousDataFolder;
    private Robot robot;
    /** The Roll's state snapshot published last; read and written on the JavaFX thread. */
    private RollState rollState;

    /**
     * Starts JavaFX once per test JVM on its built-in headless platform, if no test has yet. Safe to call from any
     * test class, including ones that don't extend this one.
     */
    @BeforeAll
    static void startToolkit() {
        // The headless choice itself (ADR-0011) is HeadlessPlatform's, shared with render's tests.
        HeadlessPlatform.start();
    }

    /**
     * Whether {@link #openApp()} runs automatically before each test. Override to return {@code false} in tests that
     * seed persisted settings or Player Files before start-up, then call {@link #openApp()} once after writing those
     * fixtures.
     *
     * @return {@code true} by default
     */
    protected boolean autoOpen() {
        return true;
    }

    /**
     * Returns the {@link RollController.PhysicsJobs} passed to {@link RollSession#prepare}. Override in subclasses that
     * need a custom physics seam (for example, a synchronous throw from {@code submit}).
     *
     * @return the physics seam; {@link #physics} by default
     */
    protected RollController.PhysicsJobs physicsJobs() {
        return physics;
    }

    /**
     * Customizes the {@link RollSession.Opener} after headless defaults have been installed and before
     * {@link RollSession.Opener#open()} runs. Runs on the JavaFX Application Thread with {@link #clock},
     * {@link #simulator}, {@link #physics}, {@link #faces}, {@link #pulses}, {@link #tray}, and {@link #stage}
     * already initialized.
     *
     * @param opener the opener to configure
     * @throws Exception if configuring the session fails
     */
    protected void configureSession(RollSession.Opener opener) throws Exception {
        // Default: headless stand-ins with no extra configuration.
    }

    /** Sets up the isolated data folder and clocks, and opens the app when {@link #autoOpen()} is {@code true}. */
    @BeforeEach
    final void setUpApp() throws Exception {
        previousDataFolder = System.setProperty(DATA_FOLDER_PROPERTY, dataFolder.toString());
        wallClock = new SettableClock(WALL_CLOCK_START, ZoneOffset.UTC);
        faces = new ScriptedRandom().orElse(new SplittableRandom(48));
        if (autoOpen()) {
            openApp();
        }
    }

    /**
     * Builds the app's pieces through {@link RollSession#prepare} and opens its window over {@link #dataFolder}.
     *
     * @throws Exception if the JavaFX thread failed or timed out
     */
    protected final void openApp() throws Exception {
        if (session != null) {
            throw new IllegalStateException("App is already open; call restartApp() instead");
        }
        clock = new PlaybackClock();
        simulator = new ScriptedSimulator();
        physics = new HeldPhysics(simulator);
        physics.setHolding(false);
        pulses = new HandPulses();
        Generators generators = new Generators(faces, new SplittableRandom(7), new SplittableRandom(9));
        onFx(() -> {
            tray = new StandInTray(clock);
            stage = new Stage();
            RollSession.Opener opener = RollSession.prepare(stage, dataFolder, clock, tray, physicsJobs())
                    .adapters(a -> a.withPulses(pulses)
                            .withGenerators(generators)
                            .withWallClock(wallClock)
                            .withAudio(SilentAudioSink::open));
            configureSession(opener);
            session = opener.open();
            // Tests read the Roll's state as it is published, not by asking the controller.
            rollState = session.controller().state();
            session.controller().addStateListener(published -> rollState = published);
        });
        // The window's size reaches the scene's layout on a pulse; start every test from that laid-out window.
        pulse(stage.getScene());
    }

    /**
     * Closes the window and session, as quitting the app does, then opens the app again on the same data folder, wall
     * clock, and Face Value script, as the next run would: whatever was persisted is loaded again, and a Roll still
     * under way is lost.
     *
     * @throws Exception if the JavaFX thread failed or timed out
     */
    protected final void restartApp() throws Exception {
        close();
        openApp();
    }

    /**
     * Waits for JavaFX to run one pulse over a scene: CSS, layout (a new window or scene size included) and
     * rendering, as the toolkit does after any change. This waits on the toolkit, never on playback, which only
     * {@link #advance} moves.
     *
     * @param scene a showing scene
     * @throws Exception if the JavaFX thread failed, or no pulse ran within 30 s
     */
    static void pulse(Scene scene) throws Exception {
        CompletableFuture<Void> pulsed = new CompletableFuture<>();
        Runnable listener = () -> pulsed.complete(null);
        onFx(() -> {
            scene.addPostLayoutPulseListener(listener);
            Platform.requestNextPulse();
        });
        try {
            pulsed.get(FX_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } finally {
            // Removed afterwards, not from inside the pulse that is calling it.
            onFx(() -> scene.removePostLayoutPulseListener(listener));
        }
    }

    /** Closes the window and the writer, and restores the data-folder property. */
    @AfterEach
    final void closeApp() throws Exception {
        try {
            close();
        } finally {
            if (previousDataFolder == null) {
                System.clearProperty(DATA_FOLDER_PROPERTY);
            } else {
                System.setProperty(DATA_FOLDER_PROPERTY, previousDataFolder);
            }
        }
    }

    /** Closes the window, then the session (saving geometry, flushing persistence, and closing sound). */
    private void close() throws Exception {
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

    /**
     * Returns the Roll UI under test.
     *
     * @return the window's Layout C root
     */
    protected final RollUi ui() {
        return session.ui();
    }

    /**
     * Returns the session's Notice service via {@link RollSession#probe()}.
     *
     * @return the Notices behind the bell
     */
    protected final Notices notices() {
        return session.probe().notices();
    }

    /**
     * Returns the Roll Expression entry wiring via {@link RollSession#probe()}.
     *
     * @return the session's RollEntry
     */
    protected final RollEntry entry() {
        return session.probe().entry();
    }

    /**
     * Returns the installed History tab via {@link RollSession#probe()}.
     *
     * @return the History tab
     */
    protected final HistoryTab history() {
        return session.probe().history();
    }

    /**
     * Returns the installed Saved tab via {@link RollSession#probe()}.
     *
     * @return the Saved tab
     */
    protected final SavedTab saved() {
        return session.probe().saved();
    }

    /**
     * Returns the installed Look tab via {@link RollSession#probe()}.
     *
     * @return the Look tab
     */
    protected final LookTab look() {
        return session.probe().look();
    }

    /**
     * Returns the installed Quality Preset chooser via {@link RollSession#probe()}.
     *
     * @return the Quality Preset chooser
     */
    protected final QualityPresetChooser qualityPreset() {
        return session.probe().qualityPreset();
    }

    /**
     * Returns the installed Sound settings section via {@link RollSession#probe()}.
     *
     * @return the Sound settings section
     */
    protected final SoundSettings soundSettings() {
        return session.probe().soundSettings();
    }

    /** Flushes queued persistence writes to disk via {@link RollSession#probe()}. */
    protected final void flushPersistence() {
        session.probe().flushPersistence().run();
    }

    /**
     * Returns whether the session's sound output is currently muted via {@link RollSession#probe()}.
     *
     * @return {@code true} if muted
     */
    protected final boolean soundMuted() {
        return session.probe().soundMuted().getAsBoolean();
    }

    /**
     * Returns the session's sound output linear volume (0 to 1) via {@link RollSession#probe()}.
     *
     * @return the linear volume
     */
    protected final double soundVolume() {
        return session.probe().soundVolume().getAsDouble();
    }

    /**
     * Tells whether {@code section} is mounted in the Settings tab's {@link SettingsPane}. Call it on the JavaFX
     * thread.
     *
     * @param section the section node to check
     * @return {@code true} if present in the Settings tab
     */
    protected final boolean isInSettingsTab(Node section) {
        SettingsPane pane = settingsPane(ui());
        return pane != null && pane.getChildren().contains(section);
    }

    /**
     * Returns the {@link SettingsPane} mounted inside {@code ui}'s Settings tab scroll pane, or {@code null} if none
     * is installed. Call it on the JavaFX thread.
     *
     * @param ui the Roll UI
     * @return the installed Settings pane, or {@code null}
     */
    static SettingsPane settingsPane(RollUi ui) {
        Pane content = (Pane) ui.settingsTab().getContent();
        return content.getChildren().stream()
                .filter(ScrollPane.class::isInstance)
                .map(child -> ((ScrollPane) child).getContent())
                .filter(SettingsPane.class::isInstance)
                .map(SettingsPane.class::cast)
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the section headings in {@code ui}'s Settings tab in display order. Call it on the JavaFX thread.
     *
     * @param ui the Roll UI
     * @return the Settings section headings, top to bottom
     */
    static List<String> settingsHeadings(RollUi ui) {
        SettingsPane pane = settingsPane(ui);
        if (pane == null) {
            return List.of();
        }
        return pane.getChildren().stream()
                .map(section -> ((Label) ((VBox) section).getChildren().getFirst()).getText())
                .toList();
    }

    /**
     * Returns the Roll's state as the app last published it: the snapshot everything that follows a Roll listens to.
     * Call it on the JavaFX thread (inside {@link #fromFx}).
     *
     * @return the snapshot published last, or the first one if nothing has changed yet
     */
    protected final RollState rollState() {
        return rollState;
    }

    /**
     * Adds a listener to the Roll's state snapshots, as the app's own followers of a Roll (the Roll History, the dice
     * sound) do. Call it on the JavaFX thread.
     *
     * @param listener told every snapshot published from now on
     */
    protected final void addRollStateListener(Consumer<RollState> listener) {
        session.controller().addStateListener(listener);
    }

    /**
     * Returns the Queued Roll as the Player sees it: the expression on the "next: …" chip at the end of the toolbar.
     * Call it from the test thread.
     *
     * @return the Queued Roll's expression, stripped as the chip shows it, or empty while the chip is hidden
     * @throws Exception if the JavaFX thread failed or timed out
     */
    protected final Optional<String> queuedRoll() throws Exception {
        return fromFx(() -> {
            Label chip = entry().nextChip();
            return chip.isVisible()
                    ? Optional.of(chip.getText().substring(RollEntry.NEXT_PREFIX.length()))
                    : Optional.<String>empty();
        });
    }

    /**
     * Returns the public JavaFX robot for this test, made on first use. Call it on the JavaFX thread (inside
     * {@link #onFx}). Its key and mouse input goes to the focused window, as a Player's would.
     *
     * @return the robot
     */
    protected final Robot robot() {
        if (robot == null) {
            robot = new Robot();
        }
        return robot;
    }

    /**
     * Presses Enter in the Roll Expression box, as the Player does to roll. Call it on the JavaFX thread.
     */
    protected final void pressEnterInBox() {
        ui().expressionBox().fireEvent(
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
    }

    /**
     * Types an expression into an empty box and presses Enter, then lets the pre-simulated Roll arrive, so the
     * next {@link #advance} plays it. Call it from the test thread.
     *
     * @param expression the Roll Expression to roll
     * @throws Exception if the JavaFX thread failed or timed out
     */
    protected final void roll(String expression) throws Exception {
        onFx(() -> {
            ui().expressionBox().setText(expression);
            pressEnterInBox();
        });
        // The planned Roll comes back through Platform.runLater; this block runs after it.
        onFx(() -> {});
    }

    /**
     * Plays the clock forward in 60 Hz frames, as JavaFX's pulse would, on the JavaFX thread.
     *
     * @param seconds how much real time to play, rounded up to whole frames. The playback time is the same at the
     *     default ×1, and that many seconds times the clock's speed otherwise
     * @throws Exception if the JavaFX thread failed or timed out
     */
    protected final void advance(double seconds) throws Exception {
        onFx(() -> {
            for (double played = 0; played < seconds - 1e-9; played += FRAME) {
                clock.advance(FRAME);
            }
        });
    }

    /**
     * Plays frame by frame until no Roll is under way: the last Throw is at rest and its result shown, or the Roll
     * failed.
     *
     * @throws Exception if the JavaFX thread failed or timed out
     * @throws AssertionError if the Roll is still under way after two minutes of playback
     */
    protected final void playToRest() throws Exception {
        onFx(() -> {
            double start = clock.time();
            while (rollState().underWay() && clock.time() - start < PLAY_LIMIT_SECONDS) {
                clock.advance(FRAME);
            }
        });
        if (fromFx(() -> rollState().underWay())) {
            throw new AssertionError("the Roll was still under way after " + PLAY_LIMIT_SECONDS + " s of playback");
        }
    }

    /**
     * Returns every popup window showing now (the parse-error popup, a list popup, and so on), tooltips left out
     * since a robot's mouse can raise one by chance. Popups are windows of their own, so a scene snapshot or a
     * lookup in the main window never finds them. Call it on the JavaFX thread.
     *
     * @return the showing popups, in JavaFX's window order
     */
    static List<PopupWindow> showingPopups() {
        return Window.getWindows().stream()
                .filter(window -> window instanceof PopupWindow && !(window instanceof Tooltip) && window.isShowing())
                .map(PopupWindow.class::cast)
                .toList();
    }

    /** Code run on the JavaFX thread that may throw. */
    @FunctionalInterface
    interface FxAction {
        /**
         * Runs the action.
         *
         * @throws Exception whatever it throws
         */
        void run() throws Exception;
    }

    /**
     * Runs {@code task} on the JavaFX Application Thread and waits for its result.
     *
     * @param task what to run
     * @param <T> the result type
     * @return the task's result
     * @throws Exception whatever the task threw, or a timeout after 30 s
     */
    static <T> T fromFx(Callable<T> task) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                result.complete(task.call());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        try {
            return result.get(FX_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            // Rethrow what the task threw, so an assertion inside a block fails the test as itself.
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw e;
        }
    }

    /**
     * Runs {@code task} on the JavaFX Application Thread and waits for it.
     *
     * @param task what to run
     * @throws Exception whatever the task threw, or a timeout
     */
    static void onFx(FxAction task) throws Exception {
        fromFx(() -> {
            task.run();
            return null;
        });
    }

    /**
     * Polls {@code condition} on the JavaFX Application Thread until it holds. This waits on other threads (the
     * physics worker and the render thread of a {@code gl} test), never on playback, which tests advance by hand.
     *
     * @param condition what to wait for; evaluated on the JavaFX thread
     * @param timeout how long to wait
     * @return whether the condition held within the timeout
     * @throws Exception if evaluating the condition failed
     */
    static boolean await(BooleanSupplier condition, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (fromFx(condition::getAsBoolean)) {
                return true;
            }
            // A poll, not a wait on time: the condition is any state another thread changes (the failure guard's
            // panel, the physics worker, the audio thread, a gl test's render thread), with no completion signal of its own to block
            // on. Playback never waits here; tests advance it by hand.
            Thread.sleep(5);
        }
        return false;
    }
}
