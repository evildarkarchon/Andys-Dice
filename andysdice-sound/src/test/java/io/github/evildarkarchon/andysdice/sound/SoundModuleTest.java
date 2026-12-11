package io.github.evildarkarchon.andysdice.sound;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.foreign.MemorySegment;
import java.lang.module.ModuleDescriptor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
    void exportsOnlyTheSixPublicTypes() throws Exception {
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
                ScreenProjection.class,
                AudioSink.class,
                SinkException.class,
                MixFormat.class);
    }

    @Test
    void soundOutputExposesOnlyTheDefaultAndOpenerStartFactories() {
        List<Integer> startArities = java.util.Arrays.stream(SoundOutput.class.getDeclaredMethods())
                .filter(method -> method.getName().equals("start"))
                .map(Method::getParameterCount)
                .toList();
        assertThat(startArities).containsExactlyInAnyOrder(3, 4);
    }
}
