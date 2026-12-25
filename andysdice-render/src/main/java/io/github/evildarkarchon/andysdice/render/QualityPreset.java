package io.github.evildarkarchon.andysdice.render;

import java.util.Optional;

/**
 * The Quality Preset the Player picks in the Settings tab (ADR-0014, spec §3.2): Low, Medium (the default) or High,
 * with no Custom and no per-lever control. Each sets every one of the renderer's quality levers at once: ADR-0002's
 * render scale, MSAA samples and shadow quality (the shadow map's size and its filter's tap count, ADR-0010), the
 * engraving's parallax occlusion sample counts (ADR-0008) and the translucent march's samples (ADR-0009). Below High
 * the render target is also capped at about 2.07 million pixels before render scale applies; the render thread applies
 * that cap atomically with the rest of the preset when drawing a {@link RenderFrame} in {@link DiceRenderer}.
 *
 * <p>High is full quality, the numbers the prototypes were judged at. Medium is defined as whatever meets ADR-0014's
 * 0.5 ms budget in {@code --bench} (ticket #61) and Low is for weaker integrated GPUs; the lever values below are
 * tunables (spec §6). Low and High were set before the bench existed; Medium was tuned against it (#61).
 *
 * <p>{@link RenderFrame#withQualityPreset} sets a preset on the frame handed to {@link DiceRenderer#render}.
 */
public enum QualityPreset {

    /** For weak (DX11-class) integrated GPUs: usable, with no frame-rate promise (ADR-0014). */
    LOW("Low", 0.7, 0, 1024, 8, 8, 16, 4, 4, true),

    /**
     * The default: what an Iris Xe-class integrated GPU draws at 60 fps (ADR-0014). Tuned on the bench (#61): the
     * pre-bench 0.85 render scale and 12 PCSS taps drew the most expensive scene in about 0.64-0.66 ms on the RTX 4070
     * at 1080p; scale 0.75 and 8 taps (the two levers that moved it most) bring it to about 0.44 ms, leaving room
     * for run-to-run noise of a few hundredths. MSAA, the parallax counts and the volume march each moved it by less
     * than that noise, so they keep their values.
     */
    MEDIUM("Medium", 0.75, 2, 1024, 8, 10, 32, 8, 6, true),

    /** Full quality, for a discrete GPU; the only preset that lifts the render-target cap. */
    HIGH("High", 1.0, 4, 2048, 16, 12, 48, 12, 8, false);

    /** The preset of a first run, and of a settings file whose preset can't be read (ADR-0014). */
    public static final QualityPreset DEFAULT = MEDIUM;

    /**
     * Full HD pixel budget (about 2.07 million physical pixels) that caps the render target below {@link #HIGH},
     * before render scale applies (ADR-0014).
     */
    static final long MAX_RENDER_TARGET_PIXELS = 1920L * 1080;

    /**
     * A validated render-target size in physical pixels.
     *
     * @param width the width in pixels, at least 1
     * @param height the height in pixels, at least 1
     */
    record TargetSize(int width, int height) {

        TargetSize {
            if (width < 1 || height < 1) {
                throw new IllegalArgumentException(
                        "a render target is at least 1 x 1, not " + width + " x " + height);
            }
        }
    }

    private final String displayName;
    private final double renderScale;
    private final int msaaSamples;
    private final int shadowMapPx;
    private final int shadowTaps;
    private final int parallaxMinSamples;
    private final int parallaxMaxSamples;
    private final int parallaxShadowSamples;
    private final int volumeSteps;
    private final boolean capsRenderTarget;

    QualityPreset(String displayName, double renderScale, int msaaSamples, int shadowMapPx, int shadowTaps,
            int parallaxMinSamples, int parallaxMaxSamples, int parallaxShadowSamples, int volumeSteps,
            boolean capsRenderTarget) {
        this.displayName = displayName;
        this.renderScale = renderScale;
        this.msaaSamples = msaaSamples;
        this.shadowMapPx = shadowMapPx;
        this.shadowTaps = shadowTaps;
        this.parallaxMinSamples = parallaxMinSamples;
        this.parallaxMaxSamples = parallaxMaxSamples;
        this.parallaxShadowSamples = parallaxShadowSamples;
        this.volumeSteps = volumeSteps;
        this.capsRenderTarget = capsRenderTarget;
    }

    /**
     * Returns the name the Settings tab shows.
     *
     * @return "Low", "Medium" or "High"
     */
    public String displayName() {
        return displayName;
    }

    /**
     * Returns the render scale: the fraction of the render target's width and height (in physical pixels, after
     * the cap) that the scene is drawn at, before it is scaled up to fill the target.
     *
     * @return a scale in (0, 1]
     */
    double renderScale() {
        return renderScale;
    }

    /**
     * Returns the MSAA samples per pixel the scene is drawn with.
     *
     * @return 0 for no multisampling, else the sample count (the driver may cap it)
     */
    int msaaSamples() {
        return msaaSamples;
    }

    /**
     * Returns the key light's shadow map size, one half of the shadow-quality lever.
     *
     * @return texels per side
     */
    int shadowMapPx() {
        return shadowMapPx;
    }

    /**
     * Returns how many taps PCSS takes in its blocker search and again in its filter, the other half of the
     * shadow-quality lever.
     *
     * @return 1 to 16, the size of {@code shadow.glsl}'s Poisson disc
     */
    int shadowTaps() {
        return shadowTaps;
    }

    /**
     * Returns the fewest profile samples the engraving's parallax occlusion takes, looking straight at a face.
     *
     * @return the sample count at normal incidence
     */
    int parallaxMinSamples() {
        return parallaxMinSamples;
    }

    /**
     * Returns the most profile samples the engraving's parallax occlusion takes, at grazing angles.
     *
     * @return the sample count at grazing incidence, at most 64
     */
    int parallaxMaxSamples() {
        return parallaxMaxSamples;
    }

    /**
     * Returns the samples of the engraving's self-shadow march toward the key light.
     *
     * @return the march's sample count
     */
    int parallaxShadowSamples() {
        return parallaxShadowSamples;
    }

    /**
     * Returns the samples a translucent Die's volume march takes through its body.
     *
     * @return 1 to {@value RenderFrame#MAX_VOLUME_STEPS}
     */
    int volumeSteps() {
        return volumeSteps;
    }

    /**
     * Fits a requested physical render-target size to this preset's pixel cap (ADR-0014), keeping its aspect ratio.
     * Under {@link #HIGH} or at most {@value #MAX_RENDER_TARGET_PIXELS} pixels, the requested size is returned
     * unchanged.
     *
     * @param width the requested width in physical pixels, at least 1
     * @param height the requested height in physical pixels, at least 1
     * @return the fitted render-target size
     * @throws IllegalArgumentException if either dimension is below 1
     */
    TargetSize fitRenderTarget(int width, int height) {
        TargetSize requested = new TargetSize(width, height);
        long pixels = (long) width * height;
        if (!capsRenderTarget || pixels <= MAX_RENDER_TARGET_PIXELS) {
            return requested;
        }
        double scale = Math.sqrt(MAX_RENDER_TARGET_PIXELS / (double) pixels);
        int w = Math.max(1, (int) Math.floor(width * scale));
        int h = Math.max(1, (int) Math.floor(height * scale));
        // Floating-point rounding or clamping one side to 1 can leave the product above the cap; clamp the longer
        // side directly in O(1).
        if ((long) w * h > MAX_RENDER_TARGET_PIXELS) {
            if (w >= h) {
                w = Math.max(1, (int) (MAX_RENDER_TARGET_PIXELS / h));
            } else {
                h = Math.max(1, (int) (MAX_RENDER_TARGET_PIXELS / w));
            }
        }
        assert (long) w * h <= MAX_RENDER_TARGET_PIXELS : w + " x " + h + " exceeds " + MAX_RENDER_TARGET_PIXELS;
        return new TargetSize(w, h);
    }

    /**
     * Returns the next cheaper preset, which the slow-GPU Notice suggests.
     *
     * @return the preset below this one, or empty for Low
     */
    public Optional<QualityPreset> lower() {
        return ordinal() == 0 ? Optional.empty() : Optional.of(values()[ordinal() - 1]);
    }
}
