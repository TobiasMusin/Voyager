package io.github.tomusin.voyager.viewer.render;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;

import io.github.tomusin.voyager.core.render.GraphicsSurface;

import static org.lwjgl.glfw.GLFW.glfwDestroyWindow;
import static org.lwjgl.glfw.GLFW.glfwGetFramebufferSize;
import static org.lwjgl.glfw.GLFW.glfwSwapBuffers;

/**
 * A {@link GraphicsSurface} backed by a GLFW window. This is the surface the standalone viewer
 * uses; embedders supply their own.
 *
 * <p>The window's context must already be current. GLFW owns that context, so {@link #close()}
 * clears LWJGL's thread-local capabilities before destroying the window, which keeps LWJGL's
 * debug checks honest if another window is created on the same thread afterwards.</p>
 */
public final class GlfwSurface implements GraphicsSurface {

    private final long window;

    /**
     * @param window a GLFW window whose context is already current on this thread
     */
    public GlfwSurface(long window) {
        this.window = window;
        try {
            GL.getCapabilities();
        } catch (IllegalStateException noContextYet) {
            GL.createCapabilities();
        }
    }

    @Override
    public int width() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            glfwGetFramebufferSize(window, width, height);
            return width.get(0);
        }
    }

    @Override
    public int height() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.mallocInt(1);
            IntBuffer height = stack.mallocInt(1);
            glfwGetFramebufferSize(window, width, height);
            return height.get(0);
        }
    }

    @Override
    public void present() {
        glfwSwapBuffers(window);
    }

    @Override
    public void close() {
        GL.setCapabilities(null);
        glfwDestroyWindow(window);
    }

    /** Frees GLFW itself, which must happen after every window is gone. */
    public static void terminateGlfw() {
        GLFW.glfwTerminate();
    }
}
