package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.lwjgl.opengl.GL11C.GL_NO_ERROR;
import static org.lwjgl.opengl.GL11C.glGetError;

import io.github.evildarkarchon.andysdice.core.diceset.DiceSet;
import io.github.evildarkarchon.andysdice.core.diceset.DiceSetCatalogue;
import io.github.evildarkarchon.andysdice.core.geometry.DieKind;
import io.github.evildarkarchon.andysdice.core.tray.BuiltInTrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Every Quality Preset (ADR-0014) on a real GL 3.3 core context, handed to {@link DiceRenderer} in an immutable
 * {@link RenderFrame}: each draws the Tray and its Dice, opaque and translucent, without a GL error and at the render
 * target's full size whatever its render scale, each draws a different frame, switching back draws its frame again,
 * and unified framebuffer attachments are allocated strictly on demand with FBO handles reused in place (ADR-0002).
 * Invariants only, never golden images (ADR-0005).
 */
@Tag("gl")
class QualityPresetSceneTest {

    private static final int SIZE = 160;
    private static final Camera CLOSE_UP = new Camera(new Vector3d(0, 60, -70), new Vector3d(0, 8, 0), 32);
    private static final List<Die> TWO_DICE = List.of(
            new Die(DieKind.D20, new Vector3d(-12, 11, 0), new Quaterniond().rotationXYZ(0.4, 0.7, 0.2)),
            new Die(DieKind.D6, new Vector3d(14, 8, 4), new Quaterniond().rotationXYZ(-0.3, 0.2, 0.9)));
    // The Tray too: it receives the shadow and samples it with the preset's taps.
    private static final RenderFrame BASE_TRAY = RenderFrame.EMPTY
            .withTray(BuiltInTrays.defaultTray())
            .withCamera(CLOSE_UP);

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

    @ParameterizedTest
    @CsvSource({
        "LOW, 01-onyx", "MEDIUM, 01-onyx", "HIGH, 01-onyx",
        "LOW, 14-nebula", "MEDIUM, 14-nebula", "HIGH, 14-nebula",
    })
    void everyPresetDrawsTheTrayAndItsDiceWithoutAGlError(QualityPreset preset, String diceSet) throws Exception {
        DiceSet set = DiceSetCatalogue.builtIn().find(diceSet).orElseThrow();
        drainGlErrors();

        Still still = draw(set, preset);

        assertThat(still.width()).as("the frame fills the render target").isEqualTo(SIZE);
        assertThat(still.height()).isEqualTo(SIZE);
        Still trayOnly = drawNoDice(preset);
        assertThat(changed(still, trayOnly)).as("pixels the Dice cover at %s", preset)
                .isGreaterThan(SIZE * SIZE / 20);
        int error = renderer.submit(() -> glGetError()).get(10, TimeUnit.SECONDS);
        assertThat(error).as("GL error drawing %s at %s", diceSet, preset).isEqualTo(GL_NO_ERROR);
    }

    @Test
    void eachPresetDrawsADifferentFrameOfTheSameScene() throws Exception {
        DiceSet onyx = DiceSetCatalogue.builtIn().fallback();
        Still low = draw(onyx, QualityPreset.LOW);
        Still medium = draw(onyx, QualityPreset.MEDIUM);
        Still high = draw(onyx, QualityPreset.HIGH);

        assertThat(changed(low, high)).as("Low against High").isGreaterThan(SIZE * SIZE / 100);
        assertThat(changed(medium, high)).as("Medium against High").isGreaterThan(SIZE * SIZE / 100);
        assertThat(changed(low, medium)).as("Low against Medium").isGreaterThan(SIZE * SIZE / 100);
        // Yet it is the same picture: a scaled-down frame is drawn over the whole target, not into a corner of it.
        assertThat(changed(low, high, 96)).as("pixels far off between Low and High").isLessThan(SIZE * SIZE / 5);
    }

    @Test
    void switchingBackToAPresetDrawsItsFrameAgain() throws Exception {
        DiceSet nebula = DiceSetCatalogue.builtIn().find("14-nebula").orElseThrow();
        Still high = draw(nebula, QualityPreset.HIGH);
        Still low = draw(nebula, QualityPreset.LOW);
        Still lowAgain = draw(nebula, QualityPreset.LOW);
        Still highAgain = draw(nebula, QualityPreset.HIGH);

        assertThat(changed(low, lowAgain)).as("Low twice").isZero();
        assertThat(changed(high, highAgain)).as("High, then Low, then High").isZero();
    }

    @Test
    void renderTargetCapFollowsTheQualityPresetWithoutAnotherResize() throws Exception {
        // Non-16:9 size past the 2.07 Mpx cap (2.24 Mpx): sqrt(2073600 / 2240000) * (1600, 1400) -> 1539 × 1346.
        int overWidth = 1600;
        int overHeight = 1400;
        int cappedWidth = 1539;
        int cappedHeight = 1346;

        // Empty frame (no Dice, no Tray) so software Mesa in CI clears and reads back in milliseconds.
        Still low = capture.take(renderer, RenderFrame.EMPTY.withQualityPreset(QualityPreset.LOW),
                overWidth, overHeight).get(20, TimeUnit.SECONDS);
        Still medium = capture.take(renderer, RenderFrame.EMPTY.withQualityPreset(QualityPreset.MEDIUM))
                .get(20, TimeUnit.SECONDS);
        Still high = capture.take(renderer, RenderFrame.EMPTY.withQualityPreset(QualityPreset.HIGH))
                .get(20, TimeUnit.SECONDS);
        Still backToMedium = capture.take(renderer, RenderFrame.EMPTY.withQualityPreset(QualityPreset.MEDIUM))
                .get(20, TimeUnit.SECONDS);

        assertThat(low.width()).as("Low caps width").isEqualTo(cappedWidth);
        assertThat(low.height()).as("Low caps height").isEqualTo(cappedHeight);
        assertThat((long) low.width() * low.height()).isLessThanOrEqualTo(QualityPreset.MAX_RENDER_TARGET_PIXELS);
        assertThat(low.width() / (double) low.height())
                .isCloseTo(overWidth / (double) overHeight, within(0.002));

        assertThat(medium.width()).as("Medium caps width").isEqualTo(cappedWidth);
        assertThat(medium.height()).as("Medium caps height").isEqualTo(cappedHeight);

        assertThat(high.width()).as("High lifts the cap without another resize").isEqualTo(overWidth);
        assertThat(high.height()).as("High lifts the cap without another resize").isEqualTo(overHeight);

        assertThat(backToMedium.width()).as("switching back to Medium re-caps without another resize")
                .isEqualTo(cappedWidth);
        assertThat(backToMedium.height()).as("switching back to Medium re-caps without another resize")
                .isEqualTo(cappedHeight);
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
    void unifiedFboAttachmentsFollowQualityPresetsAndReuseHandlesInPlace() throws Exception {
        RenderFrame frame = BASE_TRAY.withDice(TWO_DICE);
        drainGlErrors();

        // Start on MEDIUM so outputFbo, sceneFbo and resolveFbo are all allocated and can be tracked across switches.
        capture.take(renderer, frame.withQualityPreset(QualityPreset.MEDIUM), SIZE, SIZE).get(20, TimeUnit.SECONDS);
        FboDiagnostics medium = diagnostics();
        assertNoGlError("MEDIUM " + SIZE + "x" + SIZE);
        assertThat(medium.outputFbo()).isPositive();
        assertThat(medium.sceneFbo()).isPositive();
        assertThat(medium.plan().samples()).as("GL 3.3 core requires at least 2x MSAA").isGreaterThanOrEqualTo(2);
        assertThat(medium.resolveFbo()).isPositive();
        assertThat(medium.hasOutputDepth()).as("MEDIUM has no output depth attachment").isFalse();
        assertThat(medium.hasScene()).as("MEDIUM draws into sceneFbo").isTrue();
        assertThat(medium.hasResolve()).as("MEDIUM allocates resolve storage").isTrue();

        int outputFbo = medium.outputFbo();
        int sceneFbo = medium.sceneFbo();
        int resolveFbo = medium.resolveFbo();

        // MEDIUM -> HIGH: resolve storage is detached and freed; no output depth; FBO handles stay identical.
        capture.take(renderer, frame.withQualityPreset(QualityPreset.HIGH)).get(20, TimeUnit.SECONDS);
        FboDiagnostics high = diagnostics();
        assertNoGlError("MEDIUM -> HIGH");
        assertThat(high.outputFbo()).isEqualTo(outputFbo);
        assertThat(high.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(high.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(high.hasOutputDepth()).as("HIGH has no output depth attachment").isFalse();
        assertThat(high.hasScene()).as("HIGH draws into MSAA sceneFbo").isTrue();
        assertThat(high.hasResolve()).as("MEDIUM -> HIGH frees resolve storage").isFalse();

        // HIGH -> MEDIUM -> LOW: resolve returns on MEDIUM and is freed on LOW; no output depth; handles stay same.
        capture.take(renderer, frame.withQualityPreset(QualityPreset.MEDIUM)).get(20, TimeUnit.SECONDS);
        FboDiagnostics mediumAgain = diagnostics();
        assertNoGlError("HIGH -> MEDIUM");
        assertThat(mediumAgain.outputFbo()).isEqualTo(outputFbo);
        assertThat(mediumAgain.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(mediumAgain.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(mediumAgain.hasOutputDepth()).isFalse();
        assertThat(mediumAgain.hasScene()).isTrue();
        assertThat(mediumAgain.hasResolve()).as("MEDIUM reallocates resolve storage").isTrue();

        capture.take(renderer, frame.withQualityPreset(QualityPreset.LOW)).get(20, TimeUnit.SECONDS);
        FboDiagnostics low = diagnostics();
        assertNoGlError("MEDIUM -> LOW");
        assertThat(low.outputFbo()).isEqualTo(outputFbo);
        assertThat(low.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(low.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(low.hasOutputDepth()).as("LOW has no output depth attachment").isFalse();
        assertThat(low.hasScene()).as("LOW draws into single-sampled sceneFbo").isTrue();
        assertThat(low.hasResolve()).as("MEDIUM -> LOW frees resolve storage").isFalse();

        // Resizing across presets reuses outputFbo, sceneFbo and resolveFbo in place (ADR-0002).
        capture.take(renderer, frame.withQualityPreset(QualityPreset.MEDIUM), 200, 140).get(20, TimeUnit.SECONDS);
        FboDiagnostics resizedMedium = diagnostics();
        assertNoGlError("resized MEDIUM 200x140");
        assertThat(resizedMedium.outputFbo()).isEqualTo(outputFbo);
        assertThat(resizedMedium.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(resizedMedium.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(resizedMedium.hasOutputDepth()).isFalse();
        assertThat(resizedMedium.hasScene()).isTrue();
        assertThat(resizedMedium.hasResolve()).isTrue();

        capture.take(renderer, frame.withQualityPreset(QualityPreset.HIGH), 180, 120).get(20, TimeUnit.SECONDS);
        FboDiagnostics resizedHigh = diagnostics();
        assertNoGlError("resized HIGH 180x120");
        assertThat(resizedHigh.outputFbo()).isEqualTo(outputFbo);
        assertThat(resizedHigh.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(resizedHigh.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(resizedHigh.hasOutputDepth()).isFalse();
        assertThat(resizedHigh.hasScene()).isTrue();
        assertThat(resizedHigh.hasResolve()).isFalse();

        capture.take(renderer, frame.withQualityPreset(QualityPreset.LOW), SIZE, SIZE).get(20, TimeUnit.SECONDS);
        FboDiagnostics resizedLow = diagnostics();
        assertNoGlError("resized LOW " + SIZE + "x" + SIZE);
        assertThat(resizedLow.outputFbo()).isEqualTo(outputFbo);
        assertThat(resizedLow.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(resizedLow.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(resizedLow.hasOutputDepth()).isFalse();
        assertThat(resizedLow.hasScene()).isTrue();
        assertThat(resizedLow.hasResolve()).isFalse();

        // Direct fallback (!needsScene): 1x1 under LOW attaches outputDepth and detaches/frees scene buffers while
        // reusing every FBO handle, then resizing to 120x80 reclaims outputDepth.
        Still direct = capture.take(renderer, frame.withQualityPreset(QualityPreset.LOW), 1, 1)
                .get(20, TimeUnit.SECONDS);
        FboDiagnostics directDiag = diagnostics();
        assertNoGlError("LOW 1x1 direct fallback");
        assertThat(direct.width()).isEqualTo(1);
        assertThat(direct.height()).isEqualTo(1);
        assertThat(directDiag.outputFbo()).isEqualTo(outputFbo);
        assertThat(directDiag.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(directDiag.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(directDiag.hasOutputDepth()).as("1x1 LOW direct fallback attaches outputDepth").isTrue();
        assertThat(directDiag.hasScene()).as("1x1 LOW direct fallback frees scene storage").isFalse();
        assertThat(directDiag.hasResolve()).as("1x1 LOW direct fallback has no resolve storage").isFalse();

        Still reclaimed = capture.take(renderer, frame.withQualityPreset(QualityPreset.LOW), 120, 80)
                .get(20, TimeUnit.SECONDS);
        FboDiagnostics reclaimedDiag = diagnostics();
        assertNoGlError("LOW 120x80 after direct fallback");
        assertThat(reclaimed.width()).isEqualTo(120);
        assertThat(reclaimed.height()).isEqualTo(80);
        assertThat(reclaimedDiag.outputFbo()).isEqualTo(outputFbo);
        assertThat(reclaimedDiag.sceneFbo()).isEqualTo(sceneFbo);
        assertThat(reclaimedDiag.resolveFbo()).isEqualTo(resolveFbo);
        assertThat(reclaimedDiag.hasOutputDepth()).as("resizing to 120x80 reclaims outputDepth").isFalse();
        assertThat(reclaimedDiag.hasScene()).as("120x80 LOW reallocates scene storage").isTrue();
        assertThat(reclaimedDiag.hasResolve()).isFalse();
    }

    /** Draws a D20 and a D6 of a Dice Set in the Tray under {@code preset}, filling much of the frame. */
    private static Still draw(DiceSet set, QualityPreset preset) throws Exception {
        RenderFrame frame = BASE_TRAY
                .withDiceSet(set)
                .withDice(TWO_DICE)
                .withQualityPreset(preset);
        return capture.take(renderer, frame, SIZE, SIZE).get(20, TimeUnit.SECONDS);
    }

    /** Draws the Tray alone from the same camera under {@code preset}. */
    private static Still drawNoDice(QualityPreset preset) throws Exception {
        return capture.take(renderer, BASE_TRAY.withQualityPreset(preset), SIZE, SIZE).get(20, TimeUnit.SECONDS);
    }

    private static FboDiagnostics diagnostics() throws Exception {
        return renderer.submit(renderer::fboDiagnostics).get(10, TimeUnit.SECONDS);
    }

    private static void drainGlErrors() throws Exception {
        renderer.submit(() -> {
            // Start clean, so an error found below is this frame's.
            while (glGetError() != GL_NO_ERROR) {
                // Drained: earlier work's errors aren't this test's.
            }
            return null;
        }).get(10, TimeUnit.SECONDS);
    }

    private static void assertNoGlError(String step) throws Exception {
        int error = renderer.submit(() -> glGetError()).get(10, TimeUnit.SECONDS);
        assertThat(error).as("GL error after %s", step).isEqualTo(GL_NO_ERROR);
    }

    /** How many pixels differ clearly between two stills. */
    private static int changed(Still a, Still b) {
        return changed(a, b, 24);
    }

    /** How many pixels differ by more than a channel threshold between two stills. */
    private static int changed(Still a, Still b, int threshold) {
        int changed = 0;
        int[] p = a.pixels();
        int[] q = b.pixels();
        for (int i = 0; i < p.length; i++) {
            if (TranslucentDiceSetTest.distance(p[i], q[i]) > threshold) {
                changed++;
            }
        }
        return changed;
    }
}
