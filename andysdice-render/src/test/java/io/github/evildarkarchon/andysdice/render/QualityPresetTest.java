package io.github.evildarkarchon.andysdice.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The three Quality Presets (ADR-0014, spec §3.2 "Settings tab"): Low, Medium (the default) and High, with no
 * Custom. Each sets every lever ADR-0014 names; the values are tunables, so these tests check only what the ADR
 * fixes: High is full quality (the counts ADR-0008 and ADR-0009 give), nothing gets more expensive going down, and
 * only High lifts the render-target cap. Pure Java, no GL.
 */
class QualityPresetTest {

    @Test
    void thereAreExactlyLowMediumAndHigh() {
        assertThat(QualityPreset.values()).containsExactly(QualityPreset.LOW, QualityPreset.MEDIUM,
                QualityPreset.HIGH);
    }

    @Test
    void mediumIsTheDefault() {
        assertThat(QualityPreset.DEFAULT).isEqualTo(QualityPreset.MEDIUM);
    }

    @Test
    void highIsFullQuality() {
        QualityPreset high = QualityPreset.HIGH;
        assertThat(high.renderScale()).isEqualTo(1.0);
        // ADR-0008: 12 to 48 profile samples plus 12 for the shadow march; ADR-0009: an 8-sample march.
        assertThat(high.parallaxMinSamples()).isEqualTo(12);
        assertThat(high.parallaxMaxSamples()).isEqualTo(48);
        assertThat(high.parallaxShadowSamples()).isEqualTo(12);
        assertThat(high.volumeSteps()).isEqualTo(8).isEqualTo(RenderFrame.DEFAULT_VOLUME_STEPS);
        // The tray prototype's shadow: a 2048 px map filtered with 16 taps; and its 4x MSAA.
        assertThat(high.shadowMapPx()).isEqualTo(2048);
        assertThat(high.shadowTaps()).isEqualTo(16);
        assertThat(high.msaaSamples()).isEqualTo(4);
    }

    @ParameterizedTest
    @EnumSource(value = QualityPreset.class, names = {"LOW", "MEDIUM"})
    void noLeverCostsMoreThanOnThePresetAbove(QualityPreset preset) {
        QualityPreset above = QualityPreset.values()[preset.ordinal() + 1];
        assertThat(preset.renderScale()).isLessThanOrEqualTo(above.renderScale());
        assertThat(preset.msaaSamples()).isLessThanOrEqualTo(above.msaaSamples());
        assertThat(preset.shadowMapPx()).isLessThanOrEqualTo(above.shadowMapPx());
        assertThat(preset.shadowTaps()).isLessThanOrEqualTo(above.shadowTaps());
        assertThat(preset.parallaxMinSamples()).isLessThanOrEqualTo(above.parallaxMinSamples());
        assertThat(preset.parallaxMaxSamples()).isLessThanOrEqualTo(above.parallaxMaxSamples());
        assertThat(preset.parallaxShadowSamples()).isLessThanOrEqualTo(above.parallaxShadowSamples());
        assertThat(preset.volumeSteps()).isLessThanOrEqualTo(above.volumeSteps());
    }

    @Test
    void lowIsCheaperThanHighOnEveryLever() {
        QualityPreset low = QualityPreset.LOW;
        QualityPreset high = QualityPreset.HIGH;
        assertThat(low.renderScale()).isLessThan(high.renderScale());
        assertThat(low.msaaSamples()).isLessThan(high.msaaSamples());
        assertThat(low.shadowMapPx()).isLessThan(high.shadowMapPx());
        assertThat(low.shadowTaps()).isLessThan(high.shadowTaps());
        assertThat(low.parallaxMaxSamples()).isLessThan(high.parallaxMaxSamples());
        assertThat(low.parallaxShadowSamples()).isLessThan(high.parallaxShadowSamples());
        assertThat(low.volumeSteps()).isLessThan(high.volumeSteps());
    }

    @ParameterizedTest
    @EnumSource(QualityPreset.class)
    void everyLeverIsInTheRangeTheShadersTake(QualityPreset preset) {
        assertThat(preset.renderScale()).isGreaterThan(0).isLessThanOrEqualTo(1);
        assertThat(preset.msaaSamples()).isIn(0, 2, 4, 8);
        assertThat(preset.shadowMapPx()).isPositive();
        // shadow.glsl's Poisson disc has 16 taps; engraving.glsl's march stops at 64.
        assertThat(preset.shadowTaps()).isBetween(1, 16);
        assertThat(preset.parallaxMinSamples()).isPositive().isLessThanOrEqualTo(preset.parallaxMaxSamples());
        assertThat(preset.parallaxMaxSamples()).isLessThanOrEqualTo(64);
        assertThat(preset.parallaxShadowSamples()).isPositive();
        assertThat(preset.volumeSteps()).isBetween(1, RenderFrame.MAX_VOLUME_STEPS);
    }

    @Test
    void eachPresetNamesTheOneBelowIt() {
        assertThat(QualityPreset.HIGH.lower()).contains(QualityPreset.MEDIUM);
        assertThat(QualityPreset.MEDIUM.lower()).contains(QualityPreset.LOW);
        assertThat(QualityPreset.LOW.lower()).isEqualTo(Optional.empty());
    }

    @Test
    void eachPresetHasThePlayersName() {
        assertThat(QualityPreset.LOW.displayName()).isEqualTo("Low");
        assertThat(QualityPreset.MEDIUM.displayName()).isEqualTo("Medium");
        assertThat(QualityPreset.HIGH.displayName()).isEqualTo("High");
    }

    @Test
    void theRenderTargetCapIsFullHd() {
        assertThat(QualityPreset.MAX_RENDER_TARGET_PIXELS).isEqualTo(1920L * 1080);
    }

    @ParameterizedTest
    @EnumSource(QualityPreset.class)
    void aTargetAtOrUnderTheCapIsLeftAlone(QualityPreset preset) {
        assertThat(preset.fitRenderTarget(1, 1)).isEqualTo(new QualityPreset.TargetSize(1, 1));
        assertThat(preset.fitRenderTarget(940, 682)).isEqualTo(new QualityPreset.TargetSize(940, 682));
        assertThat(preset.fitRenderTarget(1920, 1080)).isEqualTo(new QualityPreset.TargetSize(1920, 1080));
    }

    @ParameterizedTest
    @CsvSource({"0, 100", "100, 0", "-1, 100", "100, -1", "-3000, -3000"})
    void nonPositiveTargetDimensionsAreRejected(int width, int height) {
        assertThatThrownBy(() -> new QualityPreset.TargetSize(width, height))
                .isInstanceOf(IllegalArgumentException.class);
        for (QualityPreset preset : QualityPreset.values()) {
            assertThatThrownBy(() -> preset.fitRenderTarget(width, height))
                    .as("preset %s with %dx%d", preset, width, height)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @ParameterizedTest
    @EnumSource(value = QualityPreset.class, names = {"LOW", "MEDIUM"})
    void aMaximisedTrayOnA4kScreenAt150PercentIsCappedKeepingItsAspect(QualityPreset preset) {
        // ADR-0014's example: about 4.6 Mpx of Tray, 3330 × 1380 physical px.
        QualityPreset.TargetSize capped = preset.fitRenderTarget(3330, 1380);

        assertThat((long) capped.width() * capped.height())
                .isLessThanOrEqualTo(QualityPreset.MAX_RENDER_TARGET_PIXELS)
                .isGreaterThan(QualityPreset.MAX_RENDER_TARGET_PIXELS - 3330);
        assertThat(capped.width() / (double) capped.height()).isCloseTo(3330 / 1380.0, within(0.002));
        // sqrt(2073600 / 4595400) = 0.67174…: 2236.89 × 927.002, floored so the product stays under the cap.
        assertThat(capped).isEqualTo(new QualityPreset.TargetSize(2236, 927));
    }

    @ParameterizedTest
    @EnumSource(value = QualityPreset.class, names = {"LOW", "MEDIUM"})
    void a16By9TargetOverTheCapComesDownToFullHd(QualityPreset preset) {
        assertThat(preset.fitRenderTarget(3840, 2160)).isEqualTo(new QualityPreset.TargetSize(1920, 1080));
    }

    @Test
    void highLiftsTheRenderTargetCap() {
        assertThat(QualityPreset.HIGH.fitRenderTarget(3840, 2160))
                .isEqualTo(new QualityPreset.TargetSize(3840, 2160));
        assertThat(QualityPreset.HIGH.fitRenderTarget(3330, 1380))
                .isEqualTo(new QualityPreset.TargetSize(3330, 1380));
    }

    @ParameterizedTest
    @CsvSource({"5000000, 2", "2, 5000000", "3000, 3000", "2147483647, 2", "2147483647, 2147483647"})
    void cappedTargetsNeverExceedThePixelBudgetOrDropBelowOnePixel(int width, int height) {
        for (QualityPreset preset : new QualityPreset[] {QualityPreset.LOW, QualityPreset.MEDIUM}) {
            QualityPreset.TargetSize capped = preset.fitRenderTarget(width, height);
            assertThat(capped.width()).isGreaterThanOrEqualTo(1);
            assertThat(capped.height()).isGreaterThanOrEqualTo(1);
            assertThat((long) capped.width() * capped.height())
                    .isLessThanOrEqualTo(QualityPreset.MAX_RENDER_TARGET_PIXELS);
        }
    }

    @ParameterizedTest
    @EnumSource(value = QualityPreset.class, names = {"LOW", "MEDIUM"})
    void extremeAspectRatiosClampTheLongerSideToThePixelBudget(QualityPreset preset) {
        int maxSide = (int) QualityPreset.MAX_RENDER_TARGET_PIXELS;
        assertThat(preset.fitRenderTarget(Integer.MAX_VALUE, 1))
                .isEqualTo(new QualityPreset.TargetSize(maxSide, 1));
        assertThat(preset.fitRenderTarget(1, Integer.MAX_VALUE))
                .isEqualTo(new QualityPreset.TargetSize(1, maxSide));
    }
}
