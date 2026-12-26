package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL30;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.Light;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.hub.RenderMesh;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.render.ShadingMode;

/**
 * The offscreen path: a frame drawn into a framebuffer with no window anywhere, read back and written
 * as a PNG. This is what an embedding host without a 3D widget gets, and the only way a build with no
 * desktop session can produce a picture at all.
 *
 * <p>These tests need a real OpenGL 3.3 core context. One is opened on an invisible GLFW window, which
 * works on a machine with a desktop session and a driver; where there is none, the tests skip rather
 * than fail, because the absence of a display is not a defect in the renderer.</p>
 */
class OffscreenSurfaceTest {

    private static final Path FIXTURE = Path.of("..", "core", "src", "main", "resources", "9.5",
            "CoffeeMaker.jt").toAbsolutePath().normalize();

    private static long window;

    @BeforeAll
    static void openAContextWithoutAWindow() {
        assumeTrue(Files.isRegularFile(FIXTURE), "missing " + FIXTURE);
        GLFWErrorCallback.createPrint(System.err).set();
        assumeTrue(org.lwjgl.glfw.GLFW.glfwInit(), "no GLFW on this machine");
        org.lwjgl.glfw.GLFW.glfwDefaultWindowHints();
        org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_OPENGL_PROFILE,
                org.lwjgl.glfw.GLFW.GLFW_OPENGL_CORE_PROFILE);
        org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_OPENGL_FORWARD_COMPAT,
                org.lwjgl.glfw.GLFW.GLFW_TRUE);
        org.lwjgl.glfw.GLFW.glfwWindowHint(org.lwjgl.glfw.GLFW.GLFW_VISIBLE, org.lwjgl.glfw.GLFW.GLFW_FALSE);
        window = org.lwjgl.glfw.GLFW.glfwCreateWindow(64, 64, "voyager-offscreen-test", 0, 0);
        if (window == 0) {
            org.lwjgl.glfw.GLFW.glfwTerminate();
        }
        assumeTrue(window != 0, "no OpenGL context available here");
        org.lwjgl.glfw.GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
    }

    @AfterAll
    static void closeTheContext() {
        if (window != 0) {
            GL.setCapabilities(null);
            org.lwjgl.glfw.GLFW.glfwDestroyWindow(window);
            org.lwjgl.glfw.GLFW.glfwTerminate();
            window = 0;
        }
    }

    /** True when this machine gave us a context to test against. */
    private static boolean haveContext() {
        return window != 0;
    }

    @Test
    void aFrameIsDrawnAndReadBackWithTheRowsTopDown() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            surface.resize(160, 120);
            assertEquals(160, surface.width());
            assertEquals(120, surface.height());

            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundColor(0.25f, 0.5f, 0.75f, 1.0f);
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
            }

            try (RenderFrame frame = new RenderFrame()) {
                surface.readInto(frame);
                assertEquals(160, frame.width());
                assertEquals(120, frame.height());

                // The clear colour, and only the clear colour, in every corner. rgbaAt packs the
                // bytes in memory order: red in the top byte, alpha in the bottom one.
                int expected = (0x40 << 24) | (0x80 << 16) | (0xBF << 8) | 0xFF;
                for (int[] corner : new int[][] {{0, 0}, {159, 0}, {0, 119}, {159, 119}}) {
                    int actual = frame.rgbaAt(corner[0], corner[1]);
                    // One unit of tolerance either way: the driver rounds the clear value to a byte.
                    for (int shift = 0; shift < 32; shift += 8) {
                        int want = (expected >> shift) & 0xFF;
                        int got = (actual >> shift) & 0xFF;
                        assertTrue(Math.abs(want - got) <= 1,
                                "channel at " + shift + " is " + got + ", wanted " + want
                                        + " in " + Integer.toHexString(actual));
                    }
                }

                // The part fills the frame, so somewhere in it there is a pixel that is not the
                // background. Which pixel that is depends on the geometry, so the scan is the check.
                int drawn = 0;
                for (int y = 0; y < 120; y++) {
                    for (int x = 0; x < 160; x++) {
                        if (frame.rgbaAt(x, y) != expected) {
                            drawn++;
                        }
                    }
                }
                assertTrue(drawn > 100, "nothing was drawn into the framebuffer: " + drawn + " pixels");
            }
        }
    }

    /**
     * The acceptance for this phase: a PNG with nothing behind the part. The alpha has to travel from
     * the clear colour, through the framebuffer, into the file, which is exactly the chain a host
     * compositing a cut-out depends on.
     */
    @Test
    void aTransparentBackgroundReachesThePng() throws Exception {
        assumeTrue(haveContext());
        File png = File.createTempFile("voyager-offscreen-", ".png");
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            surface.resize(96, 96);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundColor(0f, 0f, 0f, 0f);
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
            }
            surface.writePng(png);
        } finally {
            png.deleteOnExit();
        }

        BufferedImage image = ImageIO.read(png);
        assertNotNull(image);
        assertEquals(96, image.getWidth());
        assertEquals(96, image.getHeight());
        int corner = image.getRGB(0, 0);
        assertEquals(0, (corner >>> 24), "the corner of the PNG is not transparent: "
                + Integer.toHexString(corner));
    }

    /**
     * A host that renders a run of frames into one surface must be able to read each one back without
     * resizing in between, and must be able to render again after a read.
     */
    @Test
    void readingDoesNotStrayFromTheFramebuffer() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            surface.resize(64, 64);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT);
                    RenderFrame frame = new RenderFrame()) {
                renderer.setBackgroundColor(0.1f, 0.9f, 0.1f, 1.0f);
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(frame);
                int first = frame.rgbaAt(0, 0);

                renderer.setBackgroundColor(0.9f, 0.1f, 0.1f, 1.0f);
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(frame);
                int second = frame.rgbaAt(0, 0);

                // Red is the top byte of what rgbaAt returns.
                assertTrue(((second >>> 24) & 0xFF) > ((first >>> 24) & 0xFF),
                        "the second frame did not land in the same framebuffer: "
                                + Integer.toHexString(first) + " then " + Integer.toHexString(second));
            }
        }
    }

    /**
     * A gradient backdrop: darker at the bottom edge, lighter at the top one, with the part drawn in
     * front of it. The corners are the check because a fitted part leaves them empty, and the fade is
     * measured in the picture rather than in the world, so it survives whatever the camera does.
     */
    @Test
    void aGradientBackdropFadesFromBottomToTop() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface();
                RenderFrame frame = new RenderFrame()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            surface.resize(64, 64);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundGradient(0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f);
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
            }
            surface.readInto(frame);

            int top = frame.rgbaAt(0, 0);
            int bottom = frame.rgbaAt(0, 63);
            int topRed = (top >>> 24) & 0xFF;
            int bottomRed = (bottom >>> 24) & 0xFF;
            assertTrue(topRed > 200, "the top edge is not the light end of the gradient: "
                    + Integer.toHexString(top));
            assertTrue(bottomRed < 40, "the bottom edge is not the dark end of the gradient: "
                    + Integer.toHexString(bottom));
            // The fade is grey, not a hue: a mix that swapped the two colour ends would show up here.
            assertEquals(((top >>> 16) & 0xFF), topRed, "the gradient is not neutral: " + Integer.toHexString(top));
            assertEquals(((bottom >>> 8) & 0xFF), bottomRed, "the gradient is not neutral: " + Integer.toHexString(bottom));
        }
    }

    /**
     * Multisampling is decided when the surface is built and cannot be changed afterwards, so the
     * count that survives the driver's limit has to be readable - a host comparing two renders needs
     * to know it did not get what it asked for.
     */
    @Test
    void multisamplingIsChosenAtCreationAndClampedToTheDriver() throws Exception {
        assumeTrue(haveContext());
        int max = GL30.glGetInteger(GL30.GL_MAX_SAMPLES);
        assertTrue(max >= 0);

        assertEquals(0, OffscreenSurface.clampSamples(0));
        assertEquals(0, OffscreenSurface.clampSamples(-4));
        // A count between the supported ones falls to the largest supported one at or below it,
        // which for 1 and 3 means nothing at all and 2 respectively.
        assertEquals(0, OffscreenSurface.clampSamples(1));
        assertEquals(max >= 2 ? 2 : 0, OffscreenSurface.clampSamples(3), "3 must not become 4");
        int eight = OffscreenSurface.clampSamples(8);
        assertTrue(eight <= Math.min(8, max), "promised more than the driver reports");
        assertTrue(eight == 0 || eight >= 2, "a promised count must be one of the supported ones");

        try (OffscreenSurface surface = new OffscreenSurface(8)) {
            assertEquals(8, surface.requestedSamples());
            surface.resize(48, 48);
            assertEquals(OffscreenSurface.clampSamples(8), surface.samples());
        }
    }

    /**
     * A multisampled frame has to be resolved before it can be read, which is the whole reason the
     * surface holds two framebuffers. If the resolve went astray the read-back would be empty.
     */
    @Test
    void aMultisampledFrameIsResolvedOnRead() throws Exception {
        assumeTrue(haveContext());
        assumeTrue(OffscreenSurface.clampSamples(4) >= 2, "this driver offers no multisampling");
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface(4)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            surface.resize(64, 64);
            assertTrue(surface.samples() >= 2);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundColor(0f, 0f, 0f, 1f);
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
            }
            try (RenderFrame frame = new RenderFrame()) {
                surface.readInto(frame);
                int background = (0xFF << 24); // opaque black, packed as rgba in memory
                int drawn = 0;
                for (int y = 0; y < 64; y++) {
                    for (int x = 0; x < 64; x++) {
                        if ((frame.rgbaAt(x, y) & 0xFFFFFF) != 0) {
                            drawn++;
                        }
                    }
                }
                assertTrue(drawn > 100, "the resolved frame is empty: " + drawn + " pixels, background "
                        + Integer.toHexString(background));
            }
        }
    }

    /**
     * The acceptance for the lights phase: lamps carried in the scene model reach the pixels. A scene
     * that registers none draws the studio look it always drew; a scene that registers one does not,
     * and the difference has to be visible in the frame rather than only in the uniform upload.
     */
    @Test
    void aRegisteredLightChangesThePicture() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            surface.resize(64, 64);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT);
                    RenderFrame unlit = new RenderFrame();
                    RenderFrame lit = new RenderFrame()) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);

                scene.setLights(List.of());
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(unlit);

                scene.setLights(List.of(Light.directional(0.1f, 0.2f, 0.97f, 1.0f, 1.0f, 1.0f)));
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(lit);

                int differing = 0;
                for (int y = 0; y < 64; y++) {
                    for (int x = 0; x < 64; x++) {
                        if (unlit.rgbaAt(x, y) != lit.rgbaAt(x, y)) {
                            differing++;
                        }
                    }
                }
                assertTrue(differing > 100,
                        "registering a light changed " + differing + " pixels of " + (64 * 64));
            } finally {
                scene.setLights(List.of());
            }
        }
    }

    /**
     * A light's colour has to arrive with it. The ambient floor is identical in both frames, so any
     * difference between a red lamp and a green one is the lamp's own colour doing the work.
     */
    @Test
    void aLightCarriesItsColourIntoTheShading() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            surface.resize(64, 64);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT);
                    RenderFrame frame = new RenderFrame()) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);

                scene.setLights(List.of(Light.directional(0.1f, 0.2f, 0.97f, 1.0f, 0.0f, 0.0f)));
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(frame);
                long[] redLamp = channelSums(frame);

                scene.setLights(List.of(Light.directional(0.1f, 0.2f, 0.97f, 0.0f, 1.0f, 0.0f)));
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(frame);
                long[] greenLamp = channelSums(frame);

                assertTrue(redLamp[0] > greenLamp[0],
                        "a red lamp did not add red: " + redLamp[0] + " against " + greenLamp[0]);
                assertTrue(greenLamp[1] > redLamp[1],
                        "a green lamp did not add green: " + greenLamp[1] + " against " + redLamp[1]);
            } finally {
                scene.setLights(List.of());
            }
        }
    }

    /**
     * The acceptance for repainting: a colour the host asked the scene for reaches the pixels, not just
     * the draw list. Painting everything red and then everything blue leaves the geometry, the camera
     * and the lights untouched, so the only thing that can move the channel sums is the colour.
     */
    @Test
    void aColourTheHostAskedForReachesThePixels() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            surface.resize(64, 64);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT);
                    RenderFrame frame = new RenderFrame()) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);
                scene.setLights(List.of());

                scene.setMaterial(scene.nodes(), new NodeMaterial(1.0f, 0.0f, 0.0f, 1.0f));
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(frame);
                long[] red = channelSums(frame);

                scene.setMaterial(scene.nodes(), new NodeMaterial(0.0f, 0.0f, 1.0f, 1.0f));
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(frame);
                long[] blue = channelSums(frame);

                scene.setSelection(scene.roots());
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(frame);
                long[] tinted = channelSums(frame);
                assertTrue(tinted[0] > blue[0] && tinted[2] > blue[2] / 3,
                        "selection must add a warm tint without replacing the blue material");

                assertTrue(red[0] > blue[0] * 4,
                        "painting the scene red did not make it red: " + red[0] + " against " + blue[0]);
                assertTrue(blue[2] > red[2] * 4,
                        "painting the scene blue did not make it blue: " + blue[2] + " against " + red[2]);

                scene.clearAllMaterials();
                assertEquals(0, scene.materialOverrideCount(), "clearing left overrides behind");
            }
        }
    }

    /**
     * A spot shines one way. Aimed at the part it lights it; aimed away, only the ambient floor is
     * left. Both lamps sit in the same place with the same reach, so the cone is the only difference.
     */
    @Test
    void aSpotOnlyLightsWhatItPointsAt() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            DrawList geometry = DrawList.from(scene);
            // Hovered above the middle of the part, far enough back that the whole of it sits inside
            // the cone. A range of zero means the light never fades, so distance cannot explain the
            // difference either.
            float standOff = geometry.extent() * 2.0f;
            float x = geometry.centerX();
            float y = geometry.centerY();
            float z = geometry.centerZ() + standOff;

            surface.resize(64, 64);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT);
                    RenderFrame frame = new RenderFrame()) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);

                scene.setLights(List.of(Light.spot(x, y, z, 0.0f, 0.0f, 1.0f,
                        1.0f, 1.0f, 1.0f, 0.0f, 20.0f, 45.0f)));
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(frame);
                int aimed = countLit(frame, 64);

                scene.setLights(List.of(Light.spot(x, y, z, 0.0f, 0.0f, -1.0f,
                        1.0f, 1.0f, 1.0f, 0.0f, 20.0f, 45.0f)));
                renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(frame);
                int turnedAway = countLit(frame, 64);

                assertTrue(aimed > turnedAway,
                        "a spot aimed away from the part lit it as well as one aimed at it: "
                                + aimed + " against " + turnedAway);
            } finally {
                scene.setLights(List.of());
            }
        }
    }

    /**
     * The acceptance for the shading phase: the reflection factors a file authored reach the pixels.
     *
     * <p>The fixture's own parts carry authored factors - roughly a 0.2 grey ambient floor, a grey
     * specular around 0.5 to 0.7 and the exponent 15 JT authors reach for. Stripping them to zero
     * leaves the same geometry, camera, colour and lamps, so the only thing that can dim the frame is
     * the ambient floor and the specular the file asked for never arriving. Voyager used to draw every
     * part with one hardcoded response instead, which is how a scene full of colour came out dark.</p>
     */
    @Test
    void theReflectionTheFileAuthoredReachesThePixels() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            scene.setLights(List.of(Light.directional(0.1f, 0.2f, 0.97f, 1.0f, 1.0f, 1.0f)));
            DrawList frame = DrawList.from(scene);
            surface.resize(64, 64);

            try (Renderer renderer = new Renderer(Shaders.DEFAULT);
                    RenderFrame authored = new RenderFrame();
                    RenderFrame stripped = new RenderFrame()) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);

                renderer.render(frame, new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(authored);

                // Nothing reflected: no ambient floor, no specular, no emission.
                renderer.render(reShaded(frame, new float[] {0, 0, 0, 0, 0, 0, 0, 0, 0, 15.0f}),
                        new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(stripped);

                long[] authoredSum = channelSums(authored);
                long[] strippedSum = channelSums(stripped);
                assertTrue(authoredSum[0] > strippedSum[0] && authoredSum[1] > strippedSum[1]
                                && authoredSum[2] > strippedSum[2],
                        "the authored ambient and specular changed nothing: "
                                + java.util.Arrays.toString(authoredSum) + " against "
                                + java.util.Arrays.toString(strippedSum));
            } finally {
                scene.setLights(List.of());
            }
        }
    }

    /**
     * The shininess exponent is the author's, not the shader's. The same part with a wide lobe (4) and
     * a tight one (256) spreads the same reflected light over different amounts of surface, so the
     * totals have to differ - and the wide lobe has to win, because a highlight that covers more of the
     * part brightens more pixels.
     */
    @Test
    void theShininessTheFileAuthoredChangesTheHighlight() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            scene.setLights(List.of(Light.directional(0.1f, 0.2f, 0.97f, 1.0f, 1.0f, 1.0f)));
            DrawList frame = DrawList.from(scene);
            surface.resize(64, 64);

            // A grey specular on a black background, so the specular term is the only thing that can
            // add light and the exponent is the only thing that differs between the two frames.
            float[] glossy = {0.0f, 0.0f, 0.0f, 0.8f, 0.8f, 0.8f, 0.0f, 0.0f, 0.0f, 4.0f};
            float[] polished = {0.0f, 0.0f, 0.0f, 0.8f, 0.8f, 0.8f, 0.0f, 0.0f, 0.0f, 256.0f};

            try (Renderer renderer = new Renderer(Shaders.DEFAULT);
                    RenderFrame wide = new RenderFrame();
                    RenderFrame tight = new RenderFrame()) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);

                renderer.render(reShaded(frame, glossy), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(wide);
                renderer.render(reShaded(frame, polished), new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(tight);

                assertTrue(countLit(wide, 64) > countLit(tight, 64),
                        "a wide highlight lit no more of the part than a tight one: "
                                + countLit(wide, 64) + " against " + countLit(tight, 64));
            } finally {
                scene.setLights(List.of());
            }
        }
    }

    /**
     * The same frame with every entry's reflection replaced. The nodes, meshes, colours, matrices and
     * bounds are copied untouched, so a difference between the two frames can only be the shading.
     */
    private static DrawList reShaded(DrawList frame, float[] shading) {
        List<DrawList.Entry> entries = new ArrayList<>(frame.entries().size());
        for (DrawList.Entry entry : frame.entries()) {
            entries.add(new DrawList.Entry(entry.node(), entry.mesh(), entry.selected(),
                    entry.modelMatrix(), entry.rgba(), shading.clone()));
        }
        return new DrawList(entries, frame.centerX(), frame.centerY(), frame.centerZ(), frame.extent(),
                frame.sizeX(), frame.sizeY(), frame.sizeZ(), frame.lights());
    }

    private static long[] channelSums(RenderFrame frame) {
        long red = 0;
        long green = 0;
        long blue = 0;
        for (int y = 0; y < frame.height(); y++) {
            for (int x = 0; x < frame.width(); x++) {
                int rgba = frame.rgbaAt(x, y);
                red += (rgba >>> 24) & 0xFF;
                green += (rgba >>> 16) & 0xFF;
                blue += (rgba >>> 8) & 0xFF;
            }
        }
        return new long[] {red, green, blue};
    }

    /** Pixels bright enough to be lit rather than the ambient floor on a black background. */
    private static int countLit(RenderFrame frame, int size) {
        int lit = 0;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int rgba = frame.rgbaAt(x, y);
                int brightest = Math.max((rgba >>> 24) & 0xFF,
                        Math.max((rgba >>> 16) & 0xFF, (rgba >>> 8) & 0xFF));
                if (brightest > 40) {
                    lit++;
                }
            }
        }
        return lit;
    }

    @Test
    void anUnsupportedSampleCountIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new OffscreenSurface(3));
        assertThrows(IllegalArgumentException.class, () -> new OffscreenSurface(1));
        assertThrows(IllegalArgumentException.class, () -> new OffscreenSurface(6));
        assertThrows(IllegalArgumentException.class, () -> new OffscreenSurface(32));
        assertTrue(OffscreenSurface.isSupportedSampleCount(0));
        assertTrue(OffscreenSurface.isSupportedSampleCount(8));
        assertTrue(OffscreenSurface.isSupportedSampleCount(16), "16x is offered when the driver has it");
    }

    /**
     * The point of the whole setting: more samples have to mean softer edges. On a black background a
     * single-sampled silhouette is made of pixels that are either background or fully covered, while a
     * multisampled one has a band of partly covered pixels along it. Counting that band is the only way
     * to see the difference without a person looking at the picture.
     */
    @Test
    void moreSamplesSoftenTheSilhouette() throws Exception {
        assumeTrue(haveContext());
        assumeTrue(OffscreenSurface.clampSamples(8) >= 4, "this driver offers no useful multisampling");
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                RenderFrame plain = new RenderFrame();
                RenderFrame smooth = new RenderFrame()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            DrawList drawList = DrawList.from(scene);
            int size = 128;
            try (OffscreenSurface surface = new OffscreenSurface(0)) {
                surface.resize(size, size);
                assertEquals(0, surface.samples());
                try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                    renderer.setBackgroundColor(0f, 0f, 0f, 1f);
                    renderer.render(drawList, new Camera(), DrawOptions.DEFAULT, surface);
                }
                surface.readInto(plain);
            }
            try (OffscreenSurface surface = new OffscreenSurface(8)) {
                surface.resize(size, size);
                try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                    renderer.setBackgroundColor(0f, 0f, 0f, 1f);
                    renderer.render(drawList, new Camera(), DrawOptions.DEFAULT, surface);
                }
                surface.readInto(smooth);
            }
            int bare = countPartial(plain, size);
            int blended = countPartial(smooth, size);
            assertTrue(bare >= 0 && blended >= 0);
            assertTrue(blended > bare, "no partly covered pixels appeared: " + bare + " without "
                    + "multisampling, " + blended + " with 8x");
        }
    }

    /**
     * Pixels that are neither the black background nor bright enough to be a lit surface: the band a
     * resolved edge leaves behind.
     */
    private static int countPartial(RenderFrame frame, int size) {
        int partial = 0;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int rgba = frame.rgbaAt(x, y);
                int brightest = Math.max((rgba >>> 24) & 0xFF,
                        Math.max((rgba >>> 16) & 0xFF, (rgba >>> 8) & 0xFF));
                if (brightest > 0 && brightest <= 40) {
                    partial++;
                }
            }
        }
        return partial;
    }

    /**
     * The two shading modes have to reach the pixels, and smooth shading has to be the one that hides
     * the tessellation. A coarse quarter sphere is the smallest honest case: its authored normals say
     * "curved", the plane of each triangle says "faceted", and the two answers disagree most where the
     * surface turns away.
     */
    @Test
    void authoredNormalsAreInterpolatedWhenSmoothShadingIsAskedFor() throws Exception {
        assumeTrue(haveContext());
        DrawList dome = new DrawList(List.of(new DrawList.Entry(null, quarterSphere(), false,
                identity())), 0.5f, 0.5f, 0.5f, 1.0f);

        int size = 96;
        try (OffscreenSurface surface = new OffscreenSurface(0);
                RenderFrame smooth = new RenderFrame();
                RenderFrame flat = new RenderFrame()) {
            surface.resize(size, size);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);
                renderer.render(dome, new Camera(), DrawOptions.DEFAULT, surface);
            }
            surface.readInto(smooth);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);
                renderer.render(dome, new Camera(),
                        DrawOptions.DEFAULT.withShading(ShadingMode.FLAT), surface);
            }
            surface.readInto(flat);

            int differing = 0;
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    if (smooth.rgbaAt(x, y) != flat.rgbaAt(x, y)) {
                        differing++;
                    }
                }
            }
            int smoothSteps = countHardSteps(smooth, size);
            int flatSteps = countHardSteps(flat, size);

            assertTrue(differing > 200, "the shading mode changed " + differing + " of " + (size * size)
                    + " pixels; smooth and flat are the same picture");
            assertTrue(flatSteps > smoothSteps, "smooth shading left " + smoothSteps
                    + " hard steps between neighbouring pixels, flat left " + flatSteps
                    + ": the interpolated normals are not reaching the shader");
            assertTrue(smoothSteps * 3 < flatSteps, "smooth shading still shows the triangle seams: "
                    + smoothSteps + " steps against flat's " + flatSteps);
        }
    }

    /**
     * A mesh that carries no normals has nothing to interpolate, so asking for smooth shading must
     * change nothing rather than invent normals — and the unused second vertex attribute, which is
     * left disabled, must not disturb the draw.
     */
    @Test
    void aMeshWithoutAuthoredNormalsShadesTheSameEitherWay() throws Exception {
        assumeTrue(haveContext());
        RenderMesh bare = new RenderMesh(quarterSpherePositions(), quarterSphereIndices());
        DrawList dome = new DrawList(List.of(new DrawList.Entry(null, bare, false, identity())),
                0.5f, 0.5f, 0.5f, 1.0f);

        int size = 64;
        try (OffscreenSurface surface = new OffscreenSurface(0);
                RenderFrame smooth = new RenderFrame();
                RenderFrame flat = new RenderFrame()) {
            surface.resize(size, size);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);
                renderer.render(dome, new Camera(), DrawOptions.DEFAULT, surface);
                surface.readInto(smooth);
                renderer.render(dome, new Camera(),
                        DrawOptions.DEFAULT.withShading(ShadingMode.FLAT), surface);
                surface.readInto(flat);
            }

            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    assertEquals(smooth.rgbaAt(x, y), flat.rgbaAt(x, y),
                            "smooth shading changed a mesh that has no normals at (" + x + "," + y + ")");
                }
            }
        }
    }

    /** The mesh sits where it was built, so the model matrix has nothing to do. */
    private static float[] identity() {
        return new float[] {
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 0.0f,
                0.0f, 0.0f, 0.0f, 1.0f,
        };
    }

    /**
     * A coarse quarter sphere of eight triangles with the normals its surface would have had: every
     * corner normal points away from the centre, which is exactly what a tessellated curved surface
     * stores. Coarse on purpose — the two shading modes differ most when the triangles are few.
     */
    private static RenderMesh quarterSphere() {
        return new RenderMesh(quarterSpherePositions(), quarterSphereIndices(),
                quarterSpherePositions());
    }

    /** Nine points on the unit sphere over the octant where x, y and z are all positive. */
    private static float[] quarterSpherePositions() {
        float[] positions = new float[27];
        int slot = 0;
        for (int band = 0; band <= 2; band++) {
            double latitude = Math.toRadians(90.0 - band * 45.0);
            for (int wedge = 0; wedge <= 2; wedge++) {
                double longitude = Math.toRadians(wedge * 45.0);
                positions[slot++] = (float) (Math.cos(latitude) * Math.cos(longitude));
                positions[slot++] = (float) (Math.cos(latitude) * Math.sin(longitude));
                positions[slot++] = (float) Math.sin(latitude);
            }
        }
        return positions;
    }

    /** Two triangles per cell of that 3x3 grid, wound so their faces point away from the centre. */
    private static int[] quarterSphereIndices() {
        List<Integer> indices = new ArrayList<>();
        for (int band = 0; band < 2; band++) {
            for (int wedge = 0; wedge < 2; wedge++) {
                int near = band * 3 + wedge;
                int far = near + 1;
                int below = near + 3;
                int belowFar = below + 1;
                indices.add(near);
                indices.add(belowFar);
                indices.add(far);
                indices.add(near);
                indices.add(below);
                indices.add(belowFar);
            }
        }
        int[] triangleIndices = new int[indices.size()];
        for (int i = 0; i < triangleIndices.length; i++) {
            triangleIndices[i] = indices.get(i);
        }
        return triangleIndices;
    }

    /**
     * Neighbouring lit pixels whose brightness jumps by a whole step: the seam one flat-shaded
     * triangle leaves beside its neighbour. Pixels at or near the black background are skipped, so a
     * silhouette edge never counts as a seam.
     */
    private static int countHardSteps(RenderFrame frame, int size) {
        int steps = 0;
        for (int y = 0; y < size; y++) {
            int previous = -1;
            for (int x = 0; x < size; x++) {
                int brightness = brightness(frame.rgbaAt(x, y));
                if (previous >= 0 && brightness >= 0 && Math.abs(brightness - previous) >= 12) {
                    steps++;
                }
                previous = brightness;
            }
        }
        return steps;
    }

    /** The brightest channel of a pixel, or -1 when the pixel is the black background. */
    private static int brightness(int rgba) {
        int brightest = Math.max((rgba >>> 24) & 0xFF,
                Math.max((rgba >>> 16) & 0xFF, (rgba >>> 8) & 0xFF));
        return brightest <= 8 ? -1 : brightest;
    }

    /**
     * A host that has not decided a size yet, or whose widget collapsed to nothing, must not be able
     * to build a zero-sized framebuffer - and reading from one must say so rather than return junk.
     */
    @Test
    void aSurfaceWithNoSizeHasNothingToRead() throws Exception {
        assumeTrue(haveContext());
        try (OffscreenSurface surface = new OffscreenSurface()) {
            surface.resize(0, 0);
            assertEquals(0, surface.width());
            assertThrows(IllegalStateException.class, () -> surface.readInto(new RenderFrame()));
            surface.resize(32);
            assertEquals(32, surface.width());
            assertEquals(32, surface.height());
            surface.resize(-5, -5);
            assertEquals(0, surface.width());
        }
    }

    /**
     * Rebuilding at a new size must free the old objects and work anyway, because a host resizing its
     * window does this on every drag.
     */
    /**
     * The ground grid is switched, not styled, so the switch has to reach the pixels. The draw list is
     * deliberately empty: with no part in the picture, every pixel that is not the background can only
     * have come from the grid, which makes "off paints nothing / on paints something" an exact claim
     * rather than a difference in counts.
     */
    @Test
    void theGroundGridPaintsOnlyWhenItIsSwitchedOn() throws Exception {
        assumeTrue(haveContext());
        // A flat box: its bottom snaps to a line just under the middle, well inside the frame.
        DrawList empty = new DrawList(List.of(), 0.0f, 0.0f, 0.0f, 10.0f, 10.0f, 2.0f, 10.0f);
        int black = (0x00 << 24) | (0x00 << 16) | (0x00 << 8) | 0xFF;

        try (OffscreenSurface surface = new OffscreenSurface();
                RenderFrame frame = new RenderFrame()) {
            surface.resize(160, 120);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);
                renderer.render(empty, new Camera(), DrawOptions.DEFAULT, surface);
            }
            surface.readInto(frame);
            assertEquals(0, offColour(frame, black), "the grid painted with nothing switched on");

            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);
                renderer.setGroundGrid(true);
                assertTrue(renderer.groundGrid());
                renderer.render(empty, new Camera(), DrawOptions.DEFAULT, surface);
            }
            surface.readInto(frame);
            int drawn = offColour(frame, black);
            assertTrue(drawn > 100, "the switched-on grid painted " + drawn + " pixels");

            // The grid is a floor, not a backdrop: it has to be fainter than the pure white it would
            // be at full alpha, which is what tells a viewer this is a reference and not a surface.
            int brightest = 0;
            for (int y = 0; y < 120; y++) {
                for (int x = 0; x < 160; x++) {
                    brightest = Math.max(brightest, (frame.rgbaAt(x, y) >>> 24) & 0xFF);
                }
            }
            assertTrue(brightest < 255, "the grid is drawn at full opacity: " + brightest);
        }
    }

    /**
     * The grid is drawn before the parts with depth writes left on, so a part standing on the floor
     * hides the floor behind it rather than the other way round.
     */
    @Test
    void aPartStandingOnTheGridHidesTheGridBehindIt() throws Exception {
        assumeTrue(haveContext());
        assumeTrue(Files.isRegularFile(FIXTURE), "missing " + FIXTURE);
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface();
                RenderFrame frame = new RenderFrame()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            surface.resize(160, 120);
            DrawList draw = DrawList.from(scene);

            int withoutGrid;
            int withGrid;
            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);
                renderer.render(draw, new Camera(), DrawOptions.DEFAULT, surface);
            }
            surface.readInto(frame);
            withoutGrid = offColour(frame, 0x000000FF);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);
                renderer.setGroundGrid(true);
                renderer.render(draw, new Camera(), DrawOptions.DEFAULT, surface);
            }
            surface.readInto(frame);
            withGrid = offColour(frame, 0x000000FF);

            // The grid adds floor around the part but must not eat into its silhouette: a grid drawn
            // over the part would add pixels across the whole frame.
            assertTrue(withGrid > withoutGrid, "the grid added nothing around the part");
            assertTrue(withGrid < withoutGrid * 3,
                    "the grid covers the part: " + withoutGrid + " -> " + withGrid);
        }
    }

    /**
     * The coloured axes are painted wider than the grey raster they sit in.
     *
     * <p>A coloured one-pixel line among one-pixel grey lines is only a slightly prettier grid line,
     * which is not what the axes are for: they have to read as x, z and up at a glance. This checks the
     * pixels rather than the drawing call, because core-profile OpenGL deprecates line widths above one
     * and a driver is free to answer a wider line with a single pixel — which is exactly what this driver
     * does, so the axes have to be bands of triangles instead.</p>
     *
     * <p>The x axis is the only red thing in the picture, so its pixels can be picked out by colour.
     * Dividing how many of them there are by how long the run of them is gives the average thickness
     * of the band, which is the one number that does not depend on how the line happens to be turned
     * on screen.</p>
     */
    @Test
    void anAxisLineIsPaintedWiderThanARasterLine() throws Exception {
        assumeTrue(haveContext());
        DrawList empty = new DrawList(List.of(), 0.0f, 0.0f, 0.0f, 10.0f, 10.0f, 2.0f, 10.0f);

        try (OffscreenSurface surface = new OffscreenSurface();
                RenderFrame frame = new RenderFrame()) {
            surface.resize(160, 120);
            try (Renderer renderer = new Renderer(Shaders.DEFAULT)) {
                renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 1.0f);
                renderer.setGroundGrid(true);
                renderer.render(empty, new Camera(), DrawOptions.DEFAULT, surface);
            }
            surface.readInto(frame);

            List<int[]> rot = new ArrayList<>();
            for (int y = 0; y < frame.height(); y++) {
                for (int x = 0; x < frame.width(); x++) {
                    if (istRot(frame.rgbaAt(x, y))) {
                        rot.add(new int[] {x, y});
                    }
                }
            }
            assertTrue(rot.size() > 50, "the x axis painted " + rot.size() + " pixels: too little to measure");

            double laenge = 0.0;
            for (int i = 0; i < rot.size(); i++) {
                for (int j = i + 1; j < rot.size(); j++) {
                    double dx = rot.get(i)[0] - rot.get(j)[0];
                    double dy = rot.get(i)[1] - rot.get(j)[1];
                    laenge = Math.max(laenge, Math.sqrt(dx * dx + dy * dy));
                }
            }
            double breite = rot.size() / laenge;
            assertTrue(breite >= 1.5,
                    "the axis band is " + breite + " px wide over " + laenge + " px of run: the driver"
                            + " answered the wider line with a single pixel");
        }
    }

    /** Whether a pixel is clearly red, which in this frame can only be the x axis. */
    private static boolean istRot(int rgba) {
        int r = (rgba >>> 24) & 0xFF;
        int g = (rgba >>> 16) & 0xFF;
        int b = (rgba >>> 8) & 0xFF;
        return r - Math.max(g, b) >= 20;
    }

    private static int offColour(RenderFrame frame, int expected) {
        int count = 0;
        for (int y = 0; y < frame.height(); y++) {
            for (int x = 0; x < frame.width(); x++) {
                if (frame.rgbaAt(x, y) != expected) {
                    count++;
                }
            }
        }
        return count;
    }

    @Test
    void resizingRebuildsTheFramebuffer() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface surface = new OffscreenSurface()) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            try (Renderer renderer = new Renderer(Shaders.DEFAULT);
                    RenderFrame frame = new RenderFrame()) {
                for (int size : new int[] {32, 96, 48}) {
                    surface.resize(size, size);
                    renderer.render(DrawList.from(scene), new Camera(), DrawOptions.DEFAULT, surface);
                    surface.readInto(frame);
                    assertEquals(size, frame.width());
                    assertEquals(size, frame.height());
                }
            }
        }
    }
}
