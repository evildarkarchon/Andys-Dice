package io.github.evildarkarchon.andysdice.sound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import java.lang.foreign.MemorySegment;
import java.lang.module.ModuleDescriptor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.random.RandomGenerator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Checks that {@code sound} is built and tested as the JPMS module the spec's §5 table describes: named
 * {@code io.github.evildarkarchon.andysdice.sound}, depending only on {@code core}, and denied native access.
 */
class SoundModuleTest {

    private static final Module MODULE = SoundModuleTest.class.getModule();

    @Test
    void testsRunInsideTheNamedSoundModule() {
        assertThat(MODULE.getName()).isEqualTo("io.github.evildarkarchon.andysdice.sound");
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
    void exportsOnlyTheSoundPackage() {
        assertThat(MODULE.getDescriptor().exports().stream()
                        .map(ModuleDescriptor.Exports::source)
                        .collect(Collectors.toSet()))
                .containsExactly("io.github.evildarkarchon.andysdice.sound");
    }

    @Test
    void exportsOnlyTheThreePublicTypes() throws Exception {
        Path classesRoot = Path.of(SoundOutput.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path packageDir = classesRoot.resolve("io/github/evildarkarchon/andysdice/sound");
        List<Class<?>> publicTypes = new ArrayList<>();
        try (Stream<Path> entries = Files.list(packageDir)) {
            for (Path entry : entries.toList()) {
                String fileName = entry.getFileName().toString();
                if (!fileName.endsWith(".class") || fileName.contains("$")) {
                    continue;
                }
                String className = "io.github.evildarkarchon.andysdice.sound."
                        + fileName.substring(0, fileName.length() - ".class".length());
                Class<?> type = Class.forName(className);
                if (Modifier.isPublic(type.getModifiers())) {
                    publicTypes.add(type);
                }
            }
        }
        assertThat(publicTypes).containsExactlyInAnyOrder(
                SoundOutput.class,
                SoundThrow.class,
                ScreenProjection.class);
    }

    @Test
    void soundOutputExposesOnlyItsEightPublicMethods() {
        List<Method> publicMethods = publicMethods(SoundOutput.class);
        assertThat(publicMethods)
                .extracting(Method::getName)
                .containsExactlyInAnyOrder("start", "play", "setVolume", "volume", "setMuted", "muted",
                        "setProjection", "close");
        Method start = publicMethods.stream()
                .filter(method -> method.getName().equals("start"))
                .findFirst()
                .orElseThrow();
        assertThat(start.getParameterTypes())
                .containsExactly(PlaybackClock.class, RandomGenerator.class, SoundOutput.Listener.class);
    }

    @Test
    void soundOutputListenerExposesOnlyZeroArgumentUnavailable() {
        List<Method> publicMethods = publicMethods(SoundOutput.Listener.class);
        assertThat(publicMethods)
                .extracting(Method::getName)
                .containsExactly("unavailable");
        assertThat(publicMethods.getFirst().getParameterTypes()).isEmpty();
    }

    private static List<Method> publicMethods(Class<?> type) {
        return Arrays.stream(type.getDeclaredMethods())
                .filter(method -> Modifier.isPublic(method.getModifiers()) && !method.isSynthetic())
                .toList();
    }
}
