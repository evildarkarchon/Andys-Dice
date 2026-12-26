package io.github.evildarkarchon.andysdice.render;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSet;
import io.github.evildarkarchon.andysdice.core.diceset.DiceSets;
import io.github.evildarkarchon.andysdice.core.expression.RollExpressionCaps;
import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import io.github.evildarkarchon.andysdice.core.tray.Trays;
import io.github.evildarkarchon.andysdice.render.camera.Framing;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.DoubleConsumer;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * The GPU half of the dev-only {@code --bench} (ADR-0014, ticket #61): it draws the most expensive scene at
 * 1920 × 1080 and reports the GPU time each Quality Preset takes on it, against the budget of
 * {@value #BUDGET_MILLIS} ms for {@link #BUDGETED_PRESET Medium} on the reference RTX 4070.
 *
 * <p>The most expensive scene is 20 translucent Dice in the most expensive built-in Tray under the most expensive
 * Light Rig. Rather than guess which those are, the bench draws every candidate ({@link #scenes()}: each translucent
 * built-in Dice Set in each built-in Tray under each Light Rig, from both of the camera's shots) at Medium, measures
 * the dearest few again over more frames, takes the dearest of those, and then draws that one at every preset. Before
 * the search it draws for a second or two uncounted, so the GPU is at its working clocks. A scene's time is the median of its frames' GPU times, measured
 * by the renderer's own timer queries ({@link DiceRenderer#setOnGpuTime}); the bench never opens a timer query of
 * its own, since time-elapsed queries can't nest.
 *
 * <p>Frames are drawn back to back, as fast as the render thread will take them, so the GPU runs at its working
 * clocks rather than idling between 60 Hz frames. Running it is a release-checklist item, never a CI gate: CI's Mesa
 * times say nothing about any GPU (ADR-0005).
 *
 * <p>The app's {@code --bench} runs it on the app's own render thread and scene; {@link #main} runs it alone, with
 * a render thread of its own (dev: {@code mvn -pl andysdice-render -am process-classes -Pgpu-bench}).
 */
public final class GpuBench {

    /** ADR-0014's budget: GPU milliseconds per frame of the most expensive scene, on an RTX 4070, at Medium. */
    public static final double BUDGET_MILLIS = 0.5;

    /** The render target's width: ADR-0014's 1080p tray viewport. */
    public static final int WIDTH_PX = 1920;

    /** The render target's height. */
    public static final int HEIGHT_PX = 1080;

    /** The preset the budget is for: the default (ADR-0014 defines Medium as what meets it). */
    public static final QualityPreset BUDGETED_PRESET = QualityPreset.DEFAULT;

    /** Frames drawn after a change of scene or preset before any is counted: lazy bakes, late timer results. */
    static final int WARM_UP_FRAMES = 12;

    /** Frames counted per candidate scene while looking for the dearest. */
    static final int SEARCH_FRAMES = 40;

    /** Frames counted for each finalist at Medium, and for the dearest scene at the other presets. */
    static final int MEASURE_FRAMES = 240;

    /** How many of the search's dearest candidates are measured again over {@value #MEASURE_FRAMES} frames. */
    static final int FINALISTS = 3;

    /** Frames drawn and thrown away before the search, while the GPU clocks up from idle (a second or two). */
    static final int RAMP_FRAMES = 1200;

    // Between the resting Dice's centres: more than the bounding spheres of two d20s (1.6 inradii each) apart, and
    // the whole 5 x 4 grid well inside the leather hexagon's slanted walls.
    private static final double SPACING_X_MM = 36;
    private static final double SPACING_Z_MM = 34;
    private static final int COLUMNS = 5;
    // Base yaw on the resting face-up pose so no face sits square on, plus per-Die step so no two are seen alike.
    private static final double REST_YAW_DEGREES = 25;
    private static final double YAW_STEP_DEGREES = 37;
    private static final double ASPECT = (double) WIDTH_PX / HEIGHT_PX;
    // How long any one frame's GPU time may take to come back before the bench gives up.
    private static final long FRAME_TIMEOUT_SECONDS = 30;
    // Bounded wait slice while awaiting timed frames so render-thread death is noticed promptly without attaching a
    // permanent completion stage to DiceRenderer.stopped().
    private static final long STOP_CHECK_MILLIS = 50;

    /** Which of the camera's two framings a scene is seen in (#46). */
    public enum Shot {
        /** The whole Tray, as the Dice tumble: the most Tray on screen. */
        WHOLE_TRAY,
        /** The close-up on the Dice at rest: the most Dice on screen. */
        RESTING
    }

    /**
     * One candidate for the most expensive scene: 20 Dice of a translucent Dice Set resting in a Tray, under a Light
     * Rig, from one of the camera's shots.
     *
     * @param look the Dice Set every Die is drawn in, the Tray and the Light Rig
     * @param shot the camera's framing
     */
    public record Scene(Look look, Shot shot) {

        /** Checks that every part is there. */
        public Scene {
            Objects.requireNonNull(look, "look");
            Objects.requireNonNull(shot, "shot");
        }

        /**
         * Returns the scene's camera at the bench's 16:9 aspect.
         *
         * @return the whole-Tray shot or the close-up on {@link #dice()}
         */
        public Camera camera() {
            Framing framing = Framing.of(look.tray().geometry());
            return (shot == Shot.WHOLE_TRAY ? framing.wholeTray(ASPECT) : framing.resting(dice(), ASPECT)).camera();
        }

        /**
         * Returns a short description for the report.
         *
         * @return the Dice Set, Tray, Light Rig and shot, for example {@code 14-nebula / 01-green-felt / lamp /
         *     resting}
         */
        public String describe() {
            return look.diceSet().identity() + " / " + look.tray().identity() + " / "
                    + look.lightRig().name().toLowerCase(Locale.ROOT)
                    + " / " + shot.name().toLowerCase(Locale.ROOT).replace('_', '-');
        }
    }

    /**
     * The GPU time of one scene at one preset.
     *
     * @param scene the scene
     * @param preset the Quality Preset it was drawn at
     * @param millis the median GPU time of its frames, in ms
     * @param frames how many frames were counted
     */
    public record GpuTime(Scene scene, QualityPreset preset, double millis, int frames) {

        /** Checks the parts. */
        public GpuTime {
            Objects.requireNonNull(scene, "scene");
            Objects.requireNonNull(preset, "preset");
        }

        /**
         * Sums up the frames' GPU times as their median, which a stray slow frame (a driver hiccup, a background
         * load) doesn't move.
         *
         * @param scene the scene
         * @param preset the Quality Preset
         * @param millis each counted frame's GPU time, in ms
         * @return the median of the times
         * @throws IllegalArgumentException if there are no times
         */
        public static GpuTime of(Scene scene, QualityPreset preset, Collection<Double> millis) {
            if (millis.isEmpty()) {
                throw new IllegalArgumentException("no frames were timed");
            }
            double[] sorted = millis.stream().mapToDouble(Double::doubleValue).sorted().toArray();
            int middle = sorted.length / 2;
            double median = sorted.length % 2 == 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2;
            return new GpuTime(scene, preset, median, sorted.length);
        }
    }

    /**
     * What the bench found.
     *
     * @param search every candidate scene's time at {@link #BUDGETED_PRESET}
     * @param byPreset the dearest scene's time at each Quality Preset
     */
    public record Report(List<GpuTime> search, Map<QualityPreset, GpuTime> byPreset) {

        /**
         * Copies the parts.
         *
         * @throws IllegalArgumentException if the search is empty or a preset wasn't measured
         */
        public Report {
            search = List.copyOf(search);
            byPreset = Map.copyOf(byPreset);
            if (search.isEmpty()) {
                throw new IllegalArgumentException("no scene was measured");
            }
            for (QualityPreset preset : QualityPreset.values()) {
                if (!byPreset.containsKey(preset)) {
                    throw new IllegalArgumentException("no time for " + preset);
                }
            }
        }

        /**
         * Returns the dearest scene's time at Medium: the scene every preset was measured on.
         *
         * @return the same as {@link #budgeted()}
         */
        public GpuTime worst() {
            return budgeted();
        }

        /**
         * Returns the budgeted preset's time on the dearest scene, measured over {@value #MEASURE_FRAMES} frames.
         *
         * @return Medium's time
         */
        public GpuTime budgeted() {
            return byPreset.get(BUDGETED_PRESET);
        }

        /**
         * Tells whether the budget is met: Medium draws the dearest scene in at most {@value #BUDGET_MILLIS} ms.
         * Low and High aren't budgeted.
         *
         * @return whether the release may go ahead on this count
         */
        public boolean meetsBudget() {
            return budgeted().millis() <= BUDGET_MILLIS;
        }

        /**
         * Prints the dearest few candidates and every preset's time on the dearest, with the verdict.
         *
         * @param out where to print
         */
        public void print(PrintStream out) {
            out.println("GPU time at " + WIDTH_PX + "x" + HEIGHT_PX + ", median of each scene's frames:");
            List<GpuTime> dearest = search.stream().sorted(Comparator.comparingDouble(GpuTime::millis).reversed())
                    .limit(5).toList();
            out.println("  dearest of " + search.size() + " candidate scenes at " + BUDGETED_PRESET.displayName()
                    + ", in the search:");
            for (GpuTime time : dearest) {
                out.println(String.format(Locale.ROOT, "    %.3f ms over %d frames  %s", time.millis(), time.frames(),
                        time.scene().describe()));
            }
            out.println("  the dearest scene, once the top " + FINALISTS + " were measured again ("
                    + worst().scene().describe() + "), at each preset:");
            for (QualityPreset preset : QualityPreset.values()) {
                GpuTime time = byPreset.get(preset);
                out.println(String.format(Locale.ROOT, "    %-6s %.3f ms over %d frames%s", preset.displayName(),
                        time.millis(), time.frames(), preset == BUDGETED_PRESET ? String.format(Locale.ROOT,
                                "  (budget %.2f ms: %s)", BUDGET_MILLIS, meetsBudget() ? "met" : "MISSED") : ""));
            }
        }
    }

    private GpuBench() {}

    /**
     * Returns every candidate for the most expensive scene: each translucent built-in Dice Set (translucency is the
     * dearest path of the uber-shader, ADR-0009) in each built-in Tray, under each Light Rig, from each shot.
     *
     * @return the candidates, Dice Set by Dice Set in catalogue order, then Tray, Light Rig and shot
     */
    public static List<Scene> scenes() {
        List<Scene> scenes = new ArrayList<>();
        for (DiceSet set : DiceSets.builtIn().all()) {
            if (!set.translucent()) {
                continue;
            }
            for (Tray tray : Trays.builtIn().all()) {
                for (LightRig rig : LightRig.values()) {
                    for (Shot shot : Shot.values()) {
                        scenes.add(new Scene(new Look(set, tray, rig), shot));
                    }
                }
            }
        }
        return List.copyOf(scenes);
    }

    /**
     * Returns the bench's Dice: as many as one Throw may hold, every Die Kind in turn, resting face up on the floor
     * in a 5 × 4 grid round the Tray's middle, each turned differently about the vertical.
     *
     * @return {@value RollExpressionCaps#MAX_DICE_PER_THROW} Dice, in mm
     */
    public static List<Die> dice() {
        DieKind[] kinds = DieKind.values();
        int count = RollExpressionCaps.MAX_DICE_PER_THROW;
        int rows = (count + COLUMNS - 1) / COLUMNS;
        List<Die> dice = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            DieKind kind = kinds[i % kinds.length];
            double x = (i % COLUMNS - (COLUMNS - 1) / 2.0) * SPACING_X_MM;
            double z = (i / COLUMNS - (rows - 1) / 2.0) * SPACING_Z_MM;
            Vector3dc last = kind.solid().faces().getLast().normal();
            // The d4 is read from the top: the face whose corner points up lies on the table.
            Vector3dc toward = kind == DieKind.D4 ? new Vector3d(0, -1, 0) : new Vector3d(0, 1, 0);
            Quaterniond faceUp = new Quaterniond().rotationY(Math.toRadians(REST_YAW_DEGREES))
                    .mul(new Quaterniond().rotationTo(last, toward));
            Quaterniond orientation = new Quaterniond().rotationY(Math.toRadians(i * YAW_STEP_DEGREES))
                    .mul(faceUp);
            dice.add(new Die(kind, new Vector3d(x, kind.inradius(), z), orientation));
        }
        return List.copyOf(dice);
    }

    /**
     * Runs the whole GPU bench on a running {@link DiceRenderer}: the search at Medium over every candidate, the
     * dearest {@value #FINALISTS} again, then the dearest of those at every preset. It sizes the render target to
     * {@value #WIDTH_PX} × {@value #HEIGHT_PX}, hands each candidate's Dice, Look, camera and preset over as one
     * {@link RenderFrame}, temporarily swaps in its own GPU-time listener and restores whatever listener was
     * registered before when it returns. Blocks the caller, which must not be the render thread (nor, in the app,
     * the JavaFX thread, which presents the frames).
     *
     * @param renderer the running renderer
     * @return what the bench found
     * @throws NullPointerException if {@code renderer} is {@code null}
     * @throws IllegalStateException if a frame's time didn't come back in time or the render thread stopped
     */
    public static Report run(DiceRenderer renderer) {
        return run(renderer, scenes(), RAMP_FRAMES, WARM_UP_FRAMES, SEARCH_FRAMES, MEASURE_FRAMES);
    }

    /**
     * {@link #run(DiceRenderer)} over given candidates and frame counts, for tests (CI's software rasteriser takes a
     * good fraction of a second per 1080p frame).
     *
     * @param renderer the running renderer
     * @param candidates the scenes to search
     * @param rampFrames frames drawn uncounted before the search, while the GPU comes up to its working clocks
     * @param warmUpFrames frames drawn uncounted after each change of scene or preset
     * @param searchFrames frames counted per candidate
     * @param measureFrames frames counted for each finalist at Medium and for the dearest at the other presets
     * @return what the bench found
     */
    static Report run(DiceRenderer renderer, List<Scene> candidates, int rampFrames, int warmUpFrames,
            int searchFrames, int measureFrames) {
        Objects.requireNonNull(renderer, "renderer");
        Objects.requireNonNull(candidates, "candidates");
        if (candidates.isEmpty()) {
            throw new IllegalArgumentException("no scene was measured");
        }
        List<Die> benchDice = dice();
        DoubleConsumer previous = renderer.swapGpuTimeListener(null);
        try {
            renderer.resize(WIDTH_PX, HEIGHT_PX);
            if (rampFrames > 0) {
                // Thrown away: an idle GPU takes a moment to clock up, and the first candidate measured would
                // otherwise look dearer than it is.
                measure(renderer, benchDice, candidates.getFirst(), BUDGETED_PRESET, 0, rampFrames);
            }
            List<GpuTime> search = new ArrayList<>();
            for (Scene candidate : candidates) {
                search.add(measure(renderer, benchDice, candidate, BUDGETED_PRESET, warmUpFrames, searchFrames));
            }
            GpuTime dearest = null;
            for (GpuTime finalist : search.stream().sorted(Comparator.comparingDouble(GpuTime::millis).reversed())
                    .limit(FINALISTS).toList()) {
                GpuTime again = measure(renderer, benchDice, finalist.scene(), BUDGETED_PRESET, warmUpFrames,
                        measureFrames);
                if (dearest == null || again.millis() > dearest.millis()) {
                    dearest = again;
                }
            }
            Map<QualityPreset, GpuTime> byPreset = new EnumMap<>(QualityPreset.class);
            byPreset.put(BUDGETED_PRESET, dearest);
            for (QualityPreset preset : QualityPreset.values()) {
                if (preset != BUDGETED_PRESET) {
                    byPreset.put(preset, measure(renderer, benchDice, dearest.scene(), preset, warmUpFrames,
                            measureFrames));
                }
            }
            return new Report(search, byPreset);
        } finally {
            renderer.setOnGpuTime(null);
            drainAndRestoreGpuTimeListener(renderer, previous);
        }
    }

    /**
     * Draws one scene at one preset on {@link DiceRenderer} and times it: {@code warmUp} frames uncounted, then
     * {@code frames} counted, using {@link DiceRenderer#continuousFrames()} so the caller thread awaits a future
     * without spinning.
     */
    private static GpuTime measure(DiceRenderer renderer, List<Die> dice, Scene candidate, QualityPreset preset,
            int warmUp, int frames) {
        RenderFrame frame = RenderFrame.EMPTY
                .withDice(dice)
                .withLook(candidate.look())
                .withCamera(candidate.camera())
                .withQualityPreset(preset);
        int wanted = warmUp + frames;
        List<Double> collected = new ArrayList<>(wanted);
        AtomicInteger seen = new AtomicInteger();
        CompletableFuture<List<Double>> done = new CompletableFuture<>();
        DoubleConsumer prior = renderer.swapGpuTimeListener(ms -> {
            if (done.isDone()) {
                return;
            }
            collected.add(ms);
            if (seen.incrementAndGet() >= wanted) {
                done.complete(List.copyOf(collected.subList(warmUp, wanted)));
            }
        });
        try {
            renderer.render(frame);
            try (AutoCloseable _ = renderer.continuousFrames()) {
                return GpuTime.of(candidate, preset, awaitFrames(renderer, done, candidate, seen, wanted));
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("stopping continuous frames failed", e);
            }
        } finally {
            renderer.swapGpuTimeListener(prior);
        }
    }

    /** Waits for {@code done} in bounded slices so renderer death wakes promptly without retaining a stopped() hook. */
    private static List<Double> awaitFrames(DiceRenderer renderer, CompletableFuture<List<Double>> done,
            Scene candidate, AtomicInteger seen, int wanted) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(FRAME_TIMEOUT_SECONDS);
        while (true) {
            if (!done.isDone() && renderer.isStopped()) {
                throw rendererStopped(renderer);
            }
            long remainingNanos = deadline - System.nanoTime();
            if (remainingNanos <= 0) {
                throw new IllegalStateException("the GPU bench timed " + seen.get() + " of " + wanted
                        + " frames of " + candidate.describe() + " in " + FRAME_TIMEOUT_SECONDS + " s");
            }
            long waitNanos = Math.min(remainingNanos, TimeUnit.MILLISECONDS.toNanos(STOP_CHECK_MILLIS));
            try {
                return done.get(waitNanos, TimeUnit.NANOSECONDS);
            } catch (TimeoutException ignored) {
                if (renderer.isStopped()) {
                    throw rendererStopped(renderer);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("the GPU bench was interrupted", e);
            } catch (ExecutionException e) {
                switch (e.getCause()) {
                    case RuntimeException cause -> throw cause;
                    case Error cause -> throw cause;
                    default -> throw new IllegalStateException("the GPU bench failed", e.getCause());
                }
            }
        }
    }

    /** Extracts the exact failure cause from an already-completed {@link DiceRenderer#stopped()} stage. */
    private static RuntimeException rendererStopped(DiceRenderer renderer) {
        try {
            renderer.stopped().toCompletableFuture().getNow(null);
            return new IllegalStateException("the render thread stopped");
        } catch (CompletionException e) {
            switch (e.getCause()) {
                case RuntimeException cause -> throw cause;
                case Error cause -> throw cause;
                default -> {
                    return new IllegalStateException("the render thread stopped", e.getCause());
                }
            }
        }
    }

    /**
     * Clears any pending bench frame request, finishes and drops in-flight bench timer queries on the render thread,
     * and restores {@code previous} inside that same render-thread barrier so no bench timing can leak to it.
     */
    private static void drainAndRestoreGpuTimeListener(DiceRenderer renderer, DoubleConsumer previous) {
        CompletableFuture<Void> barrier = renderer.submit(() -> {
            renderer.drainAndRestoreGpuTimeListener(previous);
            return null;
        });
        boolean interrupted = Thread.interrupted();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(FRAME_TIMEOUT_SECONDS);
            while (true) {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0) {
                    renderer.swapGpuTimeListener(previous);
                    return;
                }
                try {
                    barrier.get(remainingNanos, TimeUnit.NANOSECONDS);
                    return;
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException | TimeoutException ignored) {
                    // Don't mask an active bench failure if the render thread has already died or stalled.
                    renderer.swapGpuTimeListener(previous);
                    return;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Runs the GPU bench alone, with a render thread of its own whose frames go nowhere, prints the report and exits
     * non-zero if Medium misses the budget. The app's {@code --bench} also times Enter to first motion.
     *
     * @param args ignored
     */
    public static void main(String[] args) {
        PacingTransport nowhere = new PacingTransport();
        Report report;
        try (DiceRenderer renderer = DiceRenderer.start(nowhere)) {
            System.out.println("GPU bench on " + renderer.driver());
            report = run(renderer);
        } catch (GlUnavailableException e) {
            System.err.println(e.getMessage());
            System.exit(1);
            return;
        }
        report.print(System.out);
        System.exit(report.meetsBudget() ? 0 : 1);
    }
}
