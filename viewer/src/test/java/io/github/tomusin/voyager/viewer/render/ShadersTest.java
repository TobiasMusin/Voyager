package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.FloatBuffer;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryUtil;
import org.junit.jupiter.api.Test;

/**
 * The two silent ways a frame can come out wrong without a single exception.
 *
 * <p>A uniform whose name the shader does not declare comes back from
 * {@code glGetUniformLocation} as -1, its upload is ignored, and the picture is simply wrong. A
 * matrix buffer whose limit was set to zero by a {@code flip()} uploads nothing, and the uniform
 * keeps the driver's default zeros. Both were real regressions, both survived a green build, and
 * neither is visible to the renderer's own code — so they are checked here instead.</p>
 */
class ShadersTest {

    /** Every uniform {@link Renderer} looks up by name. */
    private static final List<String> UNIFORMS = List.of("uMVP", "uModel", "uCameraPosition",
            "uViewDirection", "uParallelView", "uCoordinateColorMode", "uSelected", "uBaseColor");

    private static final Pattern UNIFORM_DECLARATION = Pattern.compile("\\buniform\\s+\\w+\\s+(\\w+)\\s*;");

    @Test
    void everyUniformTheRendererLooksUpIsDeclaredByTheShader() {
        String source = Shaders.DEFAULT.vertex() + Shaders.DEFAULT.fragment();
        for (String uniform : UNIFORMS) {
            assertTrue(source.contains("uniform") && source.contains(uniform),
                    "the renderer uploads " + uniform + " but the shader does not declare it");
        }
    }

    @Test
    void theShaderDeclaresNoUniformTheRendererDoesNotKnow() {
        String source = Shaders.DEFAULT.vertex() + Shaders.DEFAULT.fragment();
        Matcher declarations = UNIFORM_DECLARATION.matcher(source);
        while (declarations.find()) {
            String name = declarations.group(1);
            assertTrue(UNIFORMS.contains(name),
                    "the shader declares " + name + " but nothing ever uploads it, so it stays at zero");
        }
    }

    /**
     * joml writes through the buffer's address without advancing its position, so a {@code flip()}
     * afterwards leaves a limit of zero and LWJGL uploads no floats at all. The uniform then keeps
     * the driver's default zeros and every vertex collapses to the middle of the screen.
     */
    @Test
    void aCopiedMatrixBufferStillHoldsSixteenReadableFloats() {
        FloatBuffer buffer = MemoryUtil.memAllocFloat(16);
        try {
            Matrix4fc matrix = new Matrix4f().translation(3.0f, -2.0f, 7.0f);
            Renderer.copy(matrix, buffer);

            assertEquals(0, buffer.position(), "LWJGL reads from the position, so it has to be zero");
            assertEquals(16, buffer.limit(), "a flipped buffer uploads nothing");
            assertEquals(3.0f, buffer.get(12), "the translation did not reach the buffer");
            assertEquals(-2.0f, buffer.get(13));
            assertEquals(7.0f, buffer.get(14));
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }

    @Test
    void copyingTwiceOverwritesRatherThanAppends() {
        FloatBuffer buffer = MemoryUtil.memAllocFloat(16);
        try {
            Renderer.copy(new Matrix4f().translation(1.0f, 0.0f, 0.0f), buffer);
            Renderer.copy(new Matrix4f().translation(9.0f, 0.0f, 0.0f), buffer);
            assertEquals(0, buffer.position());
            assertEquals(9.0f, buffer.get(12));
        } finally {
            MemoryUtil.memFree(buffer);
        }
    }
}
