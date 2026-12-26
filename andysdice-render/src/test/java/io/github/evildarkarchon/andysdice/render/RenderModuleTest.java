package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.evildarkarchon.andysdice.render.camera.CameraPose;
import io.github.evildarkarchon.andysdice.render.camera.CameraScript;
import io.github.evildarkarchon.andysdice.render.camera.Framing;
import io.github.evildarkarchon.andysdice.render.camera.TrayCamera;
import java.lang.foreign.MemorySegment;
import java.lang.module.ModuleDescriptor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.DoubleConsumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Checks that {@code render} is built and tested as the JPMS module the spec's §5 table describes: named
 * {@code io.github.evildarkarchon.andysdice.render}, depending only on {@code core}, and denied native access.
 * LWJGL makes the native calls, so the option set grants {@code org.lwjgl}, not this module.
 */
class RenderModuleTest {

    private static final Module MODULE = RenderModuleTest.class.getModule();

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
    void testsRunInsideTheNamedRenderModule() {
        assertThat(MODULE.getName()).isEqualTo("io.github.evildarkarchon.andysdice.render");
    }

    @Test
    void requiresOnlyCore() {
        assertThat(MODULE.getDescriptor().requires().stream()
                        .map(ModuleDescriptor.Requires::name)
                        .filter(name -> name.startsWith("io.github.evildarkarchon.andysdice."))
                        .collect(Collectors.toSet()))
                .containsExactly("io.github.evildarkarchon.andysdice.core");
    }

    /** Under {@code --illegal-native-access=deny} a restricted call from an ungranted module fails. */
    @Test
    @SuppressWarnings("restricted") // the restricted call is the point of the test
    void isDeniedNativeAccess() {
        assertThat(MODULE.isNativeAccessEnabled()).isFalse();
        assertThatThrownBy(() -> MemorySegment.NULL.reinterpret(1)).isInstanceOf(IllegalCallerException.class);
    }

    @Test
    void exportsOnlyRenderAndRenderCameraPackages() {
        Set<String> exports = MODULE.getDescriptor().exports().stream()
                .map(ModuleDescriptor.Exports::source)
                .collect(Collectors.toSet());
        assertThat(exports).containsExactlyInAnyOrder(
                "io.github.evildarkarchon.andysdice.render",
                "io.github.evildarkarchon.andysdice.render.camera");
        assertThat(MODULE.getPackages()).contains(
                "io.github.evildarkarchon.andysdice.render.mesh",
                "io.github.evildarkarchon.andysdice.render.numerals",
                "io.github.evildarkarchon.andysdice.render.tray");
    }

    @Test
    void exportsOnlyTheFourteenPublicTypesInRender() throws Exception {
        assertThat(publicTypesIn("io.github.evildarkarchon.andysdice.render")).containsExactlyInAnyOrder(
                DiceRenderer.class,
                RenderFrame.class,
                Die.class,
                Camera.class,
                FrameView.class,
                Look.class,
                LightRig.class,
                QualityPreset.class,
                GlDriver.class,
                GlUnavailableException.class,
                GlContextLostException.class,
                ThrowPlayback.class,
                Pickup.class,
                GpuBench.class);
    }

    @Test
    void exportsOnlyTheFourPublicTypesInRenderCamera() throws Exception {
        assertThat(publicTypesIn("io.github.evildarkarchon.andysdice.render.camera")).containsExactlyInAnyOrder(
                CameraPose.class,
                CameraScript.class,
                Framing.class,
                TrayCamera.class);
    }

    private static List<Class<?>> publicTypesIn(String packageName) throws Exception {
        Path classesRoot = Path.of(DiceRenderer.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path packageDir = classesRoot.resolve(packageName.replace('.', '/'));
        List<Class<?>> publicTypes = new ArrayList<>();
        try (Stream<Path> entries = Files.list(packageDir)) {
            for (Path entry : entries.toList()) {
                String fileName = entry.getFileName().toString();
                if (!fileName.endsWith(".class") || fileName.contains("$")) {
                    continue;
                }
                String className = packageName + "." + fileName.substring(0, fileName.length() - ".class".length());
                Class<?> type = Class.forName(className);
                if (Modifier.isPublic(type.getModifiers())) {
                    publicTypes.add(type);
                }
            }
        }
        return publicTypes;
    }

    @Test
    void diceRendererExposesOnlyItsSixPublicMethods() {
        List<Method> publicMethods = Arrays.stream(DiceRenderer.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()) && !method.isSynthetic())
                .toList();
        assertThat(publicMethods)
                .extracting(Method::getName)
                .containsExactlyInAnyOrder("start", "render", "setOnGpuTime", "driver", "stopped", "close");
        Method start = publicMethods.stream()
                .filter(method -> method.getName().equals("start"))
                .findFirst()
                .orElseThrow();
        assertThat(start.getParameterTypes()).containsExactly(FrameView.class, RenderFrame.class);
        Method render = publicMethods.stream()
                .filter(method -> method.getName().equals("render"))
                .findFirst()
                .orElseThrow();
        assertThat(render.getParameterTypes()).containsExactly(RenderFrame.class);
        Method setOnGpuTime = publicMethods.stream()
                .filter(method -> method.getName().equals("setOnGpuTime"))
                .findFirst()
                .orElseThrow();
        assertThat(setOnGpuTime.getParameterTypes()).containsExactly(DoubleConsumer.class);
        assertThat(DiceRenderer.class.getConstructors()).isEmpty();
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

    @Test
    void frameViewExposesOnlyItsTwoPublicMethods() {
        List<String> publicMethodNames = Arrays.stream(FrameView.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()) && !method.isSynthetic())
                .map(Method::getName)
                .toList();
        assertThat(publicMethodNames)
                .containsExactlyInAnyOrder("setOnTargetSizeChanged", "setOnFramePresented");
    }
}
