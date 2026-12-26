package io.github.evildarkarchon.andysdice.app;

import io.github.evildarkarchon.andysdice.render.GlDriver;
import io.github.evildarkarchon.andysdice.render.GpuBench;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import javafx.application.Platform;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;

/**
 * The hidden, dev-only {@code --bench} mode (ADR-0014): the real app start-up, then the two measures that block a
 * release, each printed against its budget, then exit, non-zero if either is missed. It is a release-checklist item,
 * never a CI gate: only the driving dev's machine (an RTX 4070) gives meaningful numbers.
 *
 * <ol>
 *   <li><b>Enter to first motion</b> for the realistic worst case, {@value #EXPRESSION} (20 Dice, an {@code rr}
 *       matching half the faces): {@value #ROLLS} Rolls through the real pipeline (Enter in the Roll Expression box,
 *       pre-simulation, and the first frame presented on screen through {@link Target}), the first one cold (JIT,
 *       first pre-simulation) and the rest warm. The budget, {@link #FIRST_MOTION_BUDGET}, is judged on the warm
 *       Rolls' median; the cold one and the slowest are printed beside it.</li>
 *   <li><b>GPU time</b> of the most expensive scene at 1080p on Medium ({@link GpuBench}), on the app's own render
 *       thread and scene, against {@value GpuBench#BUDGET_MILLIS} ms.</li>
 * </ol>
 * It also prints the launch-to-window time the log records, against ADR-0014's 3 s; that one is the release
 * checklist's to judge, not a gate of the bench.
 *
 * <p>The Rolls play at {@value #SPEED}× so the bench doesn't wait out every chain; playback speed doesn't touch
 * pre-simulation or the first frame. They never reach the Player's Roll History: the bench keeps its persisted state
 * in a throwaway folder of its own ({@link LaunchMode#BENCH}), deleted when it exits, and starts from a first run's
 * settings; only the log stays in the data folder. Leave the window alone while it runs: a resize would resize the
 * render target under the GPU bench.
 *
 * <p>Thread contract: {@link #run(RollSession, Target, Duration, IntConsumer)} on the JavaFX Application Thread; the
 * GPU bench runs on a daemon thread of its own ({@code andysdice-bench}).
 */
final class Bench {

    /** The command-line flag. Hidden: no UI or Player-facing documentation offers it. */
    static final String FLAG = "--bench";

    /** ADR-0014's realistic worst case: 20 Dice, with an {@code rr} condition matching half the faces. */
    static final String EXPRESSION = "20d20rr<=10";

    /** ADR-0014's budget from Enter to first motion, for {@link #EXPRESSION}, on the driving dev's machine. */
    static final Duration FIRST_MOTION_BUDGET = Duration.ofMillis(150);

    /** ADR-0014's launch-to-interactive-window target; printed, not gated on. */
    static final Duration LAUNCH_BUDGET = Duration.ofSeconds(3);

    /** Rolls timed: one cold, then warm ones. */
    static final int ROLLS = 11;

    /** How much faster than real time the Rolls play back. */
    static final double SPEED = 16;

    /** Exit status when a budget is missed. */
    static final int MISSED = 5;

    /** Exit status when the bench couldn't finish (a Failed Roll, a frame never came back, or GPU bench threw). */
    static final int FAILED = 6;

    /**
     * How long the app must stay settled before the next Roll or the GPU bench starts: no frame of the last Roll still
     * in flight. {@code settled} says the camera has stopped, not that its last frame has reached the screen.
     */
    private static final Duration QUIET_WINDOW = Duration.ofMillis(300);

    /** How long one Roll may take from Enter to its first motion on screen before the bench gives up. */
    private static final Duration ROLL_TIMEOUT = Duration.ofSeconds(60);

    private static final System.Logger LOG = System.getLogger(Bench.class.getName());

    /**
     * The narrow seam {@link Bench} needs from the Tray drawing the session: frame-presentation timing for Enter to
     * first motion, the OpenGL driver info for the log, and the GPU bench itself. Kept separate from
     * {@link TraySurface} so the Roll UI's Tray seam stays free of bench and GL concerns; {@link GlTray} implements
     * both.
     */
    interface Target {
        /**
         * Sets who is told each time a frame is put on screen, for timing Enter to first motion (ADR-0014).
         *
         * @param callback run on the JavaFX Application Thread right after each frame is shown; {@code null} clears it
         */
        void onFramePresented(Runnable callback);

        /**
         * Returns what the OpenGL driver reported about the render thread's context, for the log.
         *
         * @return the context's renderer, vendor and version
         */
        GlDriver driver();

        /**
         * Runs {@code --bench}'s GPU bench (ADR-0014) off the JavaFX Application Thread.
         *
         * @return the GPU bench's report
         */
        GpuBench.Report gpuBench();
    }

    /**
     * Monotonic time source and cancellable JavaFX-thread scheduler for {@link Bench}, injected by tests so the bench
     * runs deterministically without sleeps (ADR-0011).
     */
    interface Timers {
        /** Production timers backed by {@link System#nanoTime()} and {@link Platform#runLater(Runnable)}. */
        Timers LIVE = new Timers() {
            @Override
            public long nanoTime() {
                return System.nanoTime();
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
        };

        /**
         * Returns the current monotonic clock reading in nanoseconds.
         *
         * @return monotonic nanoseconds
         */
        long nanoTime();

        /**
         * Schedules {@code onFx} to run on the JavaFX Application Thread after {@code delay}.
         *
         * @param delay how long to wait
         * @param onFx action to run on the JavaFX Application Thread unless cancelled first
         * @return a cancel handle; calling it prevents {@code onFx} from running
         */
        Runnable schedule(Duration delay, Runnable onFx);
    }

    /** The Enter-to-first-motion times of the bench's Rolls, in the order rolled; the first is the cold Roll's. */
    private record FirstMotions(List<Duration> rolls) {

        FirstMotions {
            rolls = List.copyOf(rolls);
            if (rolls.size() < 2) {
                throw new IllegalArgumentException("need a cold Roll and at least one warm one, not " + rolls.size());
            }
        }

        Duration cold() {
            return rolls.getFirst();
        }

        List<Duration> warm() {
            return rolls.subList(1, rolls.size());
        }

        Duration median() {
            List<Duration> sorted = warm().stream().sorted().toList();
            int middle = sorted.size() / 2;
            return sorted.size() % 2 == 1 ? sorted.get(middle)
                    : sorted.get(middle - 1).plus(sorted.get(middle)).dividedBy(2);
        }

        Duration slowest() {
            return warm().stream().max(Duration::compareTo).orElseThrow();
        }

        boolean meetsBudget() {
            return median().compareTo(FIRST_MOTION_BUDGET) <= 0;
        }
    }

    /** Everything the bench measured. */
    private record Result(Duration launchToWindow, FirstMotions firstMotions, GpuBench.Report gpu) {

        Result {
            Objects.requireNonNull(launchToWindow, "launchToWindow");
            Objects.requireNonNull(firstMotions, "firstMotions");
            Objects.requireNonNull(gpu, "gpu");
        }

        boolean meetsBudgets() {
            return firstMotions.meetsBudget() && gpu.meetsBudget();
        }

        int exitStatus() {
            return meetsBudgets() ? 0 : MISSED;
        }

        void print(PrintStream out) {
            out.println("Launch to window: " + launchToWindow.toMillis() + " ms (budget " + LAUNCH_BUDGET.toMillis()
                    + " ms: " + verdict(launchToWindow.compareTo(LAUNCH_BUDGET) <= 0) + "; not a bench gate)");
            out.println("Enter to first motion, " + EXPRESSION + ": median " + firstMotions.median().toMillis()
                    + " ms of " + firstMotions.warm().size() + " warm Rolls (budget "
                    + FIRST_MOTION_BUDGET.toMillis() + " ms: " + verdict(firstMotions.meetsBudget()) + ")");
            out.println("  cold " + firstMotions.cold().toMillis() + " ms, slowest " + firstMotions.slowest().toMillis()
                    + " ms; every Roll: " + firstMotions.rolls().stream().map(d -> Long.toString(d.toMillis()))
                    .toList());
            gpu.print(out);
            out.println("Bench: " + verdict(meetsBudgets()));
        }

        String text() {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            print(new PrintStream(bytes, true, StandardCharsets.UTF_8));
            return bytes.toString(StandardCharsets.UTF_8);
        }

        private static String verdict(boolean met) {
            return met ? "met" : "MISSED";
        }
    }

    /** Single-listener state machine for one bench run; all transitions except {@link Target#gpuBench()} run on FX. */
    private static final class Run {

        private enum Phase {
            WAITING_FOR_SETTLE,
            QUIET_WINDOW,
            TIMING_ROLL,
            GPU_BENCH,
            DONE
        }

        private final RollSession session;
        private final RollController controller;
        private final Target target;
        private final Duration launchToWindow;
        private final PrintStream out;
        private final int rolls;
        private final Timers timers;
        private final IntConsumer exit;
        private final List<Duration> timed = new ArrayList<>();

        private Phase phase = Phase.WAITING_FOR_SETTLE;
        private RollState latest;
        private RollStatus lastStatus;
        private long unsettled;
        private long unsettledAtWindowStart;
        private boolean playingSeen;
        private long enteredNanos;
        private Runnable activeTimer;

        Run(RollSession session, Target target, Duration launchToWindow, PrintStream out, int rolls, Timers timers,
                IntConsumer exit) {
            this.session = session;
            this.controller = session.controller();
            this.target = target;
            this.launchToWindow = launchToWindow;
            this.out = out;
            this.rolls = rolls;
            this.timers = timers;
            this.exit = exit;
        }

        void start() {
            latest = controller.state();
            lastStatus = latest.status();
            if (isRuntimeFailure(latest)) {
                abortOnRuntimeFailure("session already failed before bench started");
                return;
            }
            LOG.log(Level.INFO, "Bench: timing Enter to first motion of " + EXPRESSION + " over " + rolls + " Rolls");
            controller.addStateListener(this::onState);
            waitForIdle();
        }

        private void waitForIdle() {
            if (phase == Phase.DONE) {
                return;
            }
            if (isRuntimeFailure(latest)) {
                abortOnRuntimeFailure("session failed while waiting to settle");
                return;
            }
            if (latest.settled()) {
                startQuietWindow();
            } else {
                phase = Phase.WAITING_FOR_SETTLE;
            }
        }

        private void startQuietWindow() {
            phase = Phase.QUIET_WINDOW;
            // Counted, not just re-read at the end: a Roll or camera stir that settles again before the window ends
            // still leaves latest.settled() true, yet its last frames may still be on their way to the screen.
            unsettledAtWindowStart = unsettled;
            cancelActiveTimer();
            activeTimer = timers.schedule(QUIET_WINDOW, this::quietWindowElapsed);
        }

        private void quietWindowElapsed() {
            activeTimer = null;
            if (phase != Phase.QUIET_WINDOW) {
                return;
            }
            if (isRuntimeFailure(latest)) {
                abortOnRuntimeFailure("session failed during quiet window");
                return;
            }
            if (unsettled != unsettledAtWindowStart || !latest.settled()) {
                waitForIdle();
                return;
            }
            if (timed.size() < rolls) {
                startNextRoll();
            } else {
                startGpuBench();
            }
        }

        private void startNextRoll() {
            if (phase == Phase.DONE) {
                return;
            }
            if (isRuntimeFailure(latest)) {
                abortOnRuntimeFailure("session failed before Roll " + (timed.size() + 1));
                return;
            }
            phase = Phase.TIMING_ROLL;
            playingSeen = false;
            cancelActiveTimer();
            int rollNumber = timed.size() + 1;
            activeTimer = timers.schedule(ROLL_TIMEOUT, () -> onRollTimeout(rollNumber));
            target.onFramePresented(this::onFramePresented);

            TextField box = session.ui().expressionBox();
            box.setText(EXPRESSION);
            RollStatus statusBefore = controller.state().status();
            enteredNanos = timers.nanoTime();
            // Enter, as a key press on the box: the path the Player's Enter takes (entry, then the controller).
            box.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
            // A synchronous physics throw inside submit() already published Lost and finished the run.
            if (phase == Phase.DONE) {
                return;
            }
            // Unchanged status identity means Enter did not start a Roll (for example, direct controller.abandon()
            // between Rolls without FailurePanel, or a disabled toolbar): abort silently instead of waiting 60 s.
            if (controller.state().status() == statusBefore) {
                abortOnRuntimeFailure("Roll " + rollNumber + " did not start after Enter");
            }
        }

        private void onRollTimeout(int rollNumber) {
            activeTimer = null;
            if (phase != Phase.TIMING_ROLL) {
                return;
            }
            if (isRuntimeFailure(latest)) {
                abortOnRuntimeFailure("session failed before Roll " + rollNumber + " timed out");
                return;
            }
            fail(new TimeoutException("Roll " + rollNumber + " of " + EXPRESSION + " didn't reach the screen within "
                    + ROLL_TIMEOUT.toSeconds() + " s"));
        }

        private void onState(RollState state) {
            latest = state;
            boolean statusChanged = state.status() != lastStatus;
            lastStatus = state.status();
            if (!state.settled()) {
                unsettled++;
            }
            if (phase == Phase.DONE) {
                return;
            }
            if (isRuntimeFailure(state)) {
                abortOnRuntimeFailure(state.status() instanceof RollStatus.Lost ? "Lost Roll" : "session failed");
                return;
            }
            switch (phase) {
                case WAITING_FOR_SETTLE -> {
                    if (state.settled()) {
                        startQuietWindow();
                    }
                }
                case TIMING_ROLL -> {
                    if (!statusChanged) {
                        return;
                    }
                    if (state.status() instanceof RollStatus.Playing) {
                        // Only as a signal: Playing.start() is a playback clock time, and the presented-frame callback
                        // carries no clock time to compare it with, so timing runs on Timers.nanoTime() alone.
                        playingSeen = true;
                    } else if (state.status() instanceof RollStatus.Failed failed) {
                        fail(new IllegalStateException("the Roll of " + EXPRESSION + " failed: " + failed.text()));
                    }
                }
                case QUIET_WINDOW, GPU_BENCH, DONE -> { }
            }
        }

        private void onFramePresented() {
            if (phase != Phase.TIMING_ROLL || !playingSeen) {
                return;
            }
            if (isRuntimeFailure(latest)) {
                abortOnRuntimeFailure("session failed before frame reached the screen");
                return;
            }
            Duration firstMotion = Duration.ofNanos(timers.nanoTime() - enteredNanos);
            cancelActiveTimer();
            target.onFramePresented(null);
            timed.add(firstMotion);
            LOG.log(Level.INFO, "Bench: Roll " + timed.size() + " reached the screen "
                    + String.format(Locale.ROOT, "%.1f", firstMotion.toNanos() / 1e6) + " ms after Enter");
            waitForIdle();
        }

        private void startGpuBench() {
            if (phase == Phase.DONE) {
                return;
            }
            if (isRuntimeFailure(latest)) {
                abortOnRuntimeFailure("session failed before GPU bench");
                return;
            }
            phase = Phase.GPU_BENCH;
            cancelActiveTimer();
            target.onFramePresented(null);
            FirstMotions motions = new FirstMotions(timed);
            GlDriver driver;
            try {
                driver = Objects.requireNonNull(target.driver(), "driver");
            } catch (Throwable error) {
                if (isRuntimeFailure(latest)) {
                    abortOnRuntimeFailure("session failed while reading OpenGL driver");
                    return;
                }
                fail(error);
                return;
            }
            LOG.log(Level.INFO, "Bench: timing the GPU on " + driver);
            // Off the JavaFX thread, which must keep presenting the frames the GPU bench draws.
            CompletableFuture.supplyAsync(target::gpuBench,
                            command -> Thread.ofPlatform().name("andysdice-bench").daemon(true).start(command))
                    .thenApply(gpu -> new Result(launchToWindow, motions, gpu))
                    .whenCompleteAsync(this::onGpuBenchDone, Platform::runLater);
        }

        private void onGpuBenchDone(Result result, Throwable error) {
            if (phase != Phase.GPU_BENCH) {
                return;
            }
            if (isRuntimeFailure(latest)) {
                abortOnRuntimeFailure("session failed during GPU bench");
                return;
            }
            if (error != null) {
                fail(error);
                return;
            }
            phase = Phase.DONE;
            target.onFramePresented(null);
            String text = result.text();
            out.print(text);
            out.flush();
            LOG.log(result.meetsBudgets() ? Level.INFO : Level.WARNING, "Bench result:\n" + text);
            exit.accept(result.exitStatus());
        }

        private boolean isRuntimeFailure(RollState state) {
            return state.status() instanceof RollStatus.Lost || session.ui().failed();
        }

        private void abortOnRuntimeFailure(String reason) {
            if (phase == Phase.DONE) {
                return;
            }
            phase = Phase.DONE;
            cancelActiveTimer();
            target.onFramePresented(null);
            LOG.log(Level.INFO, "Bench stopped because a runtime failure ended the session (" + reason + ")");
        }

        private void fail(Throwable cause) {
            if (phase == Phase.DONE) {
                return;
            }
            phase = Phase.DONE;
            cancelActiveTimer();
            target.onFramePresented(null);
            Throwable root = Failure.unwrap(cause);
            LOG.log(Level.ERROR, "Bench couldn't finish: " + root, root);
            out.println("Bench couldn't finish: " + root);
            out.flush();
            exit.accept(FAILED);
        }

        private void cancelActiveTimer() {
            if (activeTimer != null) {
                Runnable cancel = activeTimer;
                activeTimer = null;
                cancel.run();
            }
        }
    }

    private Bench() {}

    /**
     * Runs the bench on the started session and calls {@code exit} once it is over, with 0 when both budgets were met,
     * {@link #MISSED} when one wasn't, and {@link #FAILED} when the bench couldn't finish. When a runtime failure ends
     * the session, the bench stops silently without calling {@code exit} so {@link FailureGuard}'s
     * {@link AndysDice#RUNTIME_FAILED} stands uncontested. The result goes to standard output and the log.
     *
     * @param session the open Roll session, its window shown
     * @param target the bench target drawing the session
     * @param launchToWindow the launch-to-window time the app logged
     * @param exit called once, on the JavaFX Application Thread, with the exit status
     */
    static void run(RollSession session, Target target, Duration launchToWindow, IntConsumer exit) {
        run(session, target, launchToWindow, System.out, ROLLS, Timers.LIVE, exit);
    }

    /**
     * Testable entry point injecting output stream, Roll count, and timers so the entire bench pipeline can run
     * deterministically with zero sleeps.
     *
     * @param session the open Roll session, its window shown
     * @param target the bench target drawing the session
     * @param launchToWindow the launch-to-window time the app logged
     * @param out where the bench report or failure line is printed
     * @param rolls how many Rolls to time (one cold plus {@code rolls - 1} warm); must be at least 2
     * @param timers monotonic clock and cancellable JavaFX-thread scheduler
     * @param exit called once on completion or non-runtime failure, on the JavaFX Application Thread
     * @throws IllegalArgumentException if {@code rolls < 2}
     */
    static void run(RollSession session, Target target, Duration launchToWindow, PrintStream out, int rolls,
            Timers timers, IntConsumer exit) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(launchToWindow, "launchToWindow");
        Objects.requireNonNull(out, "out");
        Objects.requireNonNull(timers, "timers");
        Objects.requireNonNull(exit, "exit");
        if (rolls < 2) {
            throw new IllegalArgumentException("need a cold Roll and at least one warm one, not " + rolls);
        }
        new Run(session, target, launchToWindow, out, rolls, timers, exit).start();
    }
}
