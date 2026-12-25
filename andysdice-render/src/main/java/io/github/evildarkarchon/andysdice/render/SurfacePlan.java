package io.github.evildarkarchon.andysdice.render;

import java.util.Objects;

/**
 * Pure framebuffer plan for one frame (#99): target size (after ADR-0014's 2.07 Mpx render-target cap below High and
 * the driver's renderbuffer limit), scaled draw size, clamped MSAA sample count, and which on-demand attachments the
 * unified render surface needs. Pure Java, no GL.
 *
 * @param targetWidth output framebuffer width in pixels, at least 1
 * @param targetHeight output framebuffer height in pixels, at least 1
 * @param drawWidth scene draw width in pixels, at least 1
 * @param drawHeight scene draw height in pixels, at least 1
 * @param samples MSAA sample count (0 for single-sampled)
 */
record SurfacePlan(int targetWidth, int targetHeight, int drawWidth, int drawHeight, int samples) {

    /**
     * Validates dimensions and sample count.
     *
     * @throws IllegalArgumentException if any dimension is below 1 or {@code samples} is negative
     */
    SurfacePlan {
        if (targetWidth < 1 || targetHeight < 1) {
            throw new IllegalArgumentException(
                    "target dimensions must be at least 1 x 1, not " + targetWidth + " x " + targetHeight);
        }
        if (drawWidth < 1 || drawHeight < 1) {
            throw new IllegalArgumentException(
                    "draw dimensions must be at least 1 x 1, not " + drawWidth + " x " + drawHeight);
        }
        if (samples < 0) {
            throw new IllegalArgumentException("samples must be non-negative: " + samples);
        }
    }

    /**
     * Plans framebuffer sizes and attachments for a physical view size, a Quality Preset and driver limits.
     *
     * @param viewWidth requested view width in physical pixels, at least 1
     * @param viewHeight requested view height in physical pixels, at least 1
     * @param preset active Quality Preset
     * @param maxRenderbufferSize driver's {@code GL_MAX_RENDERBUFFER_SIZE}, at least 1
     * @param maxSamples driver's {@code GL_MAX_SAMPLES}, non-negative
     * @return the surface plan for this frame
     * @throws NullPointerException if {@code preset} is {@code null}
     * @throws IllegalArgumentException if any dimension or limit is out of range
     */
    static SurfacePlan of(int viewWidth, int viewHeight, QualityPreset preset, int maxRenderbufferSize,
            int maxSamples) {
        Objects.requireNonNull(preset, "preset");
        if (maxRenderbufferSize < 1) {
            throw new IllegalArgumentException("max renderbuffer size must be at least 1: " + maxRenderbufferSize);
        }
        if (maxSamples < 0) {
            throw new IllegalArgumentException("max samples must be non-negative: " + maxSamples);
        }
        QualityPreset.TargetSize fitted = preset.fitRenderTarget(viewWidth, viewHeight);
        int targetWidth = Math.clamp(fitted.width(), 1, maxRenderbufferSize);
        int targetHeight = Math.clamp(fitted.height(), 1, maxRenderbufferSize);
        int drawWidth = Math.clamp(Math.round(targetWidth * preset.renderScale()), 1, maxRenderbufferSize);
        int drawHeight = Math.clamp(Math.round(targetHeight * preset.renderScale()), 1, maxRenderbufferSize);
        int samples = Math.min(preset.msaaSamples(), maxSamples);
        return new SurfacePlan(targetWidth, targetHeight, drawWidth, drawHeight, samples);
    }

    /**
     * Returns whether the scene is drawn at a different size from the output target and must be scaled up on blit.
     *
     * @return {@code true} if {@link #drawWidth()} or {@link #drawHeight()} differs from the target size
     */
    boolean scaled() {
        return drawWidth != targetWidth || drawHeight != targetHeight;
    }

    /**
     * Returns whether drawing uses a separate scene framebuffer (for MSAA, render scaling, or both).
     *
     * @return {@code true} if a scene framebuffer is needed
     */
    boolean needsScene() {
        return samples > 0 || scaled();
    }

    /**
     * Returns whether a single-sampled resolve framebuffer is needed between multisampled drawing and linear scaling.
     *
     * @return {@code true} if a resolve framebuffer is needed
     */
    boolean needsResolve() {
        return samples > 0 && scaled();
    }

    /**
     * Returns whether the output framebuffer itself needs a depth-stencil attachment (direct draw without a scene FBO).
     *
     * @return {@code true} if the output framebuffer needs depth-stencil storage
     */
    boolean needsOutputDepth() {
        return !needsScene();
    }
}
