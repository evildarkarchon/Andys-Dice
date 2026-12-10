package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.core.facevalue.FaceValueGenerator;
import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.core.tray.BuiltInTrays;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import io.github.evildarkarchon.andysdice.sound.AudioSink;
import io.github.evildarkarchon.andysdice.sound.ImpactObserver;
import io.github.evildarkarchon.andysdice.sound.LineSink;
import io.github.evildarkarchon.andysdice.sound.SoundOutput;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleSupplier;
import java.util.function.LongSupplier;
import java.util.function.UnaryOperator;
import javafx.application.Platform;
import javafx.stage.Stage;

/**
 * The single Roll UI assembly module: owns the full internal assembly order of Layout C ({@link RollUi}), its
 * {@link RollController}, persistence, settings, tabs, sound output, window opening, runtime-failure handling, and
 * idempotent ordered shutdown, while staying GL-free, Jolt-free, and {@code LaunchMode}-free.
 *
 * <p>Callers open a session through {@link #prepare(Stage, Path, PlaybackClock, TraySurface,
 * RollController.PhysicsJobs)}, configure any production options or multi-adapter overrides on the single-use
 * {@link Opener}, and call {@link Opener#open()}. Closing the session ({@link #close()}) saves window geometry,
 * closes {@link Persistence} (flushing queued writes), and closes {@link SoundOutput} in strict order without closing
 * caller-owned resources ({@link Stage}, {@link TraySurface}, or the physics worker).
 *
 * <p>Thread contract: {@link #prepare}, {@link Opener}, {@link Opener#open()}, accessors, {@link #probe()}, and
 * {@link #close()} run on the JavaFX Application Thread ({@link Notices#post} remains safe from any thread).
 */
final class RollSession implements AutoCloseable {

    private final RollController controller;
    private final RollUi ui;
    private final Notices notices;
    private final RollEntry entry;
    private final FastForward fastForward;
    private final Persistence persistence;
    private final SoundOutput sound;
    private final WindowGeometry.Tracker geometry;
    private final Probe probe;
    private boolean closed;

    /**
     * Begins preparing a Roll UI session with production defaults baked in.
     *
     * @param stage the window to open around the Roll UI (caller-owned; never closed by {@link #close()})
     * @param dataFolder where Player Files live, and the default persisted state folder
     * @param clock the playback clock
     * @param tray the Tray seam (caller-owned; never closed by {@link #close()})
     * @param physics where pre-simulation runs (caller-owned; guarded by {@link FailureGuard#reporting})
     * @return a single-use opener with production defaults
     * @throws NullPointerException if any argument is null
     */
    static Opener prepare(Stage stage, Path dataFolder, PlaybackClock clock, TraySurface tray,
            RollController.PhysicsJobs physics) {
        return new Opener(stage, dataFolder, clock, tray, physics);
    }

    private RollSession(RollController controller, RollUi ui, Notices notices, RollEntry entry, FastForward fastForward,
            Persistence persistence, SoundOutput sound, WindowGeometry.Tracker geometry, Probe probe) {
        this.controller = controller;
        this.ui = ui;
        this.notices = notices;
        this.entry = entry;
        this.fastForward = fastForward;
        this.persistence = persistence;
        this.sound = sound;
        this.geometry = geometry;
        this.probe = probe;
    }

    /**
     * Wires a Roll UI and its controller.
     *
     * @param clock the playback clock, advanced by {@code pulses} in the app and by hand in tests
     * @param pulses what advances the clock while a Roll plays; the controller starts and stops it
     * @param physics where pre-simulation runs
     * @param fxThread runs pre-simulation results on the JavaFX thread ({@code Platform::runLater})
     * @param generators the Face Value and Release generators (sound variation is for the mixer)
     * @param throwInto the chosen Tray (ADR-0010), whose shape and materials every Throw is simulated in
     * @param tray where the Roll is drawn, and the node Layout C shows it in
     */
    RollSession(PlaybackClock clock, Pulses pulses, RollController.PhysicsJobs physics, Executor fxThread,
            Generators generators, Tray throwInto, TraySurface tray) {
        this(clock, pulses, physics, fxThread, generators, throwInto, tray, new Notices());
    }

    /**
     * Wires a Roll UI and its controller around the app's one Notice service, made before the session so that what
     * start-up posts (a settings file set aside, #54) shows behind the same bell.
     *
     * @param clock the playback clock
     * @param pulses what advances the clock while a Roll plays
     * @param physics where pre-simulation runs
     * @param fxThread runs pre-simulation results on the JavaFX thread
     * @param generators the Face Value and Release generators
     * @param throwInto the chosen Tray
     * @param tray where the Roll is drawn
     * @param notices the app's Notices, which the bell shows
     */
    RollSession(PlaybackClock clock, Pulses pulses, RollController.PhysicsJobs physics, Executor fxThread,
            Generators generators, Tray throwInto, TraySurface tray, Notices notices) {
        this.notices = Objects.requireNonNull(notices, "notices");
        Objects.requireNonNull(pulses, "pulses");
        Objects.requireNonNull(generators, "generators");
        Objects.requireNonNull(tray, "tray");
        // The controller talks to the Tray directly; what follows a Roll hears of it from its state snapshots.
        controller = new RollController(clock, pulses, physics, fxThread,
                new FaceValueGenerator(generators.faceValues()), generators.releases(), throwInto, tray);
        ui = new RollUi(tray.node());
        // The strip is the first to hear of each status; the Roll History, the dice sound and the rest follow it.
        ui.showStatus(controller.state().status());
        controller.addStateListener(RollState.statusChanges(ui::showStatus));
        NoticeBell.attach(ui.bell(), notices);
        // Enter and the Roll button go through entry (#50): errors on Enter, then roll or queue.
        entry = new RollEntry(ui, controller);
        // Ctrl+1 to Ctrl+4, Ctrl+L and Ctrl+R (#62); Ctrl+S is the Saved tab's.
        KeyboardMap.install(ui);
        // Shift held alone speeds the clock up (#51); everything that plays follows the clock.
        fastForward = new FastForward(clock);
        fastForward.install(ui);
        this.persistence = null;
        this.sound = null;
        this.geometry = null;
        this.probe = null;
    }

    /**
     * Returns Fast-forward, which speeds the playback clock up while Shift is held alone.
     *
     * @return the session's Fast-forward
     */
    FastForward fastForward() {
        return fastForward;
    }

    /**
     * Returns the roll controller.
     *
     * @return the controller Enter and the Roll button roll through, whose {@link RollState} snapshots everything
     *     that follows a Roll listens to ({@link RollController#addStateListener})
     */
    RollController controller() {
        return controller;
    }

    /**
     * Returns the window content.
     *
     * @return the Layout C root
     */
    RollUi ui() {
        return ui;
    }

    /**
     * Returns the app's Notice service, whose Notices the bell shows. Post to it from any thread.
     *
     * @return the Notices
     */
    Notices notices() {
        return notices;
    }

    /**
     * Returns entry in the box: the error popup, the Queued Roll and its chip.
     *
     * @return the entry wiring Enter and the Roll button go through
     */
    RollEntry entry() {
        return entry;
    }

    /**
     * Returns the test probe exposing session views and read-only sound/flush handles without leaking internal
     * lifecycle owners ({@link Persistence}, {@link SoundOutput}, {@link SettingsStore}, {@link SettingsPane}, or
     * {@link FastForward}).
     *
     * @return the session's immutable probe
     * @throws IllegalStateException if this session was not opened via {@link #prepare}
     */
    Probe probe() {
        if (probe == null) {
            throw new IllegalStateException("Probe is only available on sessions opened via RollSession.prepare");
        }
        return probe;
    }

    /**
     * Fills the Look tab (#57) and sets the stored look through the controller. Each pick there is set through the
     * controller too, which draws it on the Tray under the mid-Roll Look rule ({@link RollController#setLook}) and
     * throws the next Roll into its Tray.
     *
     * @param catalogue the Dice Sets and Trays read at start-up, and the Player Files skipped
     * @param settings the live settings holding the choices
     * @return the tab's content, already in the Look tab
     */
    LookTab attachLook(LookCatalogue catalogue, SettingsStore settings) {
        LookTab look = new LookTab(catalogue, settings, controller::setLook);
        ui.lookTab().setContent(look.node());
        return look;
    }

    /**
     * Shuts down session-owned resources in strict order on the JavaFX Application Thread: saves window geometry,
     * closes {@link Persistence} (flushing queued writes), then closes {@link SoundOutput}. Never closes caller-owned
     * {@link Stage}, {@link TraySurface}, or the physics worker. Safe and idempotent when called more than once.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        Throwable failure = null;
        if (geometry != null) {
            try {
                geometry.save();
            } catch (Throwable t) {
                failure = t;
            }
        }
        if (persistence != null) {
            try {
                persistence.close();
            } catch (Throwable t) {
                failure = record(failure, t);
            }
        }
        if (sound != null) {
            try {
                sound.close();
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

    private static Throwable record(Throwable existing, Throwable next) {
        if (existing == null) {
            return next;
        }
        existing.addSuppressed(next);
        return existing;
    }

    private static void closeQuietly(AutoCloseable resource, Throwable failure) {
        try {
            resource.close();
        } catch (Throwable closeFailure) {
            failure.addSuppressed(closeFailure);
        }
    }

    /**
     * Single-use opener returned by {@link RollSession#prepare}. Holds production defaults until overridden and runs
     * the unified 15-step Roll UI assembly once in {@link #open()}.
     */
    static final class Opener {

        private final Stage stage;
        private final Path dataFolder;
        private final PlaybackClock clock;
        private final TraySurface tray;
        private final RollController.PhysicsJobs physics;
        private Path stateFolder;
        private FailureGuard failures = new FailureGuard(null);
        private Runnable onQuit = () -> {};
        private boolean unattended;
        private Adapters adapters = Adapters.LIVE;
        private boolean opened;

        private Opener(Stage stage, Path dataFolder, PlaybackClock clock, TraySurface tray,
                RollController.PhysicsJobs physics) {
            this.stage = Objects.requireNonNull(stage, "stage");
            this.dataFolder = Objects.requireNonNull(dataFolder, "dataFolder");
            this.clock = Objects.requireNonNull(clock, "clock");
            this.tray = Objects.requireNonNull(tray, "tray");
            this.physics = Objects.requireNonNull(physics, "physics");
            this.stateFolder = this.dataFolder;
        }

        /**
         * Overrides where {@link Persistence} reads and writes persisted state (settings, Roll History, and Saved
         * Rolls), while {@code dataFolder} continues to supply Player Files.
         *
         * @param stateFolder the persisted state folder
         * @return this opener
         * @throws NullPointerException if {@code stateFolder} is null
         * @throws IllegalStateException if {@link #open()} has already been called
         */
        Opener stateFolder(Path stateFolder) {
            Objects.requireNonNull(stateFolder, "stateFolder");
            ensureNotOpened();
            this.stateFolder = stateFolder;
            return this;
        }

        /**
         * Configures interactive runtime-failure handling ({@code unattended = false}).
         *
         * @param failures where runtime failures are reported and observed
         * @param onQuit invoked when the Player clicks Quit on the failure panel
         * @return this opener
         * @throws NullPointerException if {@code failures} or {@code onQuit} is null
         * @throws IllegalStateException if {@link #open()} has already been called
         */
        Opener onFailure(FailureGuard failures, Runnable onQuit) {
            return onFailure(failures, onQuit, false);
        }

        /**
         * Configures runtime-failure handling.
         *
         * @param failures where runtime failures are reported and observed
         * @param onQuit invoked when the Player clicks Quit, or immediately on failure when {@code unattended} is true
         * @param unattended {@code true} to invoke {@code onQuit} immediately on failure without waiting for Quit
         * @return this opener
         * @throws NullPointerException if {@code failures} or {@code onQuit} is null
         * @throws IllegalStateException if {@link #open()} has already been called
         */
        Opener onFailure(FailureGuard failures, Runnable onQuit, boolean unattended) {
            Objects.requireNonNull(failures, "failures");
            Objects.requireNonNull(onQuit, "onQuit");
            ensureNotOpened();
            this.failures = failures;
            this.onQuit = onQuit;
            this.unattended = unattended;
            return this;
        }

        /**
         * Customizes multi-adapter seams by transforming the current {@link Adapters}. Successive calls compose in
         * order.
         *
         * @param customize returns the updated adapters
         * @return this opener
         * @throws NullPointerException if {@code customize} or its return value is null
         * @throws IllegalStateException if {@link #open()} has already been called
         */
        Opener adapters(UnaryOperator<Adapters> customize) {
            Objects.requireNonNull(customize, "customize");
            ensureNotOpened();
            this.adapters = Objects.requireNonNull(customize.apply(this.adapters), "adapters");
            return this;
        }

        /**
         * Executes the unified 15-step Roll UI assembly once and returns the open {@link RollSession}. If assembly
         * fails partway through, any already-started internal resources ({@link Persistence} and {@link SoundOutput})
         * are closed before the failure is rethrown.
         *
         * @return the open session
         * @throws IllegalStateException if called more than once on this opener
         */
        RollSession open() {
            ensureNotOpened();
            opened = true;

            // 1. Create Notices.
            Notices notices = new Notices();
            // 2. Create Persistence(stateFolder, notices::post) and SettingsStore(persistence).
            Persistence persistence = new Persistence(stateFolder, notices::post);
            SoundOutput sound = null;
            try {
                SettingsStore settings = new SettingsStore(persistence);

                // 3. Create RollController with playback clock, Pulses, guarded physics, Platform::runLater,
                // FaceValueGenerator and Release generator from Generators, BuiltInTrays.defaultTray(), and tray.
                Pulses pulses = adapters.resolvePulses(clock);
                Generators generators = adapters.resolveGenerators();
                Clock wallClock = adapters.resolveWallClock();
                RollController controller = new RollController(clock, pulses, failures.reporting(physics),
                        Platform::runLater, new FaceValueGenerator(generators.faceValues()), generators.releases(),
                        BuiltInTrays.defaultTray(), tray);

                // 4. Attach session to tray before any Roll can be submitted.
                tray.attachSession(() -> !controller.state().underWay(), notices::post);

                // 5. Create RollUi(tray.node()), show initial status, and register result-strip listener FIRST.
                RollUi ui = new RollUi(tray.node());
                ui.showStatus(controller.state().status());
                controller.addStateListener(RollState.statusChanges(ui::showStatus));

                // 6. Attach NoticeBell, create RollEntry, install KeyboardMap, create and install FastForward.
                NoticeBell.attach(ui.bell(), notices);
                RollEntry entry = new RollEntry(ui, controller);
                KeyboardMap.install(ui);
                FastForward fastForward = new FastForward(clock);
                fastForward.install(ui);

                // 7. Explicitly install SettingsPane.
                SettingsPane settingsPane = SettingsPane.install(ui);

                // 8. Attach QualityPresetChooser FIRST to SettingsPane.
                QualityPresetChooser qualityPreset = QualityPresetChooser.attach(settingsPane, settings,
                        tray::setQualityPreset);

                // 9. Start SoundOutput via Clatter, attach Clatter to controller, and bind tray.panTo.
                sound = Clatter.output(clock, generators.soundVariation(), adapters.audioOpener(), notices,
                        adapters.nanoTime(), adapters.impacts());
                Clatter.attach(controller, sound);
                tray.panTo(sound::setProjection);

                // 10. Attach SoundSettings SECOND to SettingsPane.
                SoundSettings soundSettings = SoundSettings.attach(settingsPane, settings, sound);

                // 11. Install HistoryTab with explicit collaborators.
                HistoryTab history = HistoryTab.install(ui, controller, persistence, wallClock);

                // 12. Install SavedTab with explicit collaborators.
                SavedTab saved = SavedTab.install(ui, controller, entry, persistence, history);

                // 13. Load LookCatalogue from dataFolder, install LookTab, and apply initial Look before window opens.
                LookTab look = new LookTab(LookCatalogue.load(dataFolder, notices::post), settings,
                        controller::setLook);
                ui.lookTab().setContent(look.node());

                // 14. Open the window via MainWindow.open(stage, ui, settings).
                WindowGeometry.Tracker geometry = MainWindow.open(stage, ui, settings);

                // 15. Attach FailureGuard via Platform::runLater.
                Runnable quitAction = onQuit;
                boolean quitImmediately = unattended;
                failures.attach(failure -> {
                    FailureScreen.show(ui, failure, quitAction);
                    controller.abandon();
                    if (quitImmediately) {
                        quitAction.run();
                    }
                }, Platform::runLater);

                Probe probe = new Probe(notices, entry, history, saved, look, qualityPreset, soundSettings,
                        persistence::flush, sound::muted, sound::volume);
                return new RollSession(controller, ui, notices, entry, fastForward, persistence, sound, geometry,
                        probe);
            } catch (Throwable failure) {
                closeQuietly(persistence, failure);
                if (sound != null) {
                    closeQuietly(sound, failure);
                }
                throw failure;
            }
        }

        private void ensureNotOpened() {
            if (opened) {
                throw new IllegalStateException("RollSession.Opener has already been opened");
            }
        }
    }

    /**
     * Immutable overrides for real multi-adapter seams ({@link Pulses}, {@link Generators}, wall {@link Clock}, and
     * audio). Single-adapter internals ({@code Platform::runLater}, {@link BuiltInTrays#defaultTray()}, and
     * {@link Notices}) remain internal to {@link RollSession}.
     */
    static final class Adapters {

        /**
         * Production defaults: {@link Pulses} backed by {@link PulsePacer} on the playback clock, {@link Generators}
         * seeded from {@code SecureRandom}, wall {@link Clock} in the system default zone, and audio using
         * {@link LineSink}, {@link System#nanoTime()}, and {@link ImpactObserver#NONE}.
         */
        static final Adapters LIVE = new Adapters(null, null, null, LineSink::open, System::nanoTime,
                ImpactObserver.NONE);

        private final Pulses pulses;
        private final Generators generators;
        private final Clock wallClock;
        private final AudioSink.Opener audioOpener;
        private final LongSupplier nanoTime;
        private final ImpactObserver impacts;

        private Adapters(Pulses pulses, Generators generators, Clock wallClock, AudioSink.Opener audioOpener,
                LongSupplier nanoTime, ImpactObserver impacts) {
            this.pulses = pulses;
            this.generators = generators;
            this.wallClock = wallClock;
            this.audioOpener = audioOpener;
            this.nanoTime = nanoTime;
            this.impacts = impacts;
        }

        /**
         * Returns a copy using the given {@link Pulses}.
         *
         * @param pulses what advances the playback clock while a Roll plays
         * @return an updated immutable {@link Adapters}
         * @throws NullPointerException if {@code pulses} is null
         */
        Adapters withPulses(Pulses pulses) {
            return new Adapters(Objects.requireNonNull(pulses, "pulses"), generators, wallClock, audioOpener,
                    nanoTime, impacts);
        }

        /**
         * Returns a copy using the given {@link Generators}.
         *
         * @param generators the Face Value, Release, and sound variation generators
         * @return an updated immutable {@link Adapters}
         * @throws NullPointerException if {@code generators} is null
         */
        Adapters withGenerators(Generators generators) {
            return new Adapters(pulses, Objects.requireNonNull(generators, "generators"), wallClock, audioOpener,
                    nanoTime, impacts);
        }

        /**
         * Returns a copy using the given wall {@link Clock} for Roll History dates.
         *
         * @param wallClock the wall clock
         * @return an updated immutable {@link Adapters}
         * @throws NullPointerException if {@code wallClock} is null
         */
        Adapters withWallClock(Clock wallClock) {
            return new Adapters(pulses, generators, Objects.requireNonNull(wallClock, "wallClock"), audioOpener,
                    nanoTime, impacts);
        }

        /**
         * Returns a copy using the given {@link AudioSink.Opener}, keeping the current real-time source and impact
         * observer.
         *
         * @param opener opens the audio sink
         * @return an updated immutable {@link Adapters}
         * @throws NullPointerException if {@code opener} is null
         */
        Adapters withAudio(AudioSink.Opener opener) {
            return new Adapters(pulses, generators, wallClock, Objects.requireNonNull(opener, "opener"), nanoTime,
                    impacts);
        }

        /**
         * Returns a copy using the given audio opener, monotonic real-time source, and impact observer.
         *
         * @param opener opens the audio sink
         * @param nanoTime monotonic real-time source in nanoseconds
         * @param impacts observer told of every impact started or dropped
         * @return an updated immutable {@link Adapters}
         * @throws NullPointerException if any argument is null
         */
        Adapters withAudio(AudioSink.Opener opener, LongSupplier nanoTime, ImpactObserver impacts) {
            return new Adapters(pulses, generators, wallClock, Objects.requireNonNull(opener, "opener"),
                    Objects.requireNonNull(nanoTime, "nanoTime"), Objects.requireNonNull(impacts, "impacts"));
        }

        private Pulses resolvePulses(PlaybackClock clock) {
            return pulses != null ? pulses : Pulses.ofPulse(new PulsePacer(clock));
        }

        private Generators resolveGenerators() {
            return generators != null ? generators : Generators.fromSecureRandom();
        }

        private Clock resolveWallClock() {
            return wallClock != null ? wallClock : Clock.systemDefaultZone();
        }

        private AudioSink.Opener audioOpener() {
            return audioOpener;
        }

        private LongSupplier nanoTime() {
            return nanoTime;
        }

        private ImpactObserver impacts() {
            return impacts;
        }
    }

    /**
     * Test probe exposing session components and read-only sound/persistence handles while hiding internal lifecycle
     * owners ({@link Persistence}, {@link SoundOutput}, {@link SettingsStore}, {@link SettingsPane}, and
     * {@link FastForward}).
     *
     * @param notices the session's Notice service
     * @param entry the Roll Expression entry wiring
     * @param history the installed History tab
     * @param saved the installed Saved tab
     * @param look the installed Look tab
     * @param qualityPreset the installed Quality Preset chooser
     * @param soundSettings the installed Sound settings section
     * @param flushPersistence flushes queued persistence writes to disk
     * @param soundMuted reports whether the sound output is currently muted
     * @param soundVolume reports the sound output's current linear volume (0 to 1)
     */
    record Probe(
            Notices notices,
            RollEntry entry,
            HistoryTab history,
            SavedTab saved,
            LookTab look,
            QualityPresetChooser qualityPreset,
            SoundSettings soundSettings,
            Runnable flushPersistence,
            BooleanSupplier soundMuted,
            DoubleSupplier soundVolume) {

        /** Checks every component is non-null. */
        Probe {
            Objects.requireNonNull(notices, "notices");
            Objects.requireNonNull(entry, "entry");
            Objects.requireNonNull(history, "history");
            Objects.requireNonNull(saved, "saved");
            Objects.requireNonNull(look, "look");
            Objects.requireNonNull(qualityPreset, "qualityPreset");
            Objects.requireNonNull(soundSettings, "soundSettings");
            Objects.requireNonNull(flushPersistence, "flushPersistence");
            Objects.requireNonNull(soundMuted, "soundMuted");
            Objects.requireNonNull(soundVolume, "soundVolume");
        }
    }
}
