package io.github.evildarkarchon.andysdice.app;

import static io.github.evildarkarchon.andysdice.app.RollExpressions.valid;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.evildarkarchon.andysdice.core.playback.PlaybackClock;
import io.github.evildarkarchon.andysdice.physics.PhysicsWorker;
import java.nio.file.Path;
import java.time.Duration;
import java.util.SplittableRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code --bench}'s Enter-to-first-motion timing (ADR-0014, ticket #61) through the real pipeline: Enter in the box,
 * pre-simulation with real Jolt on the physics worker, the first frame of the Throw drawn by the real GL renderer and
 * put on screen by the frame bridge. Only invariants; the bench itself judges the time against its budget.
 *
 * <p>Needs an OpenGL 3.3 context, so it is {@code gl}-tagged, and it starts the JVM's one render thread.
 */
@Tag("gl")
class FirstMotionTest {

    private static final Duration WAIT = Duration.ofSeconds(60);

    @TempDir
    private static Path dataFolder;

    private static PhysicsWorker worker;
    private static GlTray glTray;
    private static Stage stage;
    private static RollSession session;

    @BeforeAll
    static void startTheApp() throws Exception {
        HeadlessUiTest.startToolkit();
        PlaybackClock clock = new PlaybackClock();
        Generators generators = new Generators(new SplittableRandom(3), new SplittableRandom(5),
                new SplittableRandom(7));
        AtomicBoolean firstRunShown = new AtomicBoolean();
        worker = PhysicsWorker.start();
        HeadlessUiTest.onFx(() -> {
            glTray = GlTray.start(clock, new FailureGuard(null));
            // Set on the JavaFX thread before it can present the first-run frame, so that frame is heard.
            glTray.onFramePresented(() -> firstRunShown.set(true));
            stage = new Stage();
            session = RollSession.prepare(stage, dataFolder, clock, glTray, worker::submit)
                    .adapters(a -> a.withPulses(new HandPulses())
                            .withGenerators(generators)
                            .withAudio(SilentAudioSink::open))
                    .open();
        });
        // The empty first-run Tray is on screen before anything is timed.
        assertThat(HeadlessUiTest.await(firstRunShown::get, WAIT)).isTrue();
    }

    @AfterAll
    static void stopTheApp() throws Exception {
        HeadlessUiTest.onFx(() -> {
            try {
                if (stage != null) {
                    stage.close();
                }
            } finally {
                try {
                    if (session != null) {
                        session.close();
                    }
                } finally {
                    try {
                        if (glTray != null) {
                            glTray.close();
                        }
                    } finally {
                        if (worker != null) {
                            worker.close();
                        }
                    }
                }
            }
        });
    }

    @Test
    void itTimesEnterToTheFirstFrameOfTheThrowOnScreen() throws Exception {
        long start = System.nanoTime();

        CompletableFuture<Duration> timed = HeadlessUiTest.fromFx(() -> FirstMotion.time(session, glTray,
                valid(Bench.EXPRESSION)));
        Duration firstMotion = timed.get(WAIT.toSeconds(), TimeUnit.SECONDS);
        long elapsed = System.nanoTime() - start;

        assertThat(firstMotion).isPositive();
        assertThat(firstMotion.toNanos()).isLessThanOrEqualTo(elapsed);
        // By then the Roll is on the Tray and a frame of it has been shown: the timing only completes from the GL
        // Tray's frame-presented callback.
        ChainPlayback shown = HeadlessUiTest.fromFx(() -> glTray.showing());
        assertThat(shown).isNotNull();
        assertThat(shown.plan().dice()).hasSize(20);
        assertThat(shown.plan().throwChain().getFirst().thrown()).hasSize(20);
        assertThat(HeadlessUiTest.fromFx(() -> session.ui().expressionBox().getText()))
                .isEqualTo(Bench.EXPRESSION);
    }
}
