package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWErrorCallback;
import org.lwjgl.opengl.GL;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.CaptureView;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.core.render.RenderCapture;
import io.github.tomusin.voyager.core.render.Viewport;

/**
 * What a capture owes the window it was taken from.
 *
 * <p>A capture draws the scene a second time into a framebuffer of its own, which means the thread
 * ends up with that framebuffer current instead of the widget's. Nothing in the renderer notices -
 * it draws into whatever is current - so without a surface that reclaims its own target, the frame
 * after a capture is drawn into the capture's buffer and the widget quietly keeps showing the old
 * picture. That is the failure these tests are here for: the capture is the easy half, the window
 * surviving it is the half that breaks.</p>
 *
 * <p>Like the offscreen tests, these need a real OpenGL context and skip where there is none.</p>
 */
class EmbeddedRendererCaptureTest {

    private static final Path FIXTURE = Path.of("..", "core", "src", "main", "resources", "9.5",
            "CoffeeMaker.jt").toAbsolutePath().normalize();

    private static long window;

    @BeforeAll
    static void openAContextWithoutAWindow() throws Exception {
        assumeTrue(Files.isRegularFile(FIXTURE), "missing " + FIXTURE);
        GLFWErrorCallback.createPrint(System.err).set();
        assumeTrue(GLFW.glfwInit(), "no GLFW on this machine");
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        window = GLFW.glfwCreateWindow(64, 64, "voyager-capture-test", 0, 0);
        if (window == 0) {
            GLFW.glfwTerminate();
        }
        assumeTrue(window != 0, "no OpenGL context available here");
        GLFW.glfwMakeContextCurrent(window);
        GL.createCapabilities();
    }

    @AfterAll
    static void closeTheContext() throws Exception {
        if (window != 0) {
            GL.setCapabilities(null);
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
            window = 0;
        }
    }

    private static boolean haveContext() {
        return window != 0;
    }

    /**
     * Checks one channel of a captured pixel against the colour the renderer was told to clear with.
     * The driver rounds each channel to a byte, so one unit either way is allowed.
     *
     * <p>A {@link RenderCapture} packs its pixels {@code 0xAARRGGBB} - alpha 24, red 16, green 8,
     * blue 0 - which is not the order {@link RenderFrame#rgbaAt(int, int)} answers in, where red is
     * the top byte. The two helpers below keep that straight.</p>
     */
    private static void assertArgbChannelIs(int pixel, int shift, int want) {
        int got = (pixel >> shift) & 0xFF;
        assertTrue(Math.abs(want - got) <= 1,
                "channel at " + shift + " is " + got + ", wanted " + want + " in " + Integer.toHexString(pixel));
    }

    /** The same check for a pixel read straight out of a frame, which packs {@code 0xRRGGBBAA}. */
    private static void assertRgbaChannelIs(int pixel, int shift, int want) {
        int got = (pixel >> shift) & 0xFF;
        assertTrue(Math.abs(want - got) <= 1,
                "channel at " + shift + " is " + got + ", wanted " + want + " in " + Integer.toHexString(pixel));
    }

    @Test
    void aCaptureOfTheSceneAGuestHasNeverSeenStillArrives() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            renderer.setBackgroundColor(0.25f, 0.5f, 0.75f, 1.0f);
            RenderCapture capture = renderer.capture(48, 32);
            assertEquals(48, capture.width());
            assertEquals(32, capture.height());
            assertEquals(48 * 32, capture.argb().length);
            assertArgbChannelIs(capture.pixelAt(0, 0), 8, 0x80);
            assertArgbChannelIs(capture.pixelAt(0, 0), 24, 0xFF);
        }
    }

    @Test
    void aCaptureCarriesTheAlphaTheHostAskedFor() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 0.0f);
            RenderCapture capture = renderer.capture(32, 32);
            assertArgbChannelIs(capture.pixelAt(0, 0), 24, 0x00);
        }
    }

    /**
     * A host that borrows a see-through backdrop wants the part cut out of nothing, so that the file
     * it writes says for itself where the part is. A corner far from the geometry has to come back
     * with no alpha at all, while the geometry itself stays solid - a capture that cleared with
     * alpha 0 but painted the part with alpha 0 too would satisfy the first half and be useless.
     */
    @Test
    void aTransparentBackdropCutsThePartOutOfNothing() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            widget.resize(64, 64);
            renderer.draw();
            renderer.fitAll();
            renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 0.0f);
            RenderCapture capture = renderer.capture(64, 64);

            assertArgbChannelIs(capture.pixelAt(0, 0), 24, 0x00);

            int solid = 0;
            for (int pixel : capture.argb()) {
                if (((pixel >> 24) & 0xFF) > 0xF0) {
                    solid++;
                }
            }
            int total = capture.argb().length;
            assertTrue(solid > total / 50, "only " + solid + " of " + total + " pixels kept their part");
            assertTrue(solid < total * 19 / 20, "nothing was cut out: " + solid + " of " + total + " pixels are solid");
        }
    }

    /**
     * The regression this whole path hinges on: change the background after a capture, draw again,
     * and the new colour has to be in the widget's framebuffer. If the capture had left its own
     * framebuffer current, the second frame would go there and the widget would still hold the first.
     */
    @Test
    void theWindowStillShowsWhatIsDrawnAfterACapture() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget);
                RenderFrame frame = new RenderFrame()) {
            widget.resize(64, 64);

            renderer.setBackgroundColor(0.1f, 0.9f, 0.1f, 1.0f);
            renderer.draw();
            widget.readInto(frame);
            int green = frame.rgbaAt(0, 0);
            assertRgbaChannelIs(green, 16, 0xE6);

            renderer.capture(24, 24);

            renderer.setBackgroundColor(0.9f, 0.1f, 0.1f, 1.0f);
            renderer.draw();
            widget.readInto(frame);
            int red = frame.rgbaAt(0, 0);
            assertRgbaChannelIs(red, 24, 0xE6);
            assertRgbaChannelIs(red, 16, 0x1A);
            assertRgbaChannelIs(red, 0, 0xFF);
        }
    }

    /**
     * A capture is a picture of the part, not of the reading aids lying on top of it.
     *
     * <p>The gizmo has long been hidden for a capture; the ground grid was not, so a thumbnail exported
     * for a document carried the floor and, worst of all, the coloured axis bands - a red line that
     * begins and ends in mid-air once the surrounding floor is cropped away. Turning the grid off for
     * the capture and putting it back afterwards has to leave the window exactly as it was.</p>
     */
    @Test
    void aCaptureCarriesNoGroundGridEvenWhenTheWindowShowsOne() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            widget.resize(64, 64);
            renderer.draw();
            renderer.fitAll();
            renderer.setBackgroundColor(0.05f, 0.05f, 0.05f, 1.0f);

            renderer.setGroundGrid(true);
            RenderCapture mitRaster = renderer.capture(64, 64);
            assertTrue(renderer.groundGrid(), "the capture left the window's grid switched off");

            renderer.setGroundGrid(false);
            RenderCapture ohneRaster = renderer.capture(64, 64);

            assertArrayEquals(ohneRaster.argb(), mitRaster.argb(),
                    "the floor is in the picture the host asked for");
        }
    }

    @Test
    void repeatedCapturesOfDifferentSizesAllComeBack() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            renderer.setBackgroundColor(0.5f, 0.5f, 0.5f, 1.0f);
            for (int[] size : new int[][] {{16, 16}, {64, 48}, {16, 16}}) {
                RenderCapture capture = renderer.capture(size[0], size[1]);
                assertEquals(size[0] * size[1], capture.argb().length);
                assertArgbChannelIs(capture.pixelAt(0, 0), 8, 0x80);
            }
        }
    }

    /**
     * A fit has to measure the scene as it is now. Rescaling a file and fitting straight away, with no
     * draw in between, used to answer with the box from the last frame: the zoom stayed put while the
     * geometry grew around it, and the eye ended up inside the part looking at inner faces.
     */
    @Test
    void aFitAfterARescaleFramesTheSceneThatExistsNow() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            widget.resize(120, 90);
            renderer.draw();
            renderer.fitAll();
            float before = renderer.cameraPose().distance();
            assertTrue(before > 0.0f, "a fitted view has a distance");

            renderer.scene().setModelScale(1000.0f);
            renderer.fitAll();
            float after = renderer.cameraPose().distance();
            // The scene is a thousand times larger, so a fit that measured it has moved a thousand
            // times further out. A fit that measured the old box would leave this ratio at one.
            float ratio = after / before;
            assertTrue(ratio > 100.0f && ratio < 1000.0f * 10.0f,
                    "the fit moved by " + ratio + "x for a 1000x rescale");
        }
    }

    /**
     * A host exporting the front, left and isometric views of a part asks for each frame from a view it
     * owns, and whoever is orbiting the part in the window must not notice. The capture is drawn from a
     * camera of its own, so the window's pose, its viewport and the world-per-pixel a drag is measured
     * against all have to come back exactly as they were.
     */
    @Test
    void aCaptureFromACallersOwnViewLeavesTheWindowUntouched() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            widget.resize(64, 48);
            renderer.draw();
            renderer.fitAll();
            CameraPose windowPose = renderer.cameraPose();
            Viewport windowFrame = renderer.viewport();
            float perPixel = renderer.worldUnitsPerPixel();

            CaptureView fromTheFront = new CaptureView(
                    new CameraPose(0.0f, 0.0f, 0.0f, 10.0f * windowPose.distance(), 0.0f, 0.0f),
                    new Projection.Perspective(45.0f), FramingMode.MANUAL);
            RenderCapture capture = renderer.capture(24, 24, fromTheFront);
            assertEquals(24 * 24, capture.argb().length);

            assertEquals(windowPose, renderer.cameraPose());
            assertEquals(windowFrame, renderer.viewport());
            assertEquals(perPixel, renderer.worldUnitsPerPixel(), 1e-6f);
        }
    }

    /**
     * The view has to actually be used. A pose a long way from the part, drawn exactly as given, leaves
     * the part a handful of pixels wide; the same scene through the window's fitted camera fills a good
     * part of the frame. If the capture ignored the view and drew the window's camera instead, both
     * counts would come out the same.
     */
    @Test
    void aCaptureFromACallersOwnViewDrawsFromThatView() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            widget.resize(64, 64);
            renderer.draw();
            renderer.fitAll();
            // Only the part counts as solid, so the backdrop has to carry no alpha of its own.
            renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 0.0f);
            int throughTheWindow = solidPixels(renderer.capture(64, 64));

            CameraPose farAway = new CameraPose(0.0f, 0.0f, 0.0f,
                    40.0f * renderer.cameraPose().distance(), 0.0f, 0.0f);
            int fromTheCallersView = solidPixels(renderer.capture(64, 64,
                    new CaptureView(farAway, new Projection.Perspective(45.0f), FramingMode.MANUAL)));

            assertTrue(solidPixels(renderer.capture(64, 64)) > 64, "the window stopped drawing the part");
            assertTrue(fromTheCallersView < throughTheWindow / 20,
                    "a view forty times further out still filled " + fromTheCallersView + " of "
                            + throughTheWindow + " pixels");
        }
    }

    /**
     * A view asked for in automatic framing keeps its direction and hands the distance back, which is
     * what a thumbnail wants: a square capture of a part seen in a wide window is framed for the square
     * rather than letterboxed. The far pose of the test above therefore comes back filling the frame
     * once the framing mode is {@link FramingMode#AUTO}.
     */
    @Test
    void aCaptureInAutomaticFramingFitsTheFrameItIsCapturedInto() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            widget.resize(64, 64);
            renderer.draw();
            renderer.fitAll();
            renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 0.0f);
            int throughTheWindow = solidPixels(renderer.capture(64, 64));

            CameraPose farAway = new CameraPose(0.0f, 0.0f, 0.0f,
                    40.0f * renderer.cameraPose().distance(), 0.0f, 0.0f);
            int fitted = solidPixels(renderer.capture(64, 64,
                    new CaptureView(farAway, new Projection.Perspective(45.0f), FramingMode.AUTO)));

            assertTrue(fitted > throughTheWindow / 2,
                    "automatic framing left only " + fitted + " solid pixels of " + throughTheWindow);
        }
    }

    /**
     * A capture is anti-aliased exactly as much as the scene says it is - no more. The library used to
     * raise a capture above the scene's own count, which meant an exported picture could come out
     * smoother than the picture on screen and cost memory nobody asked for. The block fixture is used
     * here rather than the coffee maker because its silhouette is a handful of straight lines, so the
     * blend at an edge is unmistakable.
     */
    @Test
    void aCaptureUsesTheScenesOwnSampleCount() throws Exception {
        assumeTrue(haveContext());
        Path block = Path.of("..", "core", "src", "main", "resources", "example_block_jt10.3.jt")
                .toAbsolutePath().normalize();
        assumeTrue(Files.isRegularFile(block), "missing " + block);
        try (JtSnapshot snapshot = JtFile.open(block);
                OffscreenSurface widget = new OffscreenSurface(0);
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            widget.resize(128, 128);
            renderer.draw();
            renderer.fitAll();
            renderer.setBackgroundColor(0.0f, 0.0f, 0.0f, 0.0f);
            assumeTrue(OffscreenSurface.clampSamples(8) > 0, "this driver offers no multisampling");

            renderer.scene().setSampleCount(0);
            int turnedOff = blendedPixels(renderer.capture(128, 128));
            renderer.scene().setSampleCount(8);
            int askedForEight = blendedPixels(renderer.capture(128, 128));

            assertEquals(0, turnedOff,
                    "a scene with multisampling off still drew an anti-aliased capture");
            assertTrue(askedForEight > 0,
                    "a scene asking for 8x produced no blended edge pixels at all");
        }
    }

    /**
     * How many pixels of a capture are neither fully background nor fully geometry. Against a fully
     * transparent backdrop, only multisampling can produce such a pixel.
     */
    private static int blendedPixels(RenderCapture capture) {
        int blended = 0;
        for (int pixel : capture.argb()) {
            int alpha = (pixel >> 24) & 0xFF;
            if (alpha > 0x0F && alpha < 0xF0) {
                blended++;
            }
        }
        return blended;
    }

    /** How many pixels of a capture are opaque enough to be part of the geometry. */
    private static int solidPixels(RenderCapture capture) {
        int solid = 0;
        for (int pixel : capture.argb()) {
            if (((pixel >> 24) & 0xFF) > 0xF0) {
                solid++;
            }
        }
        return solid;
    }

    @Test
    void aCaptureNeedsAPositiveSize() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            assertThrows(IllegalArgumentException.class, () -> renderer.capture(0, 32));
            assertThrows(IllegalArgumentException.class, () -> renderer.capture(32, -1));
        }
    }

    @Test
    void aClosedRendererRefusesToCapture() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer renderer = new EmbeddedRenderer(RenderScene.fromSession(SceneSession.of(snapshot)),
                        widget)) {
            renderer.close();
            assertThrows(IllegalStateException.class, () -> renderer.capture(16, 16));
        }
    }
}
