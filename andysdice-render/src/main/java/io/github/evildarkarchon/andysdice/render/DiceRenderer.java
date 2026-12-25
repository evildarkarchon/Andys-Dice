package io.github.evildarkarchon.andysdice.render;

import static org.lwjgl.opengl.GL11C.GL_BACK;
import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_CULL_FACE;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11C.glClear;
import static org.lwjgl.opengl.GL11C.glClearColor;
import static org.lwjgl.opengl.GL11C.glCullFace;
import static org.lwjgl.opengl.GL11C.glDisable;
import static org.lwjgl.opengl.GL11C.glEnable;
import static org.lwjgl.opengl.GL11C.glFinish;
import static org.lwjgl.opengl.GL11C.glViewport;
import static org.lwjgl.opengl.GL20C.glDeleteProgram;
import static org.lwjgl.opengl.GL20C.glGetUniformLocation;
import static org.lwjgl.opengl.GL20C.glUniform1f;
import static org.lwjgl.opengl.GL20C.glUniform1i;
import static org.lwjgl.opengl.GL20C.glUniform2f;
import static org.lwjgl.opengl.GL20C.glUniform3f;
import static org.lwjgl.opengl.GL20C.glUniform4fv;
import static org.lwjgl.opengl.GL20C.glUniformMatrix4fv;
import static org.lwjgl.opengl.GL20C.glUseProgram;
import static org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.glBindFramebuffer;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSet;
import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.tray.Tray;
import io.github.evildarkarchon.andysdice.render.numerals.NumeralAtlas;
import io.github.evildarkarchon.andysdice.render.numerals.NumeralLayout;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.DoubleConsumer;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;
import org.joml.Vector3d;

/**
 * The embedded OpenGL 3.3 core renderer (ADR-0002, #99): owns the JVM's single OpenGL context, its render thread,
 * its unified framebuffer surface, all shaders, meshes, numeral atlases and procedural Tray textures, and draws
 * complete {@link RenderFrame} snapshots on demand into a {@link FrameView}.
 *
 * <p>Callers start one instance per JVM with {@link #start(FrameView, RenderFrame)}, which wires the view's frame
 * transport and physical-pixel resize reporting internally and seeds the initial frame before any draw can occur.
 * Subsequent updates hand over a whole immutable {@link RenderFrame} via {@link #render(RenderFrame)}, which
 * atomically publishes the frame and schedules a draw (coalescing bursts) so Look, camera, Dice and Quality Preset
 * never tear across frames.
 *
 * <p>Only one renderer may be started per JVM (ADR-0002). It is crash-only: any uncaught error or lost OpenGL
 * context completes {@link #stopped()} exceptionally and tears down all GL resources. {@link #close()} stops the
 * renderer at exit without resetting the one-per-JVM guard.
 */
public final class DiceRenderer implements AutoCloseable {

    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static volatile Thread renderThread;

    // While idle the thread still wakes this often, to keep the context's hidden window answering the system.
    private static final long IDLE_POLL_MILLIS = 50;
    private static final long IN_FLIGHT_POLL_MILLIS = 1;
    private static final Runnable WAKE = () -> {};

    // The texture units the engraving's atlas, the swirl volume and the opaque pass's copy are bound to. Each
    // sampler has a unit of its own: two samplers of different types on one unit make a draw fail.
    private static final int MASK_UNIT = 0;
    private static final int SLOPE_UNIT = 1;
    private static final int SWIRL_UNIT = 2;
    private static final int BACKGROUND_UNIT = 3;
    // The shadow map's two units, shared by the Dice and the Tray. Kept clear of the low units, which the Dice's and
    // the Tray's own textures use.
    private static final int SHADOW_UNIT = 6;
    private static final int RAW_SHADOW_UNIT = 7;
    // NumeralLayout.faceTable()'s three vec4 per face, as die.frag's uFaces reads them.
    private static final int FACE_TABLE_FLOATS = 12;
    // At most this many numeral atlases are rasterised at once during startup.
    private static final int ATLAS_THREADS = 4;
    // The model matrix of what is already in world space: the Tray's walls, in the shadow pass.
    private static final float[] IDENTITY = columns(new Matrix4d());

    private final FrameTransport transport;
    private final AtomicReference<RenderFrame> latestFrame;
    private final LinkedBlockingQueue<Runnable> messages = new LinkedBlockingQueue<>();
    private final AtomicBoolean wakePending = new AtomicBoolean();
    private final AtomicBoolean frameRequested = new AtomicBoolean();
    // The latest physical size resize() asked for, or null once applied.
    private final AtomicReference<QualityPreset.TargetSize> requestedSize = new AtomicReference<>();
    private final AtomicInteger continuousCount = new AtomicInteger();
    // Told each measured frame's GPU time; null measures nothing.
    private final AtomicReference<DoubleConsumer> gpuTimeListener = new AtomicReference<>();
    private volatile boolean running = true;
    // Set by close(), so the thread's end can be told apart from a death.
    private volatile boolean closing;
    private final CompletableFuture<Void> stopped = new CompletableFuture<>();
    private Thread thread;
    private GlDriver driver;

    // Render thread only.
    private GlContext context;
    private RenderSurface surface;
    private GpuTimer gpuTimer;
    private boolean transportOpen;
    private TrayRenderer trayRenderer;
    private boolean trayRendererReady;
    private final Map<DieKind, GlMesh> meshes = new EnumMap<>(DieKind.class);
    private final Map<DieKind, GlAtlas> atlases = new EnumMap<>(DieKind.class);
    private final Map<DieKind, float[]> faceTables = new EnumMap<>(DieKind.class);
    private OpaquePassCopy opaquePass;
    private SwirlVolumes swirls;
    private ShadowMap shadowMap;
    private DiceSetUniforms diceSetUniforms;
    private LightUniforms lightUniforms;
    private int program;
    private int modelUniform;
    private int viewProjectionUniform;
    private int eyeUniform;
    private int mmPerUvUniform;
    private int facesUniform;
    private int faceCountUniform;
    private int volumeStepsUniform;
    private int parallaxSamplesUniform;
    private int parallaxShadowSamplesUniform;
    private int glowUniform;
    // The latest physical view size resize() asked for, or null until the first resize; coalesced before drawing.
    private QualityPreset.TargetSize viewSize;

    /** Queued render-thread task whose future is failed if the render thread stops before running it. */
    private record PendingTask<T>(Callable<T> task, CompletableFuture<T> result) implements Runnable {

        @Override
        public void run() {
            try {
                result.complete(task.call());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        }

        void cancelStopped() {
            result.completeExceptionally(new IllegalStateException("the render thread has stopped"));
        }
    }

    private DiceRenderer(FrameTransport transport, RenderFrame initial) {
        this.transport = transport;
        this.latestFrame = new AtomicReference<>(initial);
    }

    /**
     * Starts the JVM's single renderer feeding {@code view}, seeded with {@code initial}. Validates both arguments
     * before claiming the one-per-JVM guard, creates the OpenGL 3.3 core context and {@code "andysdice-render"}
     * daemon thread, builds shaders, meshes and numeral atlases, and wires {@code view}'s physical-pixel size
     * listener once startup has succeeded.
     *
     * <p>Must be called on the JavaFX Application Thread because it binds {@link FrameView#setOnTargetSizeChanged} on
     * {@code view}, which is a JavaFX node.
     *
     * @param view the JavaFX view receiving rendered frames and reporting physical pixel size
     * @param initial the first frame to draw once {@code view} reports a size
     * @return the running renderer
     * @throws NullPointerException if {@code view} or {@code initial} is {@code null}
     * @throws GlUnavailableException if no OpenGL 3.3 core context can be created; the message names the
     *     requirement and the detected renderer and driver
     * @throws IllegalStateException if a renderer was already started in this JVM (ADR-0002 allows one per run)
     * @throws RuntimeException whatever shader compilation, mesh upload or transport setup threw
     */
    public static DiceRenderer start(FrameView view, RenderFrame initial) {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(initial, "initial");
        DiceRenderer renderer = start(view.transport(), initial);
        view.setOnTargetSizeChanged(renderer::resize);
        return renderer;
    }

    /**
     * Headless startup over a package-private {@link FrameTransport}, seeded with {@link RenderFrame#EMPTY}.
     *
     * @param transport where frames go
     * @return the running renderer
     */
    static DiceRenderer start(FrameTransport transport) {
        return start(transport, RenderFrame.EMPTY);
    }

    /**
     * Headless startup over a package-private {@link FrameTransport}, seeded with {@code initial}.
     *
     * @param transport where frames go
     * @param initial the initial frame snapshot
     * @return the running renderer
     */
    static DiceRenderer start(FrameTransport transport, RenderFrame initial) {
        Objects.requireNonNull(transport, "transport");
        Objects.requireNonNull(initial, "initial");
        if (!STARTED.compareAndSet(false, true)) {
            throw new IllegalStateException("a renderer was already started; ADR-0002 allows one GL context"
                    + " per app run");
        }
        DiceRenderer renderer = new DiceRenderer(transport, initial);
        CompletableFuture<GlDriver> ready = new CompletableFuture<>();
        renderer.thread = Thread.ofPlatform().name("andysdice-render").daemon(true)
                .unstarted(() -> renderer.run(ready));
        renderer.thread.start();
        try {
            renderer.driver = ready.join();
        } catch (CompletionException e) {
            switch (e.getCause()) {
                case RuntimeException cause -> throw cause;
                case Error cause -> throw cause;
                default -> throw e;
            }
        }
        return renderer;
    }

    /**
     * Throws unless the caller is the render thread, so a GL call from the wrong thread fails loudly instead of
     * corrupting state.
     *
     * @throws IllegalStateException off the render thread
     */
    static void checkRenderThread() {
        if (Thread.currentThread() != renderThread) {
            throw new IllegalStateException("GL work must run on the render thread (ADR-0002), not on "
                    + Thread.currentThread().getName());
        }
    }

    /**
     * Publishes {@code frame} atomically as the latest frame and schedules a draw. Bursts coalesce so the render
     * thread always draws the newest snapshot. Non-blocking and safe from any thread; quietly no-ops after
     * {@link #close()} or death (still validating non-null).
     *
     * @param frame the complete frame to draw
     * @throws NullPointerException if {@code frame} is {@code null}
     */
    public void render(RenderFrame frame) {
        Objects.requireNonNull(frame, "frame");
        if (!running) {
            return;
        }
        latestFrame.set(frame);
        frameRequested.set(true);
        wakeUp();
    }

    /**
     * Sets who is told how much GPU time each frame took to draw (ADR-0014), measured with GL 3.3 timer queries
     * around scene drawing and resolve (framebuffer preparation before timing and readback after timing are both
     * excluded). Non-blocking and safe from any thread.
     *
     * @param listener told each measured frame's GPU time in milliseconds, on the render thread in frame order; it
     *     must not block. {@code null} stops measuring and drops in-flight timer results. Replaces any earlier
     *     listener.
     */
    public void setOnGpuTime(DoubleConsumer listener) {
        gpuTimeListener.set(listener);
    }

    /**
     * Returns what the driver reports about the OpenGL context, for the log.
     *
     * @return the context's renderer, vendor and version
     */
    public GlDriver driver() {
        return driver;
    }

    /**
     * Tells when the render thread has ended, and why. v1 is crash-only (spec §3.2 "Runtime failure"): a render
     * thread that ends without {@link #close()} is a dead one, and the app shows its failure panel. Nothing is
     * recovered, since no second context can be started in this JVM (ADR-0002).
     *
     * <p>Whatever ended the thread also still reaches the thread's uncaught-exception handler.
     *
     * @return a stage that completes normally once the thread has ended after {@link #close()}, and exceptionally
     *     when it died: with what startup, a frame or the transport threw, with a {@link GlContextLostException}
     *     when the driver reported the context lost, or with an {@link IllegalStateException} if it stopped without
     *     being closed
     */
    public CompletionStage<Void> stopped() {
        return stopped.minimalCompletionStage();
    }

    /**
     * Stops the render thread and releases all GL assets, the transport, the GPU timer, the render surface and the
     * context in reverse startup order. Idempotent; for app exit only, as no second renderer can be started in this
     * JVM.
     */
    @Override
    public void close() {
        closing = true;
        running = false;
        wakeUp();
        try {
            thread.join(TimeUnit.SECONDS.toMillis(5));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Records the view's latest physical size ({@code width × height} physical pixels) and asks for a frame. Any
     * thread; never blocks. Sizes sent faster than frames are drawn coalesce to the latest; nothing is drawn until
     * this supplies a first size.
     *
     * @param width width in physical pixels; values below 1 are clamped to 1
     * @param height height in physical pixels; values below 1 are clamped to 1
     */
    void resize(int width, int height) {
        if (!running) {
            return;
        }
        requestedSize.set(new QualityPreset.TargetSize(Math.max(1, width), Math.max(1, height)));
        frameRequested.set(true);
        wakeUp();
    }

    /**
     * Runs {@code task} on the render thread before the next frame. Any thread; never blocks. Fails with
     * {@link IllegalStateException} once stopped.
     *
     * @param task what to run on the render thread
     * @param <T> result type
     * @return the task's result or failure
     */
    <T> CompletableFuture<T> submit(Callable<T> task) {
        Objects.requireNonNull(task, "task");
        CompletableFuture<T> result = new CompletableFuture<>();
        if (!running) {
            result.completeExceptionally(new IllegalStateException("the render thread has stopped"));
            return result;
        }
        PendingTask<T> pending = new PendingTask<>(task, result);
        messages.add(pending);
        if (!running && messages.remove(pending)) {
            pending.cancelStopped();
        }
        return result;
    }

    /**
     * Reference-counted token asking the render loop to draw frames back to back without the 1 ms in-flight poll
     * sleep while a view size is known, so {@link GpuBench} keeps discrete GPU clocks up without busy-spinning its
     * own thread. Closing the returned token is idempotent; once the last token closes, the loop returns to
     * on-demand polling immediately.
     *
     * @return an idempotent token keeping continuous framing active until closed
     */
    AutoCloseable continuousFrames() {
        if (continuousCount.getAndIncrement() == 0 && running) {
            wakeUp();
        }
        AtomicBoolean closed = new AtomicBoolean();
        return () -> {
            if (closed.compareAndSet(false, true)) {
                continuousCount.decrementAndGet();
            }
        };
    }

    /**
     * Tells whether the render thread has ended, without attaching a dependent stage to {@link #stopped()}.
     *
     * @return {@code true} once {@link #stopped()} has completed
     */
    boolean isStopped() {
        return stopped.isDone();
    }

    /**
     * Atomically replaces the GPU-time listener and returns the previous one so {@link GpuBench} can restore an
     * earlier listener cleanly in {@code finally}.
     *
     * @param listener the new listener, or {@code null} to stop measuring
     * @return the listener that was installed before this call, or {@code null}
     */
    DoubleConsumer swapGpuTimeListener(DoubleConsumer listener) {
        return gpuTimeListener.getAndSet(listener);
    }

    /**
     * Clears any pending frame request, waits for in-flight GPU work to finish, drops all outstanding GPU timer
     * results, and restores {@code previous} atomically on the render thread so no in-flight bench frame can leak a
     * timing to it. Render thread only; for {@link GpuBench}.
     *
     * @param previous the listener to restore, or {@code null} to stop measuring
     */
    void drainAndRestoreGpuTimeListener(DoubleConsumer previous) {
        checkRenderThread();
        gpuTimeListener.set(null);
        frameRequested.set(false);
        glFinish();
        gpuTimer.poll(null);
        gpuTimeListener.set(previous);
    }

    /**
     * Waits for the GPU to finish every frame drawn so far ({@code glFinish}), then hands each outstanding GPU time
     * to the current listener at once (or drops them, with none set). Render thread only; for tests.
     */
    void finishGpuTimes() {
        checkRenderThread();
        glFinish();
        gpuTimer.poll(gpuTimeListener.get());
    }

    /**
     * Returns how many distinct 3D swirl volumes have been baked so far. Render thread only; for tests.
     *
     * @return count of baked swirl volumes
     */
    int bakedSwirls() {
        checkRenderThread();
        return swirls.baked();
    }

    /**
     * Returns how many triangles the uploaded mesh for {@code kind} draws. Render thread only; for tests.
     *
     * @param kind the Die Kind
     * @return triangle count
     */
    int drawnTriangles(DieKind kind) {
        checkRenderThread();
        return meshes.get(Objects.requireNonNull(kind, "kind")).triangleCount();
    }

    /**
     * Returns a snapshot of {@link RenderSurface}'s FBO handles and active optional attachments. Render thread only;
     * for tests.
     *
     * @return current framebuffer diagnostics
     */
    FboDiagnostics fboDiagnostics() {
        checkRenderThread();
        return surface.diagnostics();
    }

    /**
     * A matrix as the column-major floats {@code glUniformMatrix4fv} takes untransposed. Read element by element:
     * JOML's own array copies go through {@code sun.misc.Unsafe} unless told not to, which JDK 27 warns about.
     *
     * @param m the matrix to pack
     * @return 16 column-major floats
     */
    static float[] columns(Matrix4dc m) {
        return new float[] {
            (float) m.m00(), (float) m.m01(), (float) m.m02(), (float) m.m03(),
            (float) m.m10(), (float) m.m11(), (float) m.m12(), (float) m.m13(),
            (float) m.m20(), (float) m.m21(), (float) m.m22(), (float) m.m23(),
            (float) m.m30(), (float) m.m31(), (float) m.m32(), (float) m.m33(),
        };
    }

    private void wakeUp() {
        // One pending wake is enough; this keeps a burst of messages from filling the queue with no-ops.
        if (wakePending.compareAndSet(false, true)) {
            messages.add(WAKE);
        }
    }

    private void run(CompletableFuture<GlDriver> ready) {
        renderThread = Thread.currentThread();
        try {
            // The floor, unless a dev or test run raises it to force the fail-fast (GlVersion.REQUIRE_PROPERTY).
            context = GlContext.create(GlVersion.required(System.getProperty(GlVersion.REQUIRE_PROPERTY)));
            surface = new RenderSurface();
            gpuTimer = new GpuTimer();
            transport.open(this::wakeUp);
            transportOpen = true;
            initAssets();
        } catch (Throwable t) {
            running = false;
            try {
                failPendingMessages();
                release();
            } catch (Throwable cleanupError) {
                t.addSuppressed(cleanupError);
            } finally {
                ready.completeExceptionally(t);
                stopped.completeExceptionally(t);
            }
            return;
        }
        ready.complete(context.driver());
        Throwable death = null;
        try {
            loop();
        } catch (Throwable t) {
            death = t;
            // Rethrown as well, so the thread's uncaught-exception handler (the app's failure guard) sees it.
            throw t;
        } finally {
            running = false;
            failPendingMessages();
            Throwable releaseError = null;
            try {
                release();
            } catch (Throwable cleanupError) {
                if (death != null) {
                    death.addSuppressed(cleanupError);
                } else {
                    death = cleanupError;
                    releaseError = cleanupError;
                }
            } finally {
                ended(death);
            }
            if (releaseError != null) {
                rethrow(releaseError);
            }
        }
    }

    private void initAssets() {
        trayRenderer = new TrayRenderer();
        trayRenderer.init(SHADOW_UNIT, RAW_SHADOW_UNIT);
        trayRendererReady = true;

        program = Shaders.program("die.vert", "die.frag");
        modelUniform = glGetUniformLocation(program, "uModel");
        viewProjectionUniform = glGetUniformLocation(program, "uViewProjection");
        eyeUniform = glGetUniformLocation(program, "uEye");
        mmPerUvUniform = glGetUniformLocation(program, "uMmPerUv");
        facesUniform = glGetUniformLocation(program, "uFaces");
        faceCountUniform = glGetUniformLocation(program, "uFaceCount");
        volumeStepsUniform = glGetUniformLocation(program, "uVolumeSteps");
        parallaxSamplesUniform = glGetUniformLocation(program, "uParallaxSamples");
        parallaxShadowSamplesUniform = glGetUniformLocation(program, "uParallaxShadowSamples");
        glowUniform = glGetUniformLocation(program, "uGlow");
        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program, "uMask"), MASK_UNIT);
        glUniform1i(glGetUniformLocation(program, "uSlope"), SLOPE_UNIT);
        glUniform1i(glGetUniformLocation(program, "uBackground"), BACKGROUND_UNIT);
        glUniform1f(glGetUniformLocation(program, "uDepth"), (float) NumeralAtlas.VISIBLE_DEPTH_MM);
        diceSetUniforms = new DiceSetUniforms(program, SWIRL_UNIT);
        lightUniforms = new LightUniforms(program, SHADOW_UNIT, RAW_SHADOW_UNIT);
        glUseProgram(0);

        opaquePass = new OpaquePassCopy();
        swirls = new SwirlVolumes();
        shadowMap = new ShadowMap();

        // One upload per Die Kind: the d10 and d% share a solid but not their Numerals, so not their UVs either.
        // The 7 atlases are most of the launch's wait (ADR-0014's 3 s), so they are rasterised on CPU threads in
        // parallel while this thread uploads the meshes; every GL upload stays here, on the render thread.
        Map<DieKind, NumeralLayout> layouts = new EnumMap<>(DieKind.class);
        for (DieKind kind : DieKind.values()) {
            layouts.put(kind, NumeralLayout.of(kind));
        }
        List<DieKind> largestFirst = layouts.keySet().stream()
                .sorted(Comparator.comparingInt((DieKind kind) -> layouts.get(kind).grid()).reversed())
                .toList();
        int threads = Math.clamp(Runtime.getRuntime().availableProcessors(), 1, ATLAS_THREADS);
        ExecutorService rasteriser = Executors.newFixedThreadPool(threads,
                Thread.ofPlatform().name("andysdice-atlas-", 0).daemon(true).factory());
        try {
            Map<DieKind, Future<NumeralAtlas>> rasterised = new EnumMap<>(DieKind.class);
            for (DieKind kind : largestFirst) {
                NumeralLayout layout = layouts.get(kind);
                rasterised.put(kind, rasteriser.submit(() -> NumeralAtlas.rasterise(layout)));
            }
            for (DieKind kind : DieKind.values()) {
                meshes.put(kind, new GlMesh(kind));
                faceTables.put(kind, layouts.get(kind).faceTable());
            }
            for (DieKind kind : largestFirst) {
                // Removed as it is uploaded, so each atlas's arrays can be collected as soon as they are on the GPU.
                atlases.put(kind, new GlAtlas(await(rasterised.remove(kind))));
            }
        } finally {
            rasteriser.shutdownNow();
        }
    }

    private static NumeralAtlas await(Future<NumeralAtlas> atlas) {
        try {
            return atlas.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while rasterising the numeral atlases", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (e.getCause() instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("a numeral atlas couldn't be rasterised", e.getCause());
        }
    }

    private void ended(Throwable death) {
        if (death != null) {
            stopped.completeExceptionally(death);
        } else if (closing) {
            stopped.complete(null);
        } else {
            // The loop only returns by itself when the thread is interrupted.
            stopped.completeExceptionally(new IllegalStateException("the render thread stopped without being"
                    + " closed"));
        }
    }

    private void loop() {
        boolean busy = false;
        while (running) {
            boolean continuous = continuousCount.get() > 0 && viewSize != null;
            Runnable message;
            if (continuous) {
                if (Thread.interrupted()) {
                    return;
                }
                message = messages.poll();
            } else {
                try {
                    message = messages.poll(busy ? IN_FLIGHT_POLL_MILLIS : IDLE_POLL_MILLIS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    return;
                }
            }
            boolean processedMessage = false;
            while (message != null) {
                if (message == WAKE) {
                    wakePending.set(false);
                } else {
                    message.run();
                    processedMessage = true;
                }
                message = messages.poll();
            }
            context.pumpEvents();
            String lost = context.lostReason();
            if (lost != null) {
                throw new GlContextLostException("the OpenGL driver reported the context lost: " + lost);
            }
            recordRequestedSize();
            continuous = continuousCount.get() > 0 && viewSize != null;
            boolean wanted = (frameRequested.get() || continuous) && viewSize != null;
            boolean drew = false;
            if (wanted && transport.canSubmit()) {
                // Cleared before drawing, so a request that arrives meanwhile gets a frame of its own.
                frameRequested.set(false);
                drawFrame();
                drew = true;
                wanted = continuousCount.get() > 0 && viewSize != null;
            }
            // GPU times of frames the GPU has finished; never waits on one it hasn't.
            gpuTimer.poll(gpuTimeListener.get());
            boolean inFlight = transport.pump();
            busy = inFlight || wanted;
            if (continuous && !drew && !processedMessage) {
                Thread.onSpinWait();
            }
        }
    }

    private void recordRequestedSize() {
        QualityPreset.TargetSize size = requestedSize.getAndSet(null);
        if (size != null) {
            viewSize = size;
        }
    }

    private void drawFrame() {
        // Snapshot once: surface planning, Quality Preset levers and scene contents come from one hand-over.
        RenderFrame drawing = latestFrame.get();
        SurfacePlan plan = surface.plan(viewSize.width(), viewSize.height(), drawing.qualityPreset());
        // Prepare FBO storage before gpuTimer.begin(), so reallocation never skews measured GPU frame times.
        surface.prepare(plan);
        boolean timed = gpuTimeListener.get() != null;
        if (timed) {
            gpuTimer.begin();
        }
        surface.bindDrawFramebuffer();
        glViewport(0, 0, plan.drawWidth(), plan.drawHeight());
        drawScene(plan.drawWidth(), plan.drawHeight(), drawing);
        surface.resolveToOutput();
        if (timed) {
            gpuTimer.end();
        }
        // Readback runs outside the timer bracket (ADR-0014).
        surface.bindOutputForReading();
        transport.submit(plan.targetWidth(), plan.targetHeight());
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }

    private void drawScene(int width, int height, RenderFrame drawing) {
        int clear = drawing.clearColour();
        glClearColor(((clear >> 16) & 0xff) / 255f, ((clear >> 8) & 0xff) / 255f, (clear & 0xff) / 255f, 1);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        List<Die> drawn = drawing.dice();
        Tray shown = drawing.trayOrNull();
        if (drawn.isEmpty() && shown == null) {
            return;
        }
        QualityPreset quality = drawing.qualityPreset();
        Camera view = drawing.camera();
        DiceSet set = drawing.diceSet();
        LightRig rig = drawing.lightRig();

        // The key light's shadow map first, into its own framebuffer: every Die, and the Tray's walls.
        LightView lightView = LightView.of(rig, view);
        shadowMap.begin(lightView, quality.shadowMapPx());
        for (Die die : drawn) {
            shadowMap.model(columns(new Matrix4d().translation(die.position()).rotate(die.orientation())));
            meshes.get(die.kind()).draw();
        }
        if (shown != null) {
            shadowMap.model(IDENTITY);
            trayRenderer.drawCasters(shown);
        }
        shadowMap.end();
        shadowMap.bind(SHADOW_UNIT, RAW_SHADOW_UNIT);

        glUseProgram(program);
        // Before the depth test and culling go on, and before the Tray is drawn: a first use of a swirled Dice Set
        // bakes its volume here, with a full-screen triangle into a framebuffer of its own.
        diceSetUniforms.apply(set, swirls);
        glUniform1i(volumeStepsUniform, drawing.volumeSteps());
        glUniform2f(parallaxSamplesUniform, quality.parallaxMinSamples(), quality.parallaxMaxSamples());
        glUniform1i(parallaxShadowSamplesUniform, quality.parallaxShadowSamples());
        double distance = view.eye().distance(view.target());
        // Near and far bracket everything within a metre of the target, which holds any Tray and its Dice.
        double near = Math.max(1, distance - 1000);
        double far = distance + 1000;
        Matrix4d viewProjection = new Matrix4d()
                .perspective(Math.toRadians(view.fovYDegrees()), (double) width / height, near, far)
                .lookAt(view.eye(), view.target(), new Vector3d(0, 1, 0));
        float[] viewProjectionColumns = columns(viewProjection);
        glEnable(GL_DEPTH_TEST);
        if (shown != null) {
            // The Tray before the Dice, and with no culling: its walls are seen from both sides.
            trayRenderer.draw(shown, viewProjectionColumns, view.eye(), rig, lightView, drawn, quality.shadowTaps());
        }
        if (set.translucent() && !drawn.isEmpty()) {
            // Everything opaque is drawn by now (the Tray), so this is what the translucent Dice refract.
            opaquePass.copy(width, height);
        }
        // Bound after the Tray, which has texture units of its own to set.
        opaquePass.bind(BACKGROUND_UNIT);
        // Back faces culled: the meshes wind counter-clockwise from outside, so a wrongly wound one shows.
        glEnable(GL_CULL_FACE);
        glCullFace(GL_BACK);
        glUseProgram(program);

        glUniformMatrix4fv(viewProjectionUniform, false, viewProjectionColumns);
        glUniform3f(eyeUniform, (float) view.eye().x(), (float) view.eye().y(), (float) view.eye().z());
        lightUniforms.apply(rig, lightView, quality.shadowTaps());
        for (int slot = 0; slot < drawn.size(); slot++) {
            Die die = drawn.get(slot);
            diceSetUniforms.seed(slot);
            Matrix4d model = new Matrix4d().translation(die.position()).rotate(die.orientation());
            glUniformMatrix4fv(modelUniform, false, columns(model));
            GlAtlas atlas = atlases.get(die.kind());
            atlas.bind(MASK_UNIT, SLOPE_UNIT);
            glUniform1f(mmPerUvUniform, atlas.mmPerUv());
            float[] faces = faceTables.get(die.kind());
            glUniform4fv(facesUniform, faces);
            glUniform1i(faceCountUniform, faces.length / FACE_TABLE_FLOATS);
            glUniform1f(glowUniform, (float) die.glow());
            meshes.get(die.kind()).draw();
        }
        glUseProgram(0);
        shadowMap.unbind(SHADOW_UNIT, RAW_SHADOW_UNIT);
        glDisable(GL_CULL_FACE);
        glDisable(GL_DEPTH_TEST);
    }

    private void failPendingMessages() {
        Runnable pending;
        while ((pending = messages.poll()) != null) {
            if (pending instanceof PendingTask<?> task) {
                task.cancelStopped();
            }
        }
    }

    /** Releases whatever startup got as far as making, in reverse order. */
    private void release() {
        Throwable failure = null;
        failure = runReleaseStep(failure, this::disposeAssets);
        if (transportOpen) {
            transportOpen = false;
            failure = runReleaseStep(failure, transport::close);
        }
        if (gpuTimer != null) {
            GpuTimer timer = gpuTimer;
            gpuTimer = null;
            failure = runReleaseStep(failure, timer::delete);
        }
        if (surface != null) {
            RenderSurface ownedSurface = surface;
            surface = null;
            failure = runReleaseStep(failure, ownedSurface::delete);
        }
        if (context != null) {
            GlContext ownedContext = context;
            context = null;
            failure = runReleaseStep(failure, ownedContext::close);
        }
        if (failure != null) {
            rethrow(failure);
        }
    }

    private void disposeAssets() {
        Throwable failure = null;
        for (GlAtlas atlas : atlases.values()) {
            failure = runReleaseStep(failure, atlas::delete);
        }
        atlases.clear();
        for (GlMesh mesh : meshes.values()) {
            failure = runReleaseStep(failure, mesh::delete);
        }
        meshes.clear();
        faceTables.clear();
        if (shadowMap != null) {
            ShadowMap owned = shadowMap;
            shadowMap = null;
            failure = runReleaseStep(failure, owned::delete);
        }
        if (swirls != null) {
            SwirlVolumes owned = swirls;
            swirls = null;
            failure = runReleaseStep(failure, owned::delete);
        }
        if (opaquePass != null) {
            OpaquePassCopy owned = opaquePass;
            opaquePass = null;
            failure = runReleaseStep(failure, owned::delete);
        }
        if (program != 0) {
            int owned = program;
            program = 0;
            failure = runReleaseStep(failure, () -> glDeleteProgram(owned));
        }
        if (trayRendererReady) {
            trayRendererReady = false;
            TrayRenderer owned = trayRenderer;
            trayRenderer = null;
            failure = runReleaseStep(failure, owned::dispose);
        }
        if (failure != null) {
            rethrow(failure);
        }
    }

    private static Throwable runReleaseStep(Throwable primary, Runnable step) {
        try {
            step.run();
            return primary;
        } catch (Throwable t) {
            if (primary == null) {
                return t;
            }
            primary.addSuppressed(t);
            return primary;
        }
    }

    private static void rethrow(Throwable failure) {
        switch (failure) {
            case RuntimeException runtime -> throw runtime;
            case Error error -> throw error;
            default -> throw new IllegalStateException("releasing GL resources failed", failure);
        }
    }
}
