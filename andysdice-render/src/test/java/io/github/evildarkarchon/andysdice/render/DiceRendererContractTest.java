package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.function.DoubleConsumer;
import org.junit.jupiter.api.Test;

/**
 * Pure non-GL contract tests for {@link DiceRenderer}: narrow public surface, eager null validation before claiming
 * the JVM's single-context guard, and thread-confinement checks. Pure Java, no GL.
 */
class DiceRendererContractTest {

    private static final FrameTransport NOOP_TRANSPORT = new FrameTransport() {
        @Override
        public void open(Runnable wakeUp) {}

        @Override
        public boolean canSubmit() {
            return true;
        }

        @Override
        public void submit(int width, int height) {}

        @Override
        public boolean pump() {
            return false;
        }

        @Override
        public void close() {}
    };

    @Test
    void exposesOnlyItsSixPublicMethodsAndNoPublicConstructors() {
        assertThat(DiceRenderer.class.getConstructors()).isEmpty();

        List<Method> publicMethods = Arrays.stream(DiceRenderer.class.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers()) && !m.isSynthetic())
                .toList();

        assertThat(publicMethods)
                .extracting(Method::getName)
                .containsExactlyInAnyOrder("start", "render", "setOnGpuTime", "driver", "stopped", "close");

        Method start = publicMethods.stream()
                .filter(m -> m.getName().equals("start"))
                .findFirst()
                .orElseThrow();
        assertThat(start.getParameterTypes()).containsExactly(FrameView.class, RenderFrame.class);

        Method render = publicMethods.stream()
                .filter(m -> m.getName().equals("render"))
                .findFirst()
                .orElseThrow();
        assertThat(render.getParameterTypes()).containsExactly(RenderFrame.class);

        Method setOnGpuTime = publicMethods.stream()
                .filter(m -> m.getName().equals("setOnGpuTime"))
                .findFirst()
                .orElseThrow();
        assertThat(setOnGpuTime.getParameterTypes()).containsExactly(DoubleConsumer.class);
    }

    @Test
    void startRejectsNullArgumentsWithoutClaimingTheSingleContextGuard() {
        assertThatThrownBy(() -> DiceRenderer.start((FrameView) null, RenderFrame.EMPTY))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> DiceRenderer.start((FrameView) null, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> DiceRenderer.start((FrameTransport) null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> DiceRenderer.start((FrameTransport) null, RenderFrame.EMPTY))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> DiceRenderer.start(NOOP_TRANSPORT, null))
                .isInstanceOf(NullPointerException.class);
        // Repeating still throws NullPointerException rather than IllegalStateException from a claimed guard.
        assertThatThrownBy(() -> DiceRenderer.start((FrameView) null, RenderFrame.EMPTY))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void checkRenderThreadRejectsNonRenderThread() {
        assertThatThrownBy(DiceRenderer::checkRenderThread)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(Thread.currentThread().getName());
    }
}
