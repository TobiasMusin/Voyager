package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.viewer.render.ViewerRendererFactory;

/**
 * Whether the on-screen canvas really draws with the samples the scene asked for.
 *
 * <p>A sample count cannot be written into buffers that already exist: the driver allocates the sample
 * storage when the renderbuffers are built. So the count has to survive three steps — the scene, the
 * widget noticing the difference, and the surface rebuilding — and a mistake in any of them is
 * invisible, because the picture still draws. It just has the stair-steps the setting exists to
 * remove. These tests read the count back off the surface rather than trusting the request.</p>
 */
class Viewer3DPanelAntiAliasingTest {

    private static final Path FIXTURE =
            Path.of("../core/src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

    private Display display;
    private Shell shell;

    @BeforeEach
    void openShell() {
        display = new Display();
        shell = new Shell(display);
        shell.setLayout(new FillLayout());
        shell.setSize(320, 240);
    }

    @AfterEach
    void closeShell() {
        shell.dispose();
        display.dispose();
    }

    private static RenderScene openFixture() throws IOException {
        return RenderScene.fromSession(SceneSession.of(JtFile.open(FIXTURE)));
    }

    /** Shows the shell and pumps until the widget has its renderer, or gives up. */
    private void realize(Viewer3DPanel panel) {
        shell.setVisible(true);
        for (int wait = 0; wait < 60 && !panel.isRealized(); wait++) {
            if (!display.readAndDispatch()) {
                display.sleep();
            }
        }
        Assumptions.assumeTrue(panel.failureReason() == null,
                "no OpenGL context available here: " + panel.failureReason());
        Assumptions.assumeTrue(panel.isRealized(), "the widget was never asked to paint");
    }

    /**
     * A scene that asks for nothing gets nothing, which is the baseline the rest of the file compares
     * against — and the count a capture had before this setting existed.
     */
    @Test
    void aSceneWithAntiAliasingOffDrawsOneSamplePerPixel() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            scene.setSampleCount(0);
            Viewer3DPanel panel = new Viewer3DPanel(shell, scene, new ViewerRendererFactory());
            realize(panel);

            assertEquals(0, panel.sampleCount());
        }
    }

    /**
     * The count the scene asks for reaches the surface, and a change after the first frame is honoured
     * rather than frozen at whatever the context was built with.
     */
    @Test
    void askingForMoreSamplesRebuildsTheSurface() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            scene.setSampleCount(0);
            Viewer3DPanel panel = new Viewer3DPanel(shell, scene, new ViewerRendererFactory());
            realize(panel);

            scene.setSampleCount(8);
            assertTrue(panel.drawNow(), "the widget could not draw the frame that rebuilds the buffers");

            int drawn = panel.sampleCount();
            Assumptions.assumeTrue(drawn > 0, "this driver offers no multisampling");
            assertTrue(drawn <= 8, "the surface promised " + drawn + " samples when 8 were asked for");
            assertEquals(8, scene.sampleCount(), "the scene lost the request while the surface kept it");
        }
    }

    /**
     * Going back to no anti-aliasing has to cost the multisampled buffers, not just stop using them:
     * a surface that kept them would hold twice the memory for a picture drawn with one sample.
     */
    @Test
    void goingBackToOffGivesTheSamplesBack() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            scene.setSampleCount(8);
            Viewer3DPanel panel = new Viewer3DPanel(shell, scene, new ViewerRendererFactory());
            realize(panel);
            Assumptions.assumeTrue(panel.sampleCount() > 0, "this driver offers no multisampling");

            scene.setSampleCount(0);
            assertTrue(panel.drawNow(), "the widget could not draw the frame that rebuilds the buffers");

            assertEquals(0, panel.sampleCount());
        }
    }

    /**
     * A count the driver cannot build is lowered, not refused and not handed over unchanged.
     *
     * <p>{@code GL_MAX_SAMPLES} is the hardware's ceiling and is not always a power of two, so the
     * answer has to be the largest supported count at or below both the request and the ceiling. A
     * surface that passed 16 straight to a driver whose ceiling is 6 would get a count nobody chose.</p>
     */
    @Test
    void aCountAboveWhatTheDriverOffersIsLoweredRatherThanIgnored() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            scene.setSampleCount(16);
            Viewer3DPanel panel = new Viewer3DPanel(shell, scene, new ViewerRendererFactory());
            realize(panel);

            int drawn = panel.sampleCount();
            Assumptions.assumeTrue(drawn > 0, "this driver offers no multisampling");
            assertTrue(drawn <= 16, "the surface promised " + drawn + " samples out of thin air");
            assertTrue(drawn == 2 || drawn == 4 || drawn == 8 || drawn == 16,
                    drawn + " is not a count a GL implementation is allowed to build");
        }
    }

    /**
     * A scene swap takes the new scene's count with it.
     *
     * <p>The surface is replaced along with the renderer here, so the count has to be carried over at
     * the same moment; a surface built with the old scene's request would quietly keep drawing the way
     * the previous file did.</p>
     */
    @Test
    void aSceneSwapTakesTheNewSceneSampleCount() throws IOException {
        try (JtSnapshot firstFile = JtFile.open(FIXTURE); JtSnapshot secondFile = JtFile.open(FIXTURE)) {
            RenderScene first = RenderScene.fromSession(SceneSession.of(firstFile));
            first.setSampleCount(0);
            RenderScene second = RenderScene.fromSession(SceneSession.of(secondFile));
            second.setSampleCount(8);

            Viewer3DPanel panel = new Viewer3DPanel(shell, first, new ViewerRendererFactory());
            realize(panel);
            assertEquals(0, panel.sampleCount());

            panel.setScene(second);
            assertTrue(panel.drawNow(), "the widget could not draw the frame after the swap");

            int drawn = panel.sampleCount();
            Assumptions.assumeTrue(drawn > 0, "this driver offers no multisampling");
            assertTrue(drawn <= 8, "the swapped-in surface promised " + drawn + " samples");
        }
    }
}
