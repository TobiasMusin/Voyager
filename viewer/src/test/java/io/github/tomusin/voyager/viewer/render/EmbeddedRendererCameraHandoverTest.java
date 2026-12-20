package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import io.github.tomusin.voyager.core.render.RendererHandle;

/**
 * The handover between a host that owns its camera as an eye, a target and an up vector, and a camera
 * that stores a pivot, a distance and two turntable angles.
 *
 * <p>Hosts in this notation do not set a camera directly. They read the current one, combine it with a
 * preset direction, and write the result back, because a preset says which way to look and nothing about
 * how far away to sit. That read-modify-write is only safe if the two halves agree on what the offset
 * means. A host multiplies the offset it was handed by the length of its preset direction, so if the
 * writer takes the distance from that offset, every pass scales the distance by the preset's length: a
 * preset direction of length 15.59 walked the eye from 4911 units out to 76 556 and then to 1 193 386 in
 * three loads, which is a part that shrinks to a dot rather than a camera that moves. The writer has to
 * read the incoming offset as a direction only and take the distance from the camera it is being asked to
 * move.</p>
 *
 * <p>The arithmetic below is the host's, restated against {@link RendererHandle} so the contract is
 * pinned where Voyager can run it. It is deliberately in scene space with no axis mapping: the hazard is
 * in the lengths, not in which axis points up.</p>
 *
 * <p>Like the fit and capture tests, these need a real OpenGL context and skip where there is none.</p>
 */
class EmbeddedRendererCameraHandoverTest {

    private static final Path FIXTURE = Path.of("..", "core", "src", "main", "resources", "9.5",
            "CoffeeMaker.jt").toAbsolutePath().normalize();

    /** A preset view direction, as a host stores it: a direction whose length is a rounding artefact. */
    private static final double[] DRIVE_LOOK = {7.794229, 11.691343, -6.7500005};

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
        window = GLFW.glfwCreateWindow(64, 64, "voyager-handover-test", 0, 0);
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
     * What the host is told: the eye, and the offset from that eye to the point looked at, whose length
     * is the camera's distance. A host rebuilds the pivot as {@code pos + lookAt}, so an offset that is
     * only a direction would put the pivot one unit from the eye.
     */
    private static void getCameraPosition(RendererHandle handle, double[] pos, double[] lookAt) {
        CameraPose pose = handle.cameraPose();
        pos[0] = pose.eyeX();
        pos[1] = pose.eyeY();
        pos[2] = pose.eyeZ();
        lookAt[0] = pose.viewDirectionX() * pose.distance();
        lookAt[1] = pose.viewDirectionY() * pose.distance();
        lookAt[2] = pose.viewDirectionZ() * pose.distance();
    }

    /**
     * What the host asks for. The eye it names is ignored: the host rebuilt it from a pivot and a
     * direction it read a moment ago, and trusting it would let a preset's arbitrary length decide where
     * the camera sits. The offset is a direction only, for the same reason. The camera keeps its own pivot
     * and its own distance and changes which way it looks.
     */
    private static void setCameraPosition(RendererHandle handle, double[] eye, double[] lookAt) {
        CameraPose held = handle.cameraPose();
        double length = length(lookAt);
        double dx;
        double dy;
        double dz;
        if (length < 1e-9) {
            // No direction at all, so keep looking the way we were.
            dx = held.viewDirectionX();
            dy = held.viewDirectionY();
            dz = held.viewDirectionZ();
        } else {
            dx = lookAt[0] / length;
            dy = lookAt[1] / length;
            dz = lookAt[2] / length;
        }
        double distance = held.distance();
        double eyeX = held.pivotX() - dx * distance;
        double eyeY = held.pivotY() - dy * distance;
        double eyeZ = held.pivotZ() - dz * distance;
        handle.setCamera(CameraPose.ofEyeAtUp((float) eyeX, (float) eyeY, (float) eyeZ,
                held.pivotX(), held.pivotY(), held.pivotZ()), handle.projection());
    }

    /** The host's read-modify-write, restated line for line from its preset code. */
    private static void applyPreset(RendererHandle handle, double[] look) {
        double[] pos = new double[3];
        double[] previousLook = new double[3];
        getCameraPosition(handle, pos, previousLook);

        double[] pivot = {pos[0] + previousLook[0], pos[1] + previousLook[1], pos[2] + previousLook[2]};
        double[] newLook = {look[0] * length(previousLook), look[1] * length(previousLook),
                look[2] * length(previousLook)};
        double[] newPos = {pivot[0] - newLook[0], pivot[1] - newLook[1], pivot[2] - newLook[2]};

        setCameraPosition(handle, newPos, newLook);
        // The pivot the host rebuilt has to be the pivot the camera still has, or the part would slide
        // off the canvas even with the distance right.
        CameraPose pose = handle.cameraPose();
        assertEquals(pivot[0], pose.pivotX(), Math.abs(pivot[0]) * 1e-3f + 1e-3f,
                "the handover moved the pivot the host rebuilt");
        assertEquals(pivot[1], pose.pivotY(), Math.abs(pivot[1]) * 1e-3f + 1e-3f,
                "the handover moved the pivot the host rebuilt");
        assertEquals(pivot[2], pose.pivotZ(), Math.abs(pivot[2]) * 1e-3f + 1e-3f,
                "the handover moved the pivot the host rebuilt");
    }

    private static double length(double[] v) {
        return Math.sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]);
    }

    /**
     * Applying a preset is a change of direction, not a change of place, and it has to survive being
     * applied again. A host re-applies its opening view on every load, so a distance that grows once grows
     * on every pass afterwards and nothing about the scene can bring it back.
     */
    @Test
    void applyingAPresetTurnsTheCameraWithoutMovingItFurtherAway() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer handle = new EmbeddedRenderer(
                        RenderScene.fromSession(SceneSession.of(snapshot)), widget)) {
            widget.resize(120, 90);
            handle.draw();
            handle.fitAll();

            double distance = handle.cameraPose().distance();
            assertTrue(distance > 0.0, "a fitted camera has a distance");

            for (int pass = 0; pass < 3; pass++) {
                applyPreset(handle, DRIVE_LOOK);
                assertEquals(distance, handle.cameraPose().distance(), distance * 1e-3,
                        "pass " + pass + " of the preset moved the camera out to "
                                + handle.cameraPose().distance());
            }

            // The preset still did its job: the camera looks along the preset's direction, whatever
            // length that direction happened to be stored at.
            CameraPose pose = handle.cameraPose();
            double wanted = length(DRIVE_LOOK);
            assertEquals(DRIVE_LOOK[0] / wanted, pose.viewDirectionX(), 1e-4, "the preset did not turn the view");
            assertEquals(DRIVE_LOOK[1] / wanted, pose.viewDirectionY(), 1e-4, "the preset did not turn the view");
            assertEquals(DRIVE_LOOK[2] / wanted, pose.viewDirectionZ(), 1e-4, "the preset did not turn the view");
        }
    }

    /**
     * Reading the camera and writing back exactly what was read has to be a no-op. A host does this in
     * one breath while opening a file, and again across a restart with only numbers in between, so a
     * round trip that moved the camera would make the second pass a different view from the first.
     */
    @Test
    void readingTheCameraAndWritingBackWhatWasReadLeavesItExactlyWhereItWas() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer handle = new EmbeddedRenderer(
                        RenderScene.fromSession(SceneSession.of(snapshot)), widget)) {
            widget.resize(120, 90);
            handle.draw();
            handle.fitAll();
            applyPreset(handle, DRIVE_LOOK);

            CameraPose before = handle.cameraPose();
            double[] writtenPos = new double[3];
            double[] writtenLook = new double[3];
            getCameraPosition(handle, writtenPos, writtenLook);
            setCameraPosition(handle, writtenPos, writtenLook);

            CameraPose after = handle.cameraPose();
            assertEquals(before.distance(), after.distance(), before.distance() * 1e-3,
                    "reading the camera and writing it back changed how far out it sat");
            assertEquals(before.rotationX(), after.rotationX(), 1e-3f,
                    "reading the camera and writing it back changed the pitch");
            assertEquals(before.rotationY(), after.rotationY(), 1e-3f,
                    "reading the camera and writing it back changed the yaw");
            assertEquals(before.pivotX(), after.pivotX(), Math.abs(before.pivotX()) * 1e-3 + 1e-3,
                    "reading the camera and writing it back slid the pivot");
            assertEquals(before.pivotY(), after.pivotY(), Math.abs(before.pivotY()) * 1e-3 + 1e-3,
                    "reading the camera and writing it back slid the pivot");
            assertEquals(before.pivotZ(), after.pivotZ(), Math.abs(before.pivotZ()) * 1e-3 + 1e-3,
                    "reading the camera and writing it back slid the pivot");
        }
    }

    /**
     * What a saved view is worth when it is read into a camera that has already fitted the scene: the
     * direction it names, at the distance the camera already holds. The length in the file is a record of
     * where an older camera sat, and obeying it here would park the new one wherever the old one happened
     * to be however big the scene in front of it is.
     */
    @Test
    void aSavedViewComesBackFacingTheWayItWasSavedAtAtTheDistanceTheCameraAlreadyHolds() throws Exception {
        assumeTrue(haveContext());
        try (JtSnapshot snapshot = JtFile.open(FIXTURE);
                OffscreenSurface widget = new OffscreenSurface();
                EmbeddedRenderer handle = new EmbeddedRenderer(
                        RenderScene.fromSession(SceneSession.of(snapshot)), widget)) {
            widget.resize(120, 90);
            handle.draw();
            handle.fitAll();
            applyPreset(handle, DRIVE_LOOK);

            double[] writtenPos = new double[3];
            double[] writtenLook = new double[3];
            getCameraPosition(handle, writtenPos, writtenLook);
            // The view on file was taken with the camera four times further out than it sits now.
            for (int i = 0; i < 3; i++) {
                writtenLook[i] *= 4.0;
            }

            // The file is read in a fresh session, so the camera starts from the default pose; the only
            // thing carried over is what was written.
            handle.resetView();
            double held = handle.cameraPose().distance();
            setCameraPosition(handle, writtenPos, writtenLook);

            CameraPose pose = handle.cameraPose();
            assertEquals(held, pose.distance(), held * 1e-3,
                    "the camera took its distance from the saved view instead of from itself");
            assertEquals(DRIVE_LOOK[0] / length(DRIVE_LOOK), pose.viewDirectionX(), 1e-4,
                    "the saved view came back facing somewhere else");
            assertEquals(DRIVE_LOOK[1] / length(DRIVE_LOOK), pose.viewDirectionY(), 1e-4,
                    "the saved view came back facing somewhere else");
            assertEquals(DRIVE_LOOK[2] / length(DRIVE_LOOK), pose.viewDirectionZ(), 1e-4,
                    "the saved view came back facing somewhere else");
        }
    }
}
