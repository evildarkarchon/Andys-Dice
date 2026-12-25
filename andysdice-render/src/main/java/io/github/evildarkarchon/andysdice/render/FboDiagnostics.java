package io.github.evildarkarchon.andysdice.render;

/**
 * Snapshot of {@link RenderSurface}'s live OpenGL framebuffer handles and active optional attachments, for GL tests
 * verifying ADR-0002 handle reuse and on-demand VRAM allocation (#99).
 *
 * @param outputFbo handle ID of the output framebuffer (always non-zero until deleted)
 * @param sceneFbo handle ID of the scene framebuffer, or {@code 0} before first demand
 * @param resolveFbo handle ID of the single-sampled resolve framebuffer, or {@code 0} before first demand
 * @param hasOutputDepth {@code true} if the output framebuffer currently owns a live depth-stencil renderbuffer
 * @param hasScene {@code true} if the scene framebuffer currently owns live colour and depth-stencil renderbuffers
 * @param hasResolve {@code true} if the resolve framebuffer currently owns a live colour renderbuffer
 * @param plan the most recently prepared {@link SurfacePlan}, or {@code null} before the first draw
 */
record FboDiagnostics(
        int outputFbo,
        int sceneFbo,
        int resolveFbo,
        boolean hasOutputDepth,
        boolean hasScene,
        boolean hasResolve,
        SurfacePlan plan) {}
