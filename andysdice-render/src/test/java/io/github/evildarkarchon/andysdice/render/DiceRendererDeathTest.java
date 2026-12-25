package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A {@link DiceRenderer} whose render thread dies reports the exact cause through {@link DiceRenderer#stopped()}
 * (spec §3.2 "Runtime failure"), tears down its GL objects and transport cleanly, and refuses further submitted work.
 * Tested through a test-local failing {@link FrameTransport} adapter with zero production fault hooks.
 *
 * <p>Starts the JVM's one GL context, so it runs in its own JVM (render's surefire doesn't reuse forks) and carries
 * the {@code gl} tag.
 */
@Tag("gl")
class DiceRendererDeathTest {

    /** Transport that accepts frames until armed with a failure, then throws it from {@link #submit}. */
    private static final class FailingTransport implements FrameTransport {

        private volatile RuntimeException failure;
        private final AtomicReference<Thread> openedOn = new AtomicReference<>();
        private final AtomicReference<Thread> closedOn = new AtomicReference<>();

        @Override
        public void open(Runnable wakeUp) {
            DiceRenderer.checkRenderThread();
            openedOn.set(Thread.currentThread());
        }

        @Override
        public boolean canSubmit() {
            DiceRenderer.checkRenderThread();
            return true;
        }

        @Override
        public void submit(int width, int height) {
            DiceRenderer.checkRenderThread();
            RuntimeException now = failure;
            if (now != null) {
                throw now;
            }
        }

        @Override
        public boolean pump() {
            DiceRenderer.checkRenderThread();
            return false;
        }

        @Override
        public void close() {
            DiceRenderer.checkRenderThread();
            closedOn.set(Thread.currentThread());
        }
    }

    @Test
    void aRenderThreadThatDiesCompletesStoppedWithExactCauseTearsDownAndRejectsFurtherSubmit() throws Exception {
        FailingTransport transport = new FailingTransport();
        // Null arguments fail before claiming the single-context guard, so real start still succeeds right after.
        assertThatThrownBy(() -> DiceRenderer.start(transport, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> DiceRenderer.start((FrameView) null, RenderFrame.EMPTY))
                .isInstanceOf(NullPointerException.class);

        DiceRenderer renderer = DiceRenderer.start(transport);
        try {
            CompletableFuture<Void> stopped = renderer.stopped().toCompletableFuture();
            assertThat(transport.openedOn.get()).isNotNull();
            assertThat(transport.openedOn.get().getName()).isEqualTo("andysdice-render");
            assertThat(renderer.driver().renderer()).isNotBlank();
            assertThatThrownBy(() -> renderer.render(null)).isInstanceOf(NullPointerException.class);

            renderer.resize(8, 8);
            renderer.submit(() -> null).get(30, TimeUnit.SECONDS);
            assertThat(stopped).as("a running renderer hasn't stopped").isNotDone();

            GlContextLostException lost = new GlContextLostException("the driver reset the GPU");
            transport.failure = lost;
            renderer.render(RenderFrame.EMPTY);

            assertThat(stopped).as("stopped fails with the exact cause that ended the thread")
                    .failsWithin(30, TimeUnit.SECONDS)
                    .withThrowableOfType(ExecutionException.class)
                    .havingCause().isSameAs(lost);

            assertThat(transport.closedOn.get())
                    .as("teardown closes the transport on the render thread")
                    .isSameAs(transport.openedOn.get());
            assertThat(renderer.submit(() -> null))
                    .as("the dead renderer rejects submitted work")
                    .failsWithin(30, TimeUnit.SECONDS)
                    .withThrowableOfType(ExecutionException.class)
                    .havingCause().isInstanceOf(IllegalStateException.class);
            // Quiet no-op for valid frames after death, still validating null.
            renderer.render(RenderFrame.EMPTY);
            assertThatThrownBy(() -> renderer.render(null)).isInstanceOf(NullPointerException.class);
        } finally {
            renderer.close();
            // Idempotent close.
            renderer.close();
        }
    }
}
