package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Pure framebuffer-planning invariants for {@link SurfacePlan}: render-target capping (ADR-0014), render scale,
 * driver renderbuffer and MSAA limits, and on-demand attachment flags for every {@link QualityPreset}. Pure Java,
 * no GL.
 */
class SurfacePlanTest {

    private static final int MAX_RBO = 16384;
    private static final int MAX_SAMPLES = 4;

    @Test
    void lowAt1080pDrawsScaledSingleSampledSceneWithNoOutputDepthAndNoResolve() {
        SurfacePlan plan = SurfacePlan.of(1920, 1080, QualityPreset.LOW, MAX_RBO, MAX_SAMPLES);

        assertThat(plan.targetWidth()).isEqualTo(1920);
        assertThat(plan.targetHeight()).isEqualTo(1080);
        // 1920 * 0.7 = 1344, 1080 * 0.7 = 756.
        assertThat(plan.drawWidth()).isEqualTo(1344);
        assertThat(plan.drawHeight()).isEqualTo(756);
        assertThat(plan.samples()).isZero();
        assertThat(plan.scaled()).isTrue();
        assertThat(plan.needsScene()).isTrue();
        assertThat(plan.needsResolve()).isFalse();
        assertThat(plan.needsOutputDepth()).isFalse();
    }

    @Test
    void mediumAt1080pDrawsScaledMultisampledSceneWithResolveAndNoOutputDepth() {
        SurfacePlan plan = SurfacePlan.of(1920, 1080, QualityPreset.MEDIUM, MAX_RBO, MAX_SAMPLES);

        assertThat(plan.targetWidth()).isEqualTo(1920);
        assertThat(plan.targetHeight()).isEqualTo(1080);
        // 1920 * 0.75 = 1440, 1080 * 0.75 = 810.
        assertThat(plan.drawWidth()).isEqualTo(1440);
        assertThat(plan.drawHeight()).isEqualTo(810);
        assertThat(plan.samples()).isEqualTo(2);
        assertThat(plan.scaled()).isTrue();
        assertThat(plan.needsScene()).isTrue();
        assertThat(plan.needsResolve()).isTrue();
        assertThat(plan.needsOutputDepth()).isFalse();
    }

    @Test
    void highAt1080pDrawsUnscaledMultisampledSceneDirectlyIntoOutputWithoutResolveOrOutputDepth() {
        SurfacePlan plan = SurfacePlan.of(1920, 1080, QualityPreset.HIGH, MAX_RBO, MAX_SAMPLES);

        assertThat(plan.targetWidth()).isEqualTo(1920);
        assertThat(plan.targetHeight()).isEqualTo(1080);
        assertThat(plan.drawWidth()).isEqualTo(1920);
        assertThat(plan.drawHeight()).isEqualTo(1080);
        assertThat(plan.samples()).isEqualTo(4);
        assertThat(plan.scaled()).isFalse();
        assertThat(plan.needsScene()).isTrue();
        assertThat(plan.needsResolve()).isFalse();
        assertThat(plan.needsOutputDepth()).isFalse();
    }

    @Test
    void fourKIsCappedToFullHdBelowHighAndLeftUncappedAtHigh() {
        SurfacePlan low = SurfacePlan.of(3840, 2160, QualityPreset.LOW, MAX_RBO, MAX_SAMPLES);
        assertThat(low.targetWidth()).isEqualTo(1920);
        assertThat(low.targetHeight()).isEqualTo(1080);
        assertThat(low.drawWidth()).isEqualTo(1344);
        assertThat(low.drawHeight()).isEqualTo(756);

        SurfacePlan medium = SurfacePlan.of(3840, 2160, QualityPreset.MEDIUM, MAX_RBO, MAX_SAMPLES);
        assertThat(medium.targetWidth()).isEqualTo(1920);
        assertThat(medium.targetHeight()).isEqualTo(1080);
        assertThat(medium.drawWidth()).isEqualTo(1440);
        assertThat(medium.drawHeight()).isEqualTo(810);

        SurfacePlan high = SurfacePlan.of(3840, 2160, QualityPreset.HIGH, MAX_RBO, MAX_SAMPLES);
        assertThat(high.targetWidth()).isEqualTo(3840);
        assertThat(high.targetHeight()).isEqualTo(2160);
        assertThat(high.drawWidth()).isEqualTo(3840);
        assertThat(high.drawHeight()).isEqualTo(2160);
        assertThat(high.samples()).isEqualTo(4);
    }

    @Test
    void non16By9FourKTrayIsCappedKeepingAspectBeforeRenderScaleApplies() {
        // ADR-0014's 3330 x 1380 maximised Tray caps to 2236 x 927 below High.
        SurfacePlan low = SurfacePlan.of(3330, 1380, QualityPreset.LOW, MAX_RBO, MAX_SAMPLES);
        assertThat(low.targetWidth()).isEqualTo(2236);
        assertThat(low.targetHeight()).isEqualTo(927);
        // round(2236 * 0.7) = 1565, round(927 * 0.7) = 649.
        assertThat(low.drawWidth()).isEqualTo(1565);
        assertThat(low.drawHeight()).isEqualTo(649);
        assertThat(low.needsScene()).isTrue();
        assertThat(low.needsResolve()).isFalse();
        assertThat(low.needsOutputDepth()).isFalse();

        SurfacePlan medium = SurfacePlan.of(3330, 1380, QualityPreset.MEDIUM, MAX_RBO, MAX_SAMPLES);
        assertThat(medium.targetWidth()).isEqualTo(2236);
        assertThat(medium.targetHeight()).isEqualTo(927);
        // round(2236 * 0.75) = 1677, round(927 * 0.75) = 695.
        assertThat(medium.drawWidth()).isEqualTo(1677);
        assertThat(medium.drawHeight()).isEqualTo(695);
        assertThat(medium.needsScene()).isTrue();
        assertThat(medium.needsResolve()).isTrue();
        assertThat(medium.needsOutputDepth()).isFalse();

        SurfacePlan high = SurfacePlan.of(3330, 1380, QualityPreset.HIGH, MAX_RBO, MAX_SAMPLES);
        assertThat(high.targetWidth()).isEqualTo(3330);
        assertThat(high.targetHeight()).isEqualTo(1380);
        assertThat(high.drawWidth()).isEqualTo(3330);
        assertThat(high.drawHeight()).isEqualTo(1380);
    }

    @ParameterizedTest
    @CsvSource({"2147483647, 1", "1, 2147483647", "5000000, 2", "2, 5000000"})
    void extremeAspectRatiosRespectCapAndDriverRenderbufferLimit(int viewWidth, int viewHeight) {
        int maxRbo = 4096;
        for (QualityPreset preset : QualityPreset.values()) {
            SurfacePlan plan = SurfacePlan.of(viewWidth, viewHeight, preset, maxRbo, MAX_SAMPLES);
            assertThat(plan.targetWidth()).isBetween(1, maxRbo);
            assertThat(plan.targetHeight()).isBetween(1, maxRbo);
            assertThat(plan.drawWidth()).isBetween(1, maxRbo);
            assertThat(plan.drawHeight()).isBetween(1, maxRbo);
            if (preset != QualityPreset.HIGH) {
                assertThat((long) plan.targetWidth() * plan.targetHeight())
                        .isLessThanOrEqualTo(QualityPreset.MAX_RENDER_TARGET_PIXELS);
            }
        }
    }

    @Test
    void driverMaxRenderbufferSizeClampsTargetBeforeScalingDraw() {
        SurfacePlan high = SurfacePlan.of(5000, 3000, QualityPreset.HIGH, 4096, MAX_SAMPLES);
        assertThat(high.targetWidth()).isEqualTo(4096);
        assertThat(high.targetHeight()).isEqualTo(3000);
        assertThat(high.drawWidth()).isEqualTo(4096);
        assertThat(high.drawHeight()).isEqualTo(3000);
        assertThat(high.scaled()).isFalse();

        SurfacePlan medium = SurfacePlan.of(1920, 1080, QualityPreset.MEDIUM, 1024, MAX_SAMPLES);
        assertThat(medium.targetWidth()).isEqualTo(1024);
        assertThat(medium.targetHeight()).isEqualTo(1024);
        assertThat(medium.drawWidth()).isEqualTo(768);
        assertThat(medium.drawHeight()).isEqualTo(768);
        assertThat(medium.samples()).isEqualTo(2);
        assertThat(medium.needsScene()).isTrue();
        assertThat(medium.needsResolve()).isTrue();
        assertThat(medium.needsOutputDepth()).isFalse();

        SurfacePlan wide = SurfacePlan.of(10000, 1, QualityPreset.LOW, 4096, MAX_SAMPLES);
        assertThat(wide.targetWidth()).isEqualTo(4096);
        assertThat(wide.targetHeight()).isEqualTo(1);
        assertThat(wide.drawWidth()).isEqualTo(2867);
        assertThat(wide.drawHeight()).isEqualTo(1);
        assertThat(wide.scaled()).isTrue();
        assertThat(wide.needsScene()).isTrue();
        assertThat(wide.needsResolve()).isFalse();
        assertThat(wide.needsOutputDepth()).isFalse();
    }

    @Test
    void zeroMaxSamplesForcesHighIntoDirectDrawWithOutputDepthAndDropsMediumResolve() {
        SurfacePlan high = SurfacePlan.of(1920, 1080, QualityPreset.HIGH, MAX_RBO, 0);
        assertThat(high.samples()).isZero();
        assertThat(high.scaled()).isFalse();
        assertThat(high.needsScene()).isFalse();
        assertThat(high.needsResolve()).isFalse();
        assertThat(high.needsOutputDepth()).isTrue();

        SurfacePlan medium = SurfacePlan.of(1920, 1080, QualityPreset.MEDIUM, MAX_RBO, 0);
        assertThat(medium.samples()).isZero();
        assertThat(medium.scaled()).isTrue();
        assertThat(medium.needsScene()).isTrue();
        assertThat(medium.needsResolve()).isFalse();
        assertThat(medium.needsOutputDepth()).isFalse();

        SurfacePlan low = SurfacePlan.of(1920, 1080, QualityPreset.LOW, MAX_RBO, 0);
        assertThat(low.samples()).isZero();
        assertThat(low.scaled()).isTrue();
        assertThat(low.needsScene()).isTrue();
        assertThat(low.needsResolve()).isFalse();
        assertThat(low.needsOutputDepth()).isFalse();
    }

    @Test
    void driverMaxSamplesCapsHighWithoutExceedingPresetSamples() {
        SurfacePlan highCappedToTwo = SurfacePlan.of(1920, 1080, QualityPreset.HIGH, MAX_RBO, 2);
        assertThat(highCappedToTwo.samples()).isEqualTo(2);
        assertThat(highCappedToTwo.needsScene()).isTrue();
        assertThat(highCappedToTwo.needsResolve()).isFalse();
        assertThat(highCappedToTwo.needsOutputDepth()).isFalse();

        SurfacePlan highWithEightAvailable = SurfacePlan.of(1920, 1080, QualityPreset.HIGH, MAX_RBO, 8);
        assertThat(highWithEightAvailable.samples()).isEqualTo(4);
    }

    @Test
    void oneByOneViewFallsBackToDirectOutputWhenUnscaledAndSingleSampled() {
        SurfacePlan low = SurfacePlan.of(1, 1, QualityPreset.LOW, MAX_RBO, MAX_SAMPLES);
        assertThat(low.targetWidth()).isEqualTo(1);
        assertThat(low.targetHeight()).isEqualTo(1);
        assertThat(low.drawWidth()).isEqualTo(1);
        assertThat(low.drawHeight()).isEqualTo(1);
        assertThat(low.scaled()).isFalse();
        assertThat(low.needsScene()).isFalse();
        assertThat(low.needsResolve()).isFalse();
        assertThat(low.needsOutputDepth()).isTrue();

        SurfacePlan medium = SurfacePlan.of(1, 1, QualityPreset.MEDIUM, MAX_RBO, MAX_SAMPLES);
        assertThat(medium.scaled()).isFalse();
        assertThat(medium.samples()).isEqualTo(2);
        assertThat(medium.needsScene()).isTrue();
        assertThat(medium.needsResolve()).isFalse();
        assertThat(medium.needsOutputDepth()).isFalse();

        SurfacePlan mediumNoMsaa = SurfacePlan.of(1, 1, QualityPreset.MEDIUM, MAX_RBO, 0);
        assertThat(mediumNoMsaa.scaled()).isFalse();
        assertThat(mediumNoMsaa.samples()).isZero();
        assertThat(mediumNoMsaa.needsScene()).isFalse();
        assertThat(mediumNoMsaa.needsResolve()).isFalse();
        assertThat(mediumNoMsaa.needsOutputDepth()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(QualityPreset.class)
    void rejectsNullPresetAndOutOfRangeDimensionsOrDriverLimits(QualityPreset preset) {
        assertThatThrownBy(() -> SurfacePlan.of(100, 100, null, MAX_RBO, MAX_SAMPLES))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> SurfacePlan.of(0, 100, preset, MAX_RBO, MAX_SAMPLES))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SurfacePlan.of(100, 0, preset, MAX_RBO, MAX_SAMPLES))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SurfacePlan.of(-1, 100, preset, MAX_RBO, MAX_SAMPLES))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SurfacePlan.of(100, 100, preset, 0, MAX_SAMPLES))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SurfacePlan.of(100, 100, preset, -16, MAX_SAMPLES))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SurfacePlan.of(100, 100, preset, MAX_RBO, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
