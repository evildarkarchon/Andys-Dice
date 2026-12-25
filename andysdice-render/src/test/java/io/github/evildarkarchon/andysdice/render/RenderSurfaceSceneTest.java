package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.lwjgl.opengl.GL11C.GL_NO_ERROR;
import static org.lwjgl.opengl.GL11C.glGetError;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSet;
import io.github.evildarkarchon.andysdice.core.diceset.DiceSetCatalogue;
import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.tray.BuiltInTrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.DoubleConsumer;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Verifies {@link RenderSurface}'s on-demand attachment allocation, ADR-0002 FBO handle reuse, VRAM reclamation on
 * mode switches (including the direct {@code !needsScene} path at {@code 1x1} Low), and
 * {@link CaptureTransport#take(DiceRenderer, RenderFrame)} / {@code take(..., width, height)} on a real OpenGL 3.3
 * core context.
 */
@Tag("gl")
class RenderSurfaceSceneTest {

    private static final int SIZE = 160;
    private static final Camera CLOSE_UP = new Camera(new Vector3d(0, 60, -70), new Vector3d(0, 8, 0), 32);
    private static final List<Die> TWO_DICE = List.of(
            new Die(DieKind.D20, new Vector3d(-12, 11, 0), new Quaterniond().rotationXYZ(0.4, 0.7, 0.2)),
            new Die(DieKind.D6, new Vector3d(14, 8, 4), new Quaterniond().rotationXYZ(-0.3, 0.2, 0.9)));

    private static CaptureTransport capture;
    private static DiceRenderer renderer;

    @BeforeAll
    static void startRenderer() {
        capture = new CaptureTransport();
        renderer = DiceRenderer.start(capture);
    }

    @AfterAll
    static void stopRenderer() {
        if (renderer != null) {
            renderer.close();
        }
    }

    @Test
    void captureTakeValidatesNullArgumentsEagerly() {
        assertThatThrownBy(() -> capture.take((DiceRenderer) null, RenderFrame.EMPTY))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> capture.take(renderer, null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> capture.take((DiceRenderer) null, RenderFrame.EMPTY, SIZE, SIZE))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> capture.take(renderer, null, SIZE, SIZE))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void allocatesAttachmentsStrictlyOnDemandReusesFboHandlesAndReclaimsUnusedAttachments() throws Exception {
        RenderFrame base = RenderFrame.EMPTY
                .withTray(BuiltInTrays.defaultTray())
                .withCamera(CLOSE_UP)
                .withDice(TWO_DICE);

        drainGlErrors();

        // 1. LOW: output colour-only + single-sampled sceneFbo; resolveFbo never even generated yet.
        Still low = capture.take(renderer, base.withQualityPreset(QualityPreset.LOW), SIZE, SIZE)
                .get(20, TimeUnit.SECONDS);
        FboDiagnostics lowDiag = diagnostics();
        assertNoGlError("LOW 160x160");
        assertThat(low.width()).isEqualTo(SIZE);
        assertThat(low.height()).isEqualTo(SIZE);
        assertThat(lowDiag.outputFbo()).isPositive();
        assertThat(lowDiag.sceneFbo()).isPositive();
        assertThat(lowDiag.resolveFbo()).isZero();
        assertThat(lowDiag.hasOutputDepth()).isFalse();
        assertThat(lowDiag.hasScene()).isTrue();
        assertThat(lowDiag.hasResolve()).isFalse();

        int outputFbo = lowDiag.outputFbo();
        int sceneFbo = lowDiag.sceneFbo();

        // 2. MEDIUM: allocates resolveFbo + resolveColour on demand; reuses outputFbo and sceneFbo.
        Still medium = capture.take(renderer, base.withQualityPreset(QualityPreset.MEDIUM))
                .get(20, TimeUnit.SECONDS);
        FboDiagnostics mediumDiag = diagnostics();
        assertNoGlError("MEDIUM 160x160");
        assertThat(medium.width()).isEqualTo(SIZE);
        assertThat(medium.height()).isEqualTo(SIZE);
        assertThat(mediumDiag.outputFbo()).isEqualTo(outputFbo);
        assertThat(mediumDiag.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(mediumDiag.hasOutputDepth()).isFalse();
        assertThat(mediumDiag.hasScene()).isTrue();
        if (mediumDiag.plan().samples() > 0) {
            assertThat(mediumDiag.resolveFbo()).isPositive();
            assertThat(mediumDiag.hasResolve()).isTrue();
        }
        int resolveFbo = mediumDiag.resolveFbo();

        // 3. HIGH: detaches and frees resolveColour while keeping every FBO handle intact.
        Still high = capture.take(renderer, base.withQualityPreset(QualityPreset.HIGH))
                .get(20, TimeUnit.SECONDS);
        FboDiagnostics highDiag = diagnostics();
        assertNoGlError("HIGH 160x160");
        assertThat(high.width()).isEqualTo(SIZE);
        assertThat(high.height()).isEqualTo(SIZE);
        assertThat(highDiag.outputFbo()).isEqualTo(outputFbo);
        assertThat(highDiag.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(highDiag.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(highDiag.hasResolve()).isFalse();
        if (highDiag.plan().samples() > 0) {
            assertThat(highDiag.hasOutputDepth()).isFalse();
            assertThat(highDiag.hasScene()).isTrue();
        }

        // 4. Resize via 4-arg take under MEDIUM, then switch to LOW: FBO handles never recreated, resolve freed on LOW.
        Still resizedMedium = capture.take(renderer, base.withQualityPreset(QualityPreset.MEDIUM), 200, 140)
                .get(20, TimeUnit.SECONDS);
        FboDiagnostics resizedMediumDiag = diagnostics();
        assertNoGlError("MEDIUM 200x140");
        assertThat(resizedMedium.width()).isEqualTo(200);
        assertThat(resizedMedium.height()).isEqualTo(140);
        assertThat(resizedMediumDiag.outputFbo()).isEqualTo(outputFbo);
        assertThat(resizedMediumDiag.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(resizedMediumDiag.resolveFbo()).isEqualTo(resolveFbo);
        if (resizedMediumDiag.plan().samples() > 0) {
            assertThat(resizedMediumDiag.hasResolve()).isTrue();
        }

        capture.take(renderer, base.withQualityPreset(QualityPreset.LOW)).get(20, TimeUnit.SECONDS);
        FboDiagnostics resizedLowDiag = diagnostics();
        assertNoGlError("LOW 200x140");
        assertThat(resizedLowDiag.outputFbo()).isEqualTo(outputFbo);
        assertThat(resizedLowDiag.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(resizedLowDiag.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(resizedLowDiag.hasOutputDepth()).isFalse();
        assertThat(resizedLowDiag.hasScene()).isTrue();
        assertThat(resizedLowDiag.hasResolve()).isFalse();

        // 5. Direct fallback (!needsScene): 1x1 under LOW attaches outputDepth and detaches/frees scene buffers.
        Still direct = capture.take(renderer, base.withQualityPreset(QualityPreset.LOW), 1, 1)
                .get(20, TimeUnit.SECONDS);
        FboDiagnostics directDiag = diagnostics();
        assertNoGlError("LOW 1x1 direct fallback");
        assertThat(direct.width()).isEqualTo(1);
        assertThat(direct.height()).isEqualTo(1);
        assertThat(directDiag.outputFbo()).isEqualTo(outputFbo);
        assertThat(directDiag.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(directDiag.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(directDiag.hasOutputDepth()).isTrue();
        assertThat(directDiag.hasScene()).isFalse();
        assertThat(directDiag.hasResolve()).isFalse();

        // 6. Switching back to HIGH 160x160 detaches/frees outputDepth and reproduces the exact HIGH frame.
        Still highAgain = capture.take(renderer, base.withQualityPreset(QualityPreset.HIGH), SIZE, SIZE)
                .get(20, TimeUnit.SECONDS);
        FboDiagnostics highAgainDiag = diagnostics();
        assertNoGlError("HIGH 160x160 after direct fallback");
        assertThat(highAgainDiag.outputFbo()).isEqualTo(outputFbo);
        assertThat(highAgainDiag.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(highAgainDiag.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(highAgainDiag.hasResolve()).isFalse();
        if (highAgainDiag.plan().samples() > 0) {
            assertThat(highAgainDiag.hasOutputDepth()).isFalse();
            assertThat(highAgainDiag.hasScene()).isTrue();
        }
        assertThat(highAgain.pixels()).containsExactly(high.pixels());
    }

    @Test
    void drawsTranslucentSwirlSceneAndReportsDiagnosticsAndGpuTimes() throws Exception {
        DiceSet nebula = DiceSetCatalogue.builtIn().find("14-nebula").orElseThrow();
        RenderFrame frame = RenderFrame.EMPTY
                .withTray(BuiltInTrays.defaultTray())
                .withDiceSet(nebula)
                .withCamera(CLOSE_UP)
                .withDice(TWO_DICE)
                .withQualityPreset(QualityPreset.MEDIUM);

        List<Double> times = new CopyOnWriteArrayList<>();
        DoubleConsumer listener = times::add;
        assertThat(renderer.swapGpuTimeListener(listener)).isNull();
        try {
            drainGlErrors();
            Still withDice = capture.take(renderer, frame, SIZE, SIZE).get(20, TimeUnit.SECONDS);
            Still trayOnly = capture.take(renderer, frame.withDice(List.of())).get(20, TimeUnit.SECONDS);
            assertNoGlError("translucent 14-nebula MEDIUM");

            int differing = 0;
            int[] a = withDice.pixels();
            int[] b = trayOnly.pixels();
            for (int i = 0; i < a.length; i++) {
                if (TranslucentDiceSetTest.distance(a[i], b[i]) > 24) {
                    differing++;
                }
            }
            assertThat(differing).as("translucent Dice visible over Tray").isGreaterThan(SIZE * SIZE / 20);

            renderer.submit(() -> {
                renderer.finishGpuTimes();
                return null;
            }).get(20, TimeUnit.SECONDS);
            assertThat(times).hasSize(2);
            assertThat(times).allSatisfy(ms -> assertThat(ms).isPositive());

            int swirls = renderer.submit(renderer::bakedSwirls).get(10, TimeUnit.SECONDS);
            int d20Triangles = renderer.submit(() -> renderer.drawnTriangles(DieKind.D20)).get(10, TimeUnit.SECONDS);
            assertThat(swirls).isGreaterThanOrEqualTo(1);
            assertThat(d20Triangles).isPositive();
        } finally {
            assertThat(renderer.swapGpuTimeListener(null)).isSameAs(listener);
        }
    }

    private static FboDiagnostics diagnostics() throws Exception {
        return renderer.submit(renderer::fboDiagnostics).get(10, TimeUnit.SECONDS);
    }

    private static void drainGlErrors() throws Exception {
        renderer.submit(() -> {
            while (glGetError() != GL_NO_ERROR) {
                // Drain prior errors so assertions reflect only the tested call.
            }
            return null;
        }).get(10, TimeUnit.SECONDS);
    }

    private static void assertNoGlError(String step) throws Exception {
        int error = renderer.submit(() -> glGetError()).get(10, TimeUnit.SECONDS);
        assertThat(error).as("GL error after %s", step).isEqualTo(GL_NO_ERROR);
    }
}
