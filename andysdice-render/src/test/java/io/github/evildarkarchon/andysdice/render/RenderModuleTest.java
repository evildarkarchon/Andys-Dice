package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.foreign.MemorySegment;
import java.lang.module.ModuleDescriptor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
    void exportsOnlyTheSixteenPublicTypes() throws Exception {
        Path classesRoot = Path.of(DiceRenderer.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path packageDir = classesRoot.resolve("io/github/evildarkarchon/andysdice/render");
        List<Class<?>> publicTypes = new ArrayList<>();
        try (Stream<Path> entries = Files.list(packageDir)) {
            for (Path entry : entries.toList()) {
                String fileName = entry.getFileName().toString();
                if (!fileName.endsWith(".class") || fileName.contains("$")) {
                    continue;
                }
                String className = "io.github.evildarkarchon.andysdice.render."
                        + fileName.substring(0, fileName.length() - ".class".length());
                Class<?> type = Class.forName(className);
                if (Modifier.isPublic(type.getModifiers())) {
                    publicTypes.add(type);
                }
            }
        }
        assertThat(publicTypes).containsExactlyInAnyOrder(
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
                GpuBench.class,
                Gallery.class,
                HeadlessPlatform.class);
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
        assertThat(DiceRenderer.class.getConstructors()).isEmpty();
    }

    @Test
    void frameViewDoesNotExposeTransportPublicly() {
        List<String> publicMethodNames = Arrays.stream(FrameView.class.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()) && !method.isSynthetic())
                .map(Method::getName)
                .toList();
        assertThat(publicMethodNames)
                .contains("setOnTargetSizeChanged")
                .doesNotContain("transport");
    }
}
