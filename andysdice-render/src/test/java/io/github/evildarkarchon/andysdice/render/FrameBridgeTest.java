package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.lwjgl.opengl.GL20C.GL_FRAGMENT_SHADER;
import static org.lwjgl.opengl.GL20C.glDeleteProgram;
import static org.lwjgl.opengl.GL20C.glIsProgram;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSet;
import io.github.evildarkarchon.andysdice.core.diceset.DiceSetFile;
import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javafx.scene.Scene;
import javafx.scene.image.Image;
import javafx.scene.layout.Pane;
import javafx.stage.Stage;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;

/**
 * The whole bridge on a real GL 3.3 core context (ADR-0002, ADR-0005): {@link DiceRenderer} draws into its unified
 * framebuffer surface, frames come back through the PBO ring and are presented by JavaFX (headless here) through a
 * {@code PixelBuffer}. Without a 3.3 context {@link #startRenderer} throws and every test here fails; none is ever
 * skipped.
 *
 * <p>One renderer serves the whole class, as one serves the whole app run.
 */
@Tag("gl")
class FrameBridgeTest {

    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final int INITIAL_WIDTH = 64;
    private static final int INITIAL_HEIGHT = 48;
    private static final int OPAQUE_BLUE = 0xff0000ff;

    private static final RenderFrame CENTRE_DIE = RenderFrame.EMPTY
            .withCamera(new Camera(new Vector3d(0, 25, -50), new Vector3d(), 32))
            .withDice(List.of(new Die(DieKind.D20, new Vector3d(), new Quaterniond())));

    private static Stage stage;
    private static FrameView view;
    private static SpyTransport spy;
    private static DiceRenderer renderer;

    /** Wraps {@link FrameView#transport()}, recording render-thread identity, GL context and submitted sizes. */
    private static final class SpyTransport implements FrameTransport {
        private final FrameTransport delegate;
        final Set<Thread> threads = ConcurrentHashMap.newKeySet();
        final Set<GLCapabilities> contexts = ConcurrentHashMap.newKeySet();
        final List<String> sizes = new CopyOnWriteArrayList<>();

        SpyTransport(FrameTransport delegate) {
            this.delegate = delegate;
        }

        @Override
        public void open(Runnable wakeUp) {
            record();
            delegate.open(wakeUp);
        }

        @Override
        public boolean canSubmit() {
            record();
            return delegate.canSubmit();
        }

        @Override
        public void submit(int width, int height) {
            record();
            sizes.add(width + "x" + height);
            delegate.submit(width, height);
        }

        @Override
        public boolean pump() {
            record();
            return delegate.pump();
        }

        @Override
        public void close() {
            record();
            delegate.close();
        }

        private void record() {
            threads.add(Thread.currentThread());
            contexts.add(GL.getCapabilities());
        }
    }

    @BeforeAll
    static void startRenderer() throws Exception {
        HeadlessFx.start();
        view = HeadlessFx.call(() -> {
            FrameView v = new FrameView();
            // Unmanaged, so the tests set its size directly.
            v.setManaged(false);
            stage = new Stage();
            stage.setScene(new Scene(new Pane(v), 200, 150));
            stage.show();
            return v;
        });
        spy = new SpyTransport(view.transport());
        renderer = DiceRenderer.start(spy, CENTRE_DIE);
        HeadlessFx.call(() -> {
            view.setOnTargetSizeChanged(renderer::resize);
            view.resizeRelocate(0, 0, INITIAL_WIDTH, INITIAL_HEIGHT);
            return null;
        });
    }

    @AfterAll
    static void stopRenderer() {
        if (renderer != null) {
            renderer.close();
        }
    }

    @Test
    void theRenderersShadersCompileAndLink() throws Exception {
        boolean linked = renderer.submit(() -> {
            int program = Shaders.program("die.vert", "die.frag");
            boolean ok = glIsProgram(program);
            glDeleteProgram(program);
            return ok;
        }).get(10, TimeUnit.SECONDS);

        assertThat(linked).isTrue();
    }

    @Test
    void aShaderThatDoesNotCompileFailsWithItsInfoLog() {
        Throwable failure = catchThrowable(() -> renderer.submit(() -> Shaders.compile(GL_FRAGMENT_SHADER,
                "#version 330 core\nvoid main() { undefined_function(); }\n", "broken.frag"))
                .get(10, TimeUnit.SECONDS));

        assertThat(failure).isInstanceOf(ExecutionException.class)
                .cause().isInstanceOf(IllegalStateException.class).hasMessageContaining("broken.frag");
    }

    @Test
    void framesAreDeliveredThroughTheBridge() throws Exception {
        long expectedWidth = physicalWidth(INITIAL_WIDTH);
        long expectedHeight = physicalHeight(INITIAL_HEIGHT);
        long before = view.framesPresented();
        renderer.render(CENTRE_DIE);

        assertThat(HeadlessFx.await(() -> view.framesPresented() > before
                && view.image() != null
                && view.image().getWidth() == expectedWidth
                && view.image().getHeight() == expectedHeight
                && argbAt(0, 0) == RenderFrame.BACKGROUND_ARGB, WAIT)).isTrue();
        Image shown = HeadlessFx.call(view::image);
        assertThat(shown.getWidth()).isEqualTo(expectedWidth);
        assertThat(shown.getHeight()).isEqualTo(expectedHeight);
        int corner = HeadlessFx.call(() -> shown.getPixelReader().getArgb(0, 0));
        int centre = HeadlessFx.call(() ->
                shown.getPixelReader().getArgb((int) shown.getWidth() / 2, (int) shown.getHeight() / 2));
        assertThat(corner).isEqualTo(RenderFrame.BACKGROUND_ARGB);
        assertThat(centre).as("the Die covers the centre").isNotEqualTo(RenderFrame.BACKGROUND_ARGB);
    }

    @Test
    void framesArriveUprightWithTrueColours() throws Exception {
        // Pure matte bright-red Die placed above the camera target (+y) over a pure blue backdrop:
        // upright row flipping puts the Die in the upper half and blue in the bottom half, while true RGB/BGRA
        // channel ordering keeps the backdrop pure blue (0xff0000ff) and the Die unmistakably red (red >> blue).
        DiceSet brightRed = DiceSetFile.parse("bright-red",
                "format = 1\nbase = #ff0000\nroughness = 0.85\nink = #ff0000\n");
        RenderFrame upperRedOverBlue = RenderFrame.EMPTY
                .withDiceSet(brightRed)
                .withClearColour(OPAQUE_BLUE)
                .withCamera(new Camera(new Vector3d(0, 0, -90), new Vector3d(0, 0, 0), 32))
                .withDice(List.of(new Die(DieKind.D6, new Vector3d(0, 12, 0), new Quaterniond())));
        long before = view.framesPresented();
        try {
            renderer.render(upperRedOverBlue);

            assertThat(HeadlessFx.await(() -> view.framesPresented() > before
                    && argbAt(0, 0) == OPAQUE_BLUE, WAIT)).isTrue();
            int width = HeadlessFx.call(() -> (int) view.image().getWidth());
            int height = HeadlessFx.call(() -> (int) view.image().getHeight());
            int upperCentre = HeadlessFx.call(() -> view.image().getPixelReader().getArgb(width / 2, height / 4));
            int lowerCentre = HeadlessFx.call(() -> view.image().getPixelReader().getArgb(width / 2, height * 3 / 4));
            int bottomCorner = HeadlessFx.call(() -> view.image().getPixelReader().getArgb(0, height - 1));

            assertThat(lowerCentre).as("bottom half is pure blue backdrop").isEqualTo(OPAQUE_BLUE);
            assertThat(bottomCorner).as("bottom corner is pure blue backdrop").isEqualTo(OPAQUE_BLUE);
            assertThat(upperCentre).as("upper half holds the red Die").isNotEqualTo(OPAQUE_BLUE);
            int r = (upperCentre >> 16) & 0xff;
            int g = (upperCentre >> 8) & 0xff;
            int b = upperCentre & 0xff;
            assertThat(r).as("red channel of upper-half Die pixel %08x", upperCentre)
                    .isGreaterThan(100)
                    .isGreaterThan(g * 2)
                    .isGreaterThan(b * 2);
        } finally {
            long restore = view.framesPresented();
            renderer.render(CENTRE_DIE);
            assertThat(HeadlessFx.await(() -> view.framesPresented() > restore
                    && argbAt(0, 0) == RenderFrame.BACKGROUND_ARGB, WAIT)).isTrue();
        }
    }

    @Test
    void resizingResizesTheRenderTargetWithoutHangingOrANewContext() throws Exception {
        long initialWidth = physicalWidth(INITIAL_WIDTH);
        long initialHeight = physicalHeight(INITIAL_HEIGHT);
        renderer.render(CENTRE_DIE);
        assertThat(HeadlessFx.await(() -> view.image() != null
                && view.image().getWidth() == initialWidth
                && view.image().getHeight() == initialHeight, WAIT)).isTrue();
        FboDiagnostics before = renderer.submit(renderer::fboDiagnostics).get(10, TimeUnit.SECONDS);
        assertThat(before.outputFbo()).isPositive();

        try {
            // A burst of sizes, as a window drag gives, then the one that should stick.
            HeadlessFx.call(() -> {
                for (int i = 0; i < 30; i++) {
                    view.resizeRelocate(0, 0, 40 + i * 7, 30 + i * 5);
                }
                view.resizeRelocate(0, 0, 120, 90);
                return null;
            });
            renderer.render(CENTRE_DIE);
            long width = physicalWidth(120);
            long height = physicalHeight(90);

            assertThat(HeadlessFx.await(() -> view.image() != null && view.image().getWidth() == width
                    && view.image().getHeight() == height, WAIT)).isTrue();
            assertThat(spy.sizes).contains(width + "x" + height);
            assertThat(spy.contexts).as("one context, resized, never recreated").hasSize(1);

            FboDiagnostics after = renderer.submit(renderer::fboDiagnostics).get(10, TimeUnit.SECONDS);
            assertThat(after.outputFbo()).as("output FBO handle reused in place").isEqualTo(before.outputFbo());
            assertThat(after.sceneFbo()).as("scene FBO handle reused in place").isEqualTo(before.sceneFbo());
            assertThat(after.resolveFbo()).as("resolve FBO handle reused in place").isEqualTo(before.resolveFbo());
            assertThat(after.plan().targetWidth()).isEqualTo((int) width);
            assertThat(after.plan().targetHeight()).isEqualTo((int) height);
        } finally {
            HeadlessFx.call(() -> {
                view.resizeRelocate(0, 0, INITIAL_WIDTH, INITIAL_HEIGHT);
                return null;
            });
            renderer.render(CENTRE_DIE);
            assertThat(HeadlessFx.await(() -> view.image() != null
                    && view.image().getWidth() == initialWidth
                    && view.image().getHeight() == initialHeight, WAIT)).isTrue();
        }
    }

    @Test
    void physicalPixelScalingScalesTheRenderedFrame() throws Exception {
        double originalScaleX = HeadlessFx.call(() -> stage.getRenderScaleX());
        double originalScaleY = HeadlessFx.call(() -> stage.getRenderScaleY());
        long originalWidth = Math.round(INITIAL_WIDTH * originalScaleX);
        long originalHeight = Math.round(INITIAL_HEIGHT * originalScaleY);
        double scaled = originalScaleX == 1.5 ? 2.0 : 1.5;
        long scaledWidth = Math.round(INITIAL_WIDTH * scaled);
        long scaledHeight = Math.round(INITIAL_HEIGHT * scaled);
        try {
            HeadlessFx.call(() -> {
                stage.setRenderScaleX(scaled);
                stage.setRenderScaleY(scaled);
                return null;
            });

            assertThat(HeadlessFx.await(() -> view.image() != null
                    && view.image().getWidth() == scaledWidth
                    && view.image().getHeight() == scaledHeight, WAIT)).isTrue();
            assertThat(spy.sizes).contains(scaledWidth + "x" + scaledHeight);
        } finally {
            HeadlessFx.call(() -> {
                stage.setRenderScaleX(originalScaleX);
                stage.setRenderScaleY(originalScaleY);
                return null;
            });
            assertThat(HeadlessFx.await(() -> view.image() != null
                    && view.image().getWidth() == originalWidth
                    && view.image().getHeight() == originalHeight, WAIT)).isTrue();
        }
    }

    @Test
    void everyGlCallIsOnTheOneRenderThread() throws Exception {
        long before = view.framesPresented();
        renderer.render(CENTRE_DIE);
        assertThat(HeadlessFx.await(() -> view.framesPresented() > before, WAIT)).isTrue();

        assertThat(spy.threads).hasSize(1);
        Thread renderThread = spy.threads.iterator().next();
        assertThat(renderer.submit(Thread::currentThread).get(10, TimeUnit.SECONDS)).isSameAs(renderThread);
        // The JavaFX thread has no GL context at all; it only presents and sends messages.
        assertThat(HeadlessFx.call(() -> catchThrowable(GL::getCapabilities)))
                .isInstanceOf(IllegalStateException.class);
        // The transport refuses GL work from any other thread.
        assertThatThrownBy(() -> view.transport().submit(INITIAL_WIDTH, INITIAL_HEIGHT))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void thereIsOnlyOneRenderThreadPerRun() {
        assertThatThrownBy(() -> HeadlessFx.call(() -> DiceRenderer.start(view, RenderFrame.EMPTY)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reportsTheDriverItRendersWith() {
        // Into the build log: every machine's run, CI's Mesa job above all, then says which driver the gl tests ran
        // on (GALLIUM_DRIVER picks among several in one Mesa, and nothing else would show which one was used).
        System.getLogger(FrameBridgeTest.class.getName())
                .log(System.Logger.Level.INFO, "The gl tests run on OpenGL " + renderer.driver());
        assertThat(GlVersion.parse(renderer.driver().version()))
                .hasValueSatisfying(v -> assertThat(v.isAtLeast(GlVersion.FLOOR)).isTrue());
        assertThat(renderer.driver().renderer()).isNotBlank();
    }

    private static long physicalWidth(int logicalWidth) throws Exception {
        double scale = HeadlessFx.call(() -> view.getScene().getWindow().getRenderScaleX());
        return Math.round(logicalWidth * scale);
    }

    private static long physicalHeight(int logicalHeight) throws Exception {
        double scale = HeadlessFx.call(() -> view.getScene().getWindow().getRenderScaleY());
        return Math.round(logicalHeight * scale);
    }

    private static int argbAt(int x, int y) {
        Image image = view.image();
        return image == null ? 0 : image.getPixelReader().getArgb(x, y);
    }
}
