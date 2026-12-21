package io.github.tomusin.voyager.viewer.render;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

import io.github.tomusin.voyager.core.render.AntiAliasing;

/**
 * The OpenGL side of multisampling, shared by every surface that offers it.
 *
 * <p>A surface cannot promise a sample count: the driver's {@code GL_MAX_SAMPLES} decides what is
 * buildable, and a driver handed more than that does not refuse — it quietly picks something else and
 * the picture comes back with edges nobody asked for. So each surface asks this what to build, and
 * reports the answer. Keeping the query in one place is also what makes the on-screen canvas and an
 * offscreen capture agree: the same request gives the same count in both, so a PNG of a part has the
 * edges the person was looking at.</p>
 */
public final class Multisampling {

    private Multisampling() {
    }

    /**
     * Lowers a requested count to what the driver in the current context can actually do.
     *
     * <p>{@code GL_MAX_SAMPLES} is the hardware's limit and is not always a power of two: a driver
     * reporting 6 still has to be given 4, which is why the answer is the largest supported count at
     * or below both the request and the limit rather than the limit itself.</p>
     *
     * @param requested samples per pixel, as asked for by the host
     * @return 0 when the request is 0, when there is no current context to ask, or when the driver
     *         reports no multisampling at all
     */
    public static int clamp(int requested) {
        if (requested <= 0) {
            return 0;
        }
        int max;
        try {
            max = GL30.glGetInteger(GL30.GL_MAX_SAMPLES);
        } catch (RuntimeException | LinkageError noContext) {
            return 0; // no context to ask, so no multisampling to promise
        }
        int chosen = 0;
        for (int candidate : AntiAliasing.SUPPORTED_SAMPLE_COUNTS) {
            if (candidate <= requested && candidate <= max) {
                chosen = candidate;
            }
        }
        return chosen;
    }

    /**
     * Turns rasterised multisampling on or off for whatever is drawn next.
     *
     * <p>Building a multisampled buffer is not enough: without {@code GL_MULTISAMPLE} the driver
     * rasterises a single sample and the extra memory buys nothing. It is global state rather than
     * framebuffer state, so a surface sets it when it claims its draw target — which is the only
     * moment it knows whether that target is multisampled.</p>
     */
    public static void enable(boolean on) {
        if (on) {
            GL11.glEnable(GL13.GL_MULTISAMPLE);
        } else {
            GL11.glDisable(GL13.GL_MULTISAMPLE);
        }
    }
}
