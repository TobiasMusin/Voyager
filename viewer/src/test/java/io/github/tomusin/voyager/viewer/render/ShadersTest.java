package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.FloatBuffer;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.tomusin.voyager.core.hub.RenderScene;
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
            "uViewDirection", "uParallelView", "uCoordinateColorMode", "uNormalMatrix",
            "uShadingMode", "uHasAuthoredNormal", "uSelected", "uBaseColor",
            "uAmbientColor", "uSpecularColor", "uEmissionColor", "uShininess",
            "uLightCount", "uLightType", "uLightDir", "uLightColor", "uLightSpecularColor",
            "uLightPos", "uLightSpot",
            "uLightRange", "uGlobalAmbient");

    /** The uniforms of the backdrop program, which {@link Renderer} looks up separately. */
    private static final List<String> BACKGROUND_UNIFORMS = List.of("uBackgroundBottom", "uBackgroundTop");

    /**
     * The uniforms of the gizmo program. It is compiled verbatim like the backdrop's, so a uniform
     * here that the renderer never uploads would leave a handle unlit or collapse it to the origin.
     */
    private static final List<String> GIZMO_UNIFORMS = List.of("uMVP", "uLightDir");

    /**
     * The uniforms of the ground grid program. Compiled verbatim like the other two, so a uniform here
     * that the renderer never uploads would leave the grid collapsed to the origin or unlit.
     */
    private static final List<String> GRID_UNIFORMS = List.of("uMVP", "uFadeOrigin", "uFadeRadius");

    /**
     * The uniforms of the screen-space overlay program the rubber band is drawn with. It is compiled
     * verbatim like the other decorations, so a uniform here the renderer never uploads would collapse
     * the rectangle to nothing by a zero viewport.
     */
    private static final List<String> OVERLAY_UNIFORMS = List.of("uViewport");

    /**
     * Array uniforms count too: {@code uniform vec3 uLightDir[MAX_LIGHTS];} has no plain
     * {@code name;} to match, and a regex blind to it would let a light uniform go unnoticed.
     */
    private static final Pattern UNIFORM_DECLARATION =
            Pattern.compile("\\buniform\\s+\\w+\\s+(\\w+)\\s*(\\[[^]]*])?\\s*;");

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

    @Test
    void everyUniformTheBackdropUsesIsUploadedByTheRenderer() {
        String source = Shaders.DEFAULT_BACKGROUND.vertex() + Shaders.DEFAULT_BACKGROUND.fragment();
        for (String uniform : BACKGROUND_UNIFORMS) {
            assertTrue(source.contains("uniform") && source.contains(uniform),
                    "the renderer uploads " + uniform + " but the backdrop shader does not declare it");
        }
    }

    /**
     * The backdrop program is compiled verbatim, without {@link Renderer}'s placeholder substitution,
     * so a placeholder in it would be a compile error on the first frame rather than a wrong number.
     */
    @Test
    void theBackdropShaderIsCompiledWithoutPlaceholders() {
        for (String source : List.of(Shaders.DEFAULT_BACKGROUND.vertex(),
                Shaders.DEFAULT_BACKGROUND.fragment())) {
            Matcher declarations = UNIFORM_DECLARATION.matcher(source);
            while (declarations.find()) {
                String name = declarations.group(1);
                assertTrue(BACKGROUND_UNIFORMS.contains(name),
                        "the backdrop declares " + name + " but nothing ever uploads it");
            }
            assertTrue(!Pattern.compile("%\\w+%").matcher(source).find(),
                    "the backdrop shader holds a placeholder nothing replaces");
        }
    }

    /**
     * The gizmo program is compiled verbatim like the backdrop's. A uniform declared there and never
     * uploaded would leave every handle unlit (or collapsed to the origin by a zero matrix), which
     * reads as a rendering bug rather than a missing upload.
     */
    @Test
    void everyUniformTheGizmoUsesIsUploadedByTheRenderer() {
        String source = Shaders.DEFAULT_GIZMO.vertex() + Shaders.DEFAULT_GIZMO.fragment();
        for (String uniform : GIZMO_UNIFORMS) {
            assertTrue(source.contains("uniform") && source.contains(uniform),
                    "the renderer uploads " + uniform + " but the gizmo shader does not declare it");
        }
    }

    @Test
    void theGizmoShaderDeclaresNoUniformTheRendererDoesNotKnow() {
        String source = Shaders.DEFAULT_GIZMO.vertex() + Shaders.DEFAULT_GIZMO.fragment();
        Matcher declarations = UNIFORM_DECLARATION.matcher(source);
        while (declarations.find()) {
            String name = declarations.group(1);
            assertTrue(GIZMO_UNIFORMS.contains(name),
                    "the gizmo shader declares " + name + " but nothing ever uploads it, so it stays at zero");
        }
    }

    @Test
    void theGizmoShaderIsCompiledWithoutPlaceholders() {
        for (String source : List.of(Shaders.DEFAULT_GIZMO.vertex(), Shaders.DEFAULT_GIZMO.fragment())) {
            assertTrue(!Pattern.compile("%\\w+%").matcher(source).find(),
                    "the gizmo shader holds a placeholder nothing replaces");
        }
    }

    /**
     * The grid program is compiled verbatim like the other two decorations. A uniform declared there
     * and never uploaded would leave the grid collapsed to the origin by a zero matrix, which reads as
     * a broken grid rather than as a missing upload.
     */
    @Test
    void everyUniformTheGridUsesIsUploadedByTheRenderer() {
        String source = Shaders.DEFAULT_GRID.vertex() + Shaders.DEFAULT_GRID.fragment();
        for (String uniform : GRID_UNIFORMS) {
            assertTrue(source.contains("uniform") && source.contains(uniform),
                    "the renderer uploads " + uniform + " but the grid shader does not declare it");
        }
    }

    @Test
    void theGridShaderDeclaresNoUniformTheRendererDoesNotKnow() {
        String source = Shaders.DEFAULT_GRID.vertex() + Shaders.DEFAULT_GRID.fragment();
        Matcher declarations = UNIFORM_DECLARATION.matcher(source);
        while (declarations.find()) {
            String name = declarations.group(1);
            assertTrue(GRID_UNIFORMS.contains(name),
                    "the grid shader declares " + name + " but nothing ever uploads it, so it stays at zero");
        }
    }

    @Test
    void theGridShaderIsCompiledWithoutPlaceholders() {
        for (String source : List.of(Shaders.DEFAULT_GRID.vertex(), Shaders.DEFAULT_GRID.fragment())) {
            assertTrue(!Pattern.compile("%\\w+%").matcher(source).find(),
                    "the grid shader holds a placeholder nothing replaces");
        }
    }

    @Test
    void everyUniformTheOverlayUsesIsUploadedByTheRenderer() {
        String source = Shaders.DEFAULT_OVERLAY.vertex() + Shaders.DEFAULT_OVERLAY.fragment();
        for (String uniform : OVERLAY_UNIFORMS) {
            assertTrue(source.contains("uniform") && source.contains(uniform),
                    "the renderer uploads " + uniform + " but the overlay shader does not declare it");
        }
    }

    @Test
    void theOverlayShaderDeclaresNoUniformTheRendererDoesNotKnow() {
        String source = Shaders.DEFAULT_OVERLAY.vertex() + Shaders.DEFAULT_OVERLAY.fragment();
        Matcher declarations = UNIFORM_DECLARATION.matcher(source);
        while (declarations.find()) {
            String name = declarations.group(1);
            assertTrue(OVERLAY_UNIFORMS.contains(name),
                    "the overlay shader declares " + name + " but nothing ever uploads it, so it stays at zero");
        }
    }

    /**
     * The overlay reads a pixel position and a colour, which is the layout {@link MarqueeGeometry}
     * writes. If the two disagree, the rectangle is drawn in whatever the driver finds at that offset.
     */
    @Test
    void theOverlayShaderReadsTheAttributesTheMarqueeWrites() {
        String vertex = Shaders.DEFAULT_OVERLAY.vertex();
        assertTrue(vertex.contains("layout(location = 0) in vec2"),
                "the overlay's pixel attribute is no longer the vec2 at offset 0");
        assertTrue(vertex.contains("layout(location = 1) in vec4"),
                "the overlay's colour attribute is no longer the vec4 after it");
        assertEquals(MarqueeGeometry.FLOATS_PER_VERTEX, 6,
                "the packed vertex and the shader's attributes have to move together");
    }

    /**
     * The grid's vertex shader reads its colour from attribute 1, which is the attribute the renderer
     * hands it. If the two ever disagree about the layout, the lines are drawn in whatever the driver
     * finds at that offset - usually black, usually invisible - and nothing says so.
     */
    @Test
    void theGridShaderReadsTheAttributesTheRendererLaysOut() {
        String vertex = Shaders.DEFAULT_GRID.vertex();
        assertTrue(vertex.contains("layout(location = 0) in vec3"),
                "the grid's position attribute is no longer the vec3 at offset 0");
        assertTrue(vertex.contains("layout(location = 1) in vec4"),
                "the grid's colour attribute is no longer the vec4 after it");
        assertEquals(GroundGrid.FLOATS_PER_VERTEX, 7,
                "the packed vertex and the shader's attributes have to move together");
    }

    /**
     * The mesh shader reads authored normals from attribute 1, which is the second buffer
     * {@link GpuBufferCache} binds. If the two disagree about the layout, smooth shading lights every
     * part from whatever the driver finds at that offset, and the picture only looks a little odd.
     */
    @Test
    void theMeshShaderReadsAuthoredNormalsFromTheAttributeTheCacheUploads() {
        String vertex = Shaders.DEFAULT.vertex();
        assertTrue(vertex.contains("layout(location = 0) in vec3"),
                "the mesh's position attribute is no longer the vec3 at offset 0");
        assertTrue(vertex.contains("layout(location = 1) in vec3 aNormal"),
                "the mesh shader no longer reads authored normals at attribute 1");
    }

    /**
     * A placeholder the renderer forgets to replace is a shader compile error at run time, on the
     * first frame, in whoever embedded us. The names are checked rather than the values because a
     * wrong value is a wrong picture, while a left placeholder is a crash.
     */
    @Test
    void everyPlaceholderInTheShaderSourceIsReplacedWhenTheProgramIsBuilt() {
        DrawList bounds = new DrawList(List.of(), 1.0f, 2.0f, 3.0f, 40.0f);
        for (String source : List.of(Shaders.DEFAULT.vertex(), Shaders.DEFAULT.fragment())) {
            String substituted = Renderer.substituteShaderConstants(source, bounds);
            Matcher placeholders = Pattern.compile("%\\w+%").matcher(substituted);
            String left = placeholders.find() ? placeholders.group() : null;
            assertTrue(left == null, "left unreplaced in the shader source: " + left);
        }
    }

    /**
     * The shader's light arrays and the renderer's upload buffers have to be the same length, or a
     * frame with the cap raised writes past the array and the driver is free to do anything.
     */
    @Test
    void theShaderSizesItsLightArraysByTheSameCapTheRendererUploads() {
        String fragment = Renderer.substituteShaderConstants(Shaders.DEFAULT.fragment(),
                new DrawList(List.of(), 0.0f, 0.0f, 0.0f, 1.0f));
        Matcher declared = Pattern.compile("const int MAX_LIGHTS = (\\d+);").matcher(fragment);
        assertTrue(declared.find(), "the fragment shader no longer declares MAX_LIGHTS");
        assertEquals(RenderScene.MAX_EVALUATED_LIGHTS, Integer.parseInt(declared.group(1)),
                "the shader's arrays and the renderer's buffers disagree");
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
