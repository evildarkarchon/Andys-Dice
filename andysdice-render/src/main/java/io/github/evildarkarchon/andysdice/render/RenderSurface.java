package io.github.evildarkarchon.andysdice.render;

import static org.lwjgl.opengl.GL11C.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11C.GL_LINEAR;
import static org.lwjgl.opengl.GL11C.GL_NEAREST;
import static org.lwjgl.opengl.GL11C.GL_RGBA8;
import static org.lwjgl.opengl.GL11C.glGetInteger;
import static org.lwjgl.opengl.GL11C.glReadBuffer;
import static org.lwjgl.opengl.GL30C.GL_COLOR_ATTACHMENT0;
import static org.lwjgl.opengl.GL30C.GL_DEPTH24_STENCIL8;
import static org.lwjgl.opengl.GL30C.GL_DEPTH_STENCIL_ATTACHMENT;
import static org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER_COMPLETE;
import static org.lwjgl.opengl.GL30C.GL_MAX_RENDERBUFFER_SIZE;
import static org.lwjgl.opengl.GL30C.GL_MAX_SAMPLES;
import static org.lwjgl.opengl.GL30C.GL_READ_FRAMEBUFFER;
import static org.lwjgl.opengl.GL30C.GL_RENDERBUFFER;
import static org.lwjgl.opengl.GL30C.glBindFramebuffer;
import static org.lwjgl.opengl.GL30C.glBindRenderbuffer;
import static org.lwjgl.opengl.GL30C.glBlitFramebuffer;
import static org.lwjgl.opengl.GL30C.glCheckFramebufferStatus;
import static org.lwjgl.opengl.GL30C.glDeleteFramebuffers;
import static org.lwjgl.opengl.GL30C.glDeleteRenderbuffers;
import static org.lwjgl.opengl.GL30C.glFramebufferRenderbuffer;
import static org.lwjgl.opengl.GL30C.glGenFramebuffers;
import static org.lwjgl.opengl.GL30C.glGenRenderbuffers;
import static org.lwjgl.opengl.GL30C.glRenderbufferStorage;
import static org.lwjgl.opengl.GL30C.glRenderbufferStorageMultisample;

import java.util.Objects;

/**
 * The unified render surface inside {@link DiceRenderer} (ADR-0002, ADR-0014, #99): owns the output, scene, and
 * resolve framebuffers as one object driven by {@link SurfacePlan}.
 *
 * <p>The output framebuffer handle is created once at startup; the scene and resolve framebuffer handles are created
 * lazily on first demand and never deleted and recreated during the run (deleted only in {@link #delete()} at exit).
 * Renderbuffer storage is allocated strictly on demand per {@link SurfacePlan}, resized in place when dimensions or
 * sample counts change, and explicitly detached and deleted as soon as a mode switch no longer needs an optional
 * attachment so no dead VRAM lingers. Repeated frames with an unchanged {@link SurfacePlan} make zero GL calls.
 *
 * <p>Render thread only.
 */
final class RenderSurface {

    private final int maxRenderbufferSize;
    private final int maxSamples;

    private int outputFbo;
    private int outputColour;
    private int outputDepth;
    private boolean outputColourAttached;
    private int outputWidth;
    private int outputHeight;

    private int sceneFbo;
    private int sceneColour;
    private int sceneDepth;
    private int sceneWidth;
    private int sceneHeight;
    private int sceneSamples = -1;

    private int resolveFbo;
    private int resolveColour;
    private int resolveWidth;
    private int resolveHeight;

    private SurfacePlan currentPlan;

    /** Queries driver limits once and allocates the output framebuffer handle (with no storage until {@link #prepare}). */
    RenderSurface() {
        DiceRenderer.checkRenderThread();
        maxRenderbufferSize = Math.max(1, glGetInteger(GL_MAX_RENDERBUFFER_SIZE));
        maxSamples = Math.max(0, glGetInteger(GL_MAX_SAMPLES));
        outputFbo = glGenFramebuffers();
        outputColour = glGenRenderbuffers();
    }

    /**
     * Plans sizes and attachments for a physical view size and Quality Preset using this driver's limits.
     *
     * @param viewWidth requested view width in physical pixels, at least 1
     * @param viewHeight requested view height in physical pixels, at least 1
     * @param preset active Quality Preset
     * @return the surface plan for this frame
     */
    SurfacePlan plan(int viewWidth, int viewHeight, QualityPreset preset) {
        return SurfacePlan.of(viewWidth, viewHeight, preset, maxRenderbufferSize, maxSamples);
    }

    /**
     * Ensures every framebuffer and renderbuffer matches {@code plan}. Must be called before GPU timing begins so
     * storage reallocation never skews measured frame times. Performs zero GL calls when {@code plan} matches the
     * last prepared plan, and leaves framebuffer {@code 0} bound when work was done.
     *
     * @param plan the target plan for this frame
     * @throws IllegalStateException if any active framebuffer is incomplete after storage reallocation
     */
    void prepare(SurfacePlan plan) {
        DiceRenderer.checkRenderThread();
        Objects.requireNonNull(plan, "plan");
        if (plan.equals(currentPlan)) {
            return;
        }
        prepareOutput(plan);
        prepareScene(plan);
        prepareResolve(plan);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        currentPlan = plan;
    }

    /** Binds the framebuffer the scene draws into for the current {@link SurfacePlan}. */
    void bindDrawFramebuffer() {
        if (currentPlan == null) {
            throw new IllegalStateException("the render surface has not been prepared");
        }
        glBindFramebuffer(GL_FRAMEBUFFER, currentPlan.needsScene() ? sceneFbo : outputFbo);
    }

    /**
     * Resolves and scales what was drawn into the output framebuffer, according to the current {@link SurfacePlan}.
     * Performs zero blits when drawing directly into the output framebuffer ({@code !plan.needsScene()}).
     */
    void resolveToOutput() {
        if (currentPlan == null || !currentPlan.needsScene()) {
            return;
        }
        int drawWidth = currentPlan.drawWidth();
        int drawHeight = currentPlan.drawHeight();
        int source = sceneFbo;
        if (currentPlan.needsResolve()) {
            // A multisampled blit cannot scale: resolve into the single-sampled twin first, then scale up linearly.
            glBindFramebuffer(GL_READ_FRAMEBUFFER, sceneFbo);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, resolveFbo);
            glBlitFramebuffer(0, 0, drawWidth, drawHeight, 0, 0, drawWidth, drawHeight,
                    GL_COLOR_BUFFER_BIT, GL_NEAREST);
            source = resolveFbo;
        }
        glBindFramebuffer(GL_READ_FRAMEBUFFER, source);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, outputFbo);
        glBlitFramebuffer(0, 0, drawWidth, drawHeight, 0, 0, currentPlan.targetWidth(), currentPlan.targetHeight(),
                GL_COLOR_BUFFER_BIT, currentPlan.scaled() ? GL_LINEAR : GL_NEAREST);
    }

    /** Binds the output framebuffer as the read framebuffer (colour attachment 0) for the transport. */
    void bindOutputForReading() {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, outputFbo);
        glReadBuffer(GL_COLOR_ATTACHMENT0);
    }

    /**
     * Returns a diagnostic snapshot of active FBO handles and attachments, for GL tests.
     *
     * @return the current framebuffer diagnostics snapshot
     */
    FboDiagnostics diagnostics() {
        DiceRenderer.checkRenderThread();
        return new FboDiagnostics(
                outputFbo,
                sceneFbo,
                resolveFbo,
                outputDepth != 0,
                sceneColour != 0 && sceneDepth != 0,
                resolveColour != 0,
                currentPlan);
    }

    /** Deletes every framebuffer and renderbuffer handle. At exit only. */
    void delete() {
        DiceRenderer.checkRenderThread();
        if (outputDepth != 0) {
            glDeleteRenderbuffers(outputDepth);
            outputDepth = 0;
        }
        if (outputColour != 0) {
            glDeleteRenderbuffers(outputColour);
            outputColour = 0;
        }
        if (outputFbo != 0) {
            glDeleteFramebuffers(outputFbo);
            outputFbo = 0;
        }
        if (sceneColour != 0) {
            glDeleteRenderbuffers(sceneColour);
            sceneColour = 0;
        }
        if (sceneDepth != 0) {
            glDeleteRenderbuffers(sceneDepth);
            sceneDepth = 0;
        }
        if (sceneFbo != 0) {
            glDeleteFramebuffers(sceneFbo);
            sceneFbo = 0;
        }
        if (resolveColour != 0) {
            glDeleteRenderbuffers(resolveColour);
            resolveColour = 0;
        }
        if (resolveFbo != 0) {
            glDeleteFramebuffers(resolveFbo);
            resolveFbo = 0;
        }
        outputColourAttached = false;
        outputWidth = 0;
        outputHeight = 0;
        sceneWidth = 0;
        sceneHeight = 0;
        sceneSamples = -1;
        resolveWidth = 0;
        resolveHeight = 0;
        currentPlan = null;
    }

    private void prepareOutput(SurfacePlan plan) {
        boolean resized = plan.targetWidth() != outputWidth || plan.targetHeight() != outputHeight;
        boolean wantDepth = plan.needsOutputDepth();
        boolean attachDepth = wantDepth && outputDepth == 0;
        boolean detachDepth = !wantDepth && outputDepth != 0;
        if (!resized && !attachDepth && !detachDepth && outputColourAttached) {
            return;
        }
        if (resized) {
            allocateRenderbuffer(outputColour, GL_RGBA8, plan.targetWidth(), plan.targetHeight(), 0);
        }
        if (attachDepth) {
            outputDepth = glGenRenderbuffers();
        }
        if (wantDepth && (attachDepth || resized)) {
            allocateRenderbuffer(outputDepth, GL_DEPTH24_STENCIL8, plan.targetWidth(), plan.targetHeight(), 0);
        }
        glBindFramebuffer(GL_FRAMEBUFFER, outputFbo);
        if (!outputColourAttached || resized) {
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, outputColour);
            outputColourAttached = true;
        }
        if (wantDepth && (attachDepth || resized)) {
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, outputDepth);
        } else if (detachDepth) {
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, 0);
            glDeleteRenderbuffers(outputDepth);
            outputDepth = 0;
        }
        checkComplete("output", plan.targetWidth(), plan.targetHeight(), 0);
        outputWidth = plan.targetWidth();
        outputHeight = plan.targetHeight();
    }

    private void prepareScene(SurfacePlan plan) {
        if (!plan.needsScene()) {
            if (sceneColour != 0 || sceneDepth != 0) {
                glBindFramebuffer(GL_FRAMEBUFFER, sceneFbo);
                if (sceneColour != 0) {
                    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, 0);
                    glDeleteRenderbuffers(sceneColour);
                    sceneColour = 0;
                }
                if (sceneDepth != 0) {
                    glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, 0);
                    glDeleteRenderbuffers(sceneDepth);
                    sceneDepth = 0;
                }
                sceneWidth = 0;
                sceneHeight = 0;
                sceneSamples = -1;
            }
            return;
        }
        boolean created = sceneColour == 0;
        boolean changed = created
                || plan.drawWidth() != sceneWidth
                || plan.drawHeight() != sceneHeight
                || plan.samples() != sceneSamples;
        if (!changed) {
            return;
        }
        if (sceneFbo == 0) {
            sceneFbo = glGenFramebuffers();
        }
        if (created) {
            sceneColour = glGenRenderbuffers();
            sceneDepth = glGenRenderbuffers();
        }
        allocateRenderbuffer(sceneColour, GL_RGBA8, plan.drawWidth(), plan.drawHeight(), plan.samples());
        allocateRenderbuffer(sceneDepth, GL_DEPTH24_STENCIL8, plan.drawWidth(), plan.drawHeight(), plan.samples());
        glBindFramebuffer(GL_FRAMEBUFFER, sceneFbo);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, sceneColour);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, sceneDepth);
        checkComplete("scene", plan.drawWidth(), plan.drawHeight(), plan.samples());
        sceneWidth = plan.drawWidth();
        sceneHeight = plan.drawHeight();
        sceneSamples = plan.samples();
    }

    private void prepareResolve(SurfacePlan plan) {
        if (!plan.needsResolve()) {
            if (resolveColour != 0) {
                glBindFramebuffer(GL_FRAMEBUFFER, resolveFbo);
                glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, 0);
                glDeleteRenderbuffers(resolveColour);
                resolveColour = 0;
                resolveWidth = 0;
                resolveHeight = 0;
            }
            return;
        }
        boolean created = resolveColour == 0;
        boolean changed = created || plan.drawWidth() != resolveWidth || plan.drawHeight() != resolveHeight;
        if (!changed) {
            return;
        }
        if (resolveFbo == 0) {
            resolveFbo = glGenFramebuffers();
        }
        if (created) {
            resolveColour = glGenRenderbuffers();
        }
        allocateRenderbuffer(resolveColour, GL_RGBA8, plan.drawWidth(), plan.drawHeight(), 0);
        glBindFramebuffer(GL_FRAMEBUFFER, resolveFbo);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, resolveColour);
        checkComplete("resolve", plan.drawWidth(), plan.drawHeight(), 0);
        resolveWidth = plan.drawWidth();
        resolveHeight = plan.drawHeight();
    }

    private static void allocateRenderbuffer(int renderbuffer, int internalFormat, int width, int height, int samples) {
        glBindRenderbuffer(GL_RENDERBUFFER, renderbuffer);
        if (samples == 0) {
            glRenderbufferStorage(GL_RENDERBUFFER, internalFormat, width, height);
        } else {
            glRenderbufferStorageMultisample(GL_RENDERBUFFER, samples, internalFormat, width, height);
        }
        glBindRenderbuffer(GL_RENDERBUFFER, 0);
    }

    private static void checkComplete(String name, int width, int height, int samples) {
        int status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        if (status != GL_FRAMEBUFFER_COMPLETE) {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            throw new IllegalStateException("the " + name + " framebuffer is incomplete at " + width + "x" + height
                    + " with " + samples + " samples (status 0x" + Integer.toHexString(status) + ")");
        }
    }
}
