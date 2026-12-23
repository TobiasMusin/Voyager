package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Slider;
import org.eclipse.swt.widgets.Text;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.render.Projection;

/**
 * The projection and field-of-view settings in the controls.
 *
 * <p>Both belong to the 3D widget rather than to the scene, and neither can be expressed as a value the
 * panel hands over: a projection switch has to be sized from the projection in force or the part jumps in
 * size, and an angle has to be answered by the camera that knows the eye distance. So the panel asks and
 * reads back, and both directions are pinned here.</p>
 */
class SceneControlsPanelProjectionTest {

    private static final Path FIXTURE =
            Path.of("../core/src/main/resources/9.5/CoffeeMaker.jt").toAbsolutePath().normalize();

    private Display display;
    private Shell shell;

    @BeforeEach
    void openShell() {
        display = new Display();
        shell = new Shell(display);
        shell.setLayout(new FillLayout());
        shell.setSize(600, 400);
    }

    @AfterEach
    void closeShell() {
        shell.dispose();
        display.dispose();
    }

    private static RenderScene openFixture() throws IOException {
        return RenderScene.fromSession(SceneSession.of(JtFile.open(FIXTURE)));
    }

    /**
     * The projection setting starts at perspective, and asking for the other one reaches the view.
     *
     * <p>The panel does not hand over a projection of its own â€” the new one has to be sized from the one
     * in force â€” so what the view must receive is the request to flip, not a value.</p>
     */
    @Test
    void theProjectionSettingStartsAtPerspectiveAndAsksTheViewToFlip() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            List<Integer> flips = new ArrayList<>();
            panel.setProjectionToggle(() -> flips.add(flips.size()));
            shell.open();

            Combo projection = projectionCombo(panel);
            assertEquals(0, projection.getSelectionIndex(), "the view did not start perspective");

            projection.select(1);
            projection.notifyListeners(SWT.Selection, new Event());
            assertEquals(List.of(0), flips, "asking for an orthographic view did not reach the view");
        }
    }

    /**
     * A view that is orthographic shows that, and the panel does not then ask it to flip again.
     *
     * <p>A saved view can restore an orthographic projection, and a combo left reading "Perspective"
     * contradicts the picture. Reading the truth back must not count as a request to change it: the panel
     * would otherwise flip the view straight back.</p>
     */
    @Test
    void aViewThatIsOrthographicIsShownWithoutAskingForAFlip() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            List<Integer> flips = new ArrayList<>();
            panel.setProjectionToggle(() -> flips.add(flips.size()));
            panel.setProjectionRead(() -> new Projection.Orthographic(40.0f));
            shell.open();

            assertEquals(1, projectionCombo(panel).getSelectionIndex(),
                    "an orthographic view is not shown as orthographic");
            assertEquals(List.of(), flips, "reading the projection asked the view to flip");
            assertTrue(panel.projectionSelected() instanceof Projection.Orthographic,
                    "the panel lost the projection it was shown");
        }
    }

    /**
     * The angle starts at the default and a new one reaches the view.
     *
     * <p>The angle is the other half of the projection question: it is what makes a perspective view read
     * as a wide-angle photograph or as a telephoto one, and it has to travel to the camera that knows the
     * eye distance, because keeping the part the same size is a property of that camera.</p>
     */
    @Test
    void theAngleStartsAtTheDefaultAndANewOneReachesTheView() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            List<Float> heard = new ArrayList<>();
            panel.setFieldOfViewSink(degrees -> heard.add((float) degrees));
            shell.open();

            assertEquals(Projection.DEFAULT_FIELD_OF_VIEW_DEGREES, panel.fieldOfViewDegrees(),
                    "the angle did not start at the default");

            Text degrees = fieldOfViewField(panel);
            degrees.setText("70");
            degrees.notifyListeners(SWT.FocusOut, new Event());
            assertEquals(List.of(70.0f), heard, "a typed angle did not reach the view");
        }
    }

    /**
     * An angle the view is using is shown without being sent back, and an unparseable field is put right.
     *
     * <p>The view answers for the angle under either projection, so the panel has to be able to read it
     * rather than only write it. A field left holding text the view never accepted would leave the two
     * telling different stories.</p>
     */
    @Test
    void anAngleTheViewIsUsingIsShownAndGarbageInTheFieldIsRepaired() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            List<Float> heard = new ArrayList<>();
            panel.setFieldOfViewSink(degrees -> heard.add((float) degrees));
            panel.setFieldOfViewRead(() -> 85.0);
            shell.open();

            assertEquals(85.0f, panel.fieldOfViewDegrees(), "the angle in use by the view is not shown");
            assertEquals(List.of(), heard, "reading the angle sent it back into the view");

            Text degrees = fieldOfViewField(panel);
            degrees.setText("wide");
            degrees.notifyListeners(SWT.FocusOut, new Event());
            assertEquals(List.of(), heard, "text that is not a number reached the view");
            assertEquals("85", degrees.getText(), "the field kept a value the view never accepted");
        }
    }

    /**
     * An angle outside the range the viewer accepts is pulled back to the nearest end.
     *
     * <p>The limits are about usability rather than computability, and a field that takes any number has
     * to answer for someone typing 300. Sending it unchanged would only earn an exception from the
     * camera.</p>
     */
    @Test
    void anAnglePastTheEndOfTheRangeIsClampedToIt() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            List<Float> heard = new ArrayList<>();
            panel.setFieldOfViewSink(degrees -> heard.add((float) degrees));
            shell.open();

            Text degrees = fieldOfViewField(panel);
            degrees.setText("300");
            degrees.notifyListeners(SWT.FocusOut, new Event());
            assertEquals(List.of(Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES), heard,
                    "an angle past the limit reached the view unchanged");
            assertEquals(Integer.toString(Math.round(Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES)),
                    degrees.getText(), "the field still shows the angle that was refused");
        }
    }

    /**
     * The angle track spans exactly the angles the viewer accepts.
     *
     * <p>A track that ran wider than the camera would let a drag produce a value that has to be clamped
     * on the way in, and the handle would then stop moving before it reached the end of the track.</p>
     */
    @Test
    void theAngleTrackSpansTheAnglesTheViewerAccepts() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            Slider track = fieldOfViewSlider(panel);
            assertEquals((int) Projection.MINIMUM_FIELD_OF_VIEW_DEGREES, track.getMinimum(),
                    "the track starts somewhere the camera would refuse");
            assertEquals((int) Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES, track.getMaximum(),
                    "the track ends somewhere the camera would refuse");
        }
    }

    /** The projection combo, inside the settings popup, found by the choices it offers. */
    private static Combo projectionCombo(SceneControlsPanel panel) {
        for (Shell child : panel.getShell().getShells()) {
            for (Control control : child.getChildren()) {
                if (control instanceof Combo combo && List.of(combo.getItems())
                        .containsAll(List.of("Perspective", "Orthographic"))) {
                    return combo;
                }
            }
        }
        throw new IllegalStateException("the settings popup offers no projection combo");
    }

    /** The field the angle is typed into, found by its neighbour the angle track. */
    private static Text fieldOfViewField(SceneControlsPanel panel) {
        for (Control control : fieldOfViewPopup(panel).getChildren()) {
            if (control instanceof Text field) {
                return field;
            }
        }
        throw new IllegalStateException("the settings popup offers no field for the angle");
    }

    /** The track that sets the angle. */
    private static Slider fieldOfViewSlider(SceneControlsPanel panel) {
        for (Control control : fieldOfViewPopup(panel).getChildren()) {
            if (control instanceof Slider track && track.getMaximum()
                    == (int) Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES) {
                return track;
            }
        }
        throw new IllegalStateException("the settings popup offers no track for the angle");
    }

    /** The popup that holds the angle controls â€” the settings popup, the only one with a slider this wide. */
    private static Shell fieldOfViewPopup(SceneControlsPanel panel) {
        for (Shell child : panel.getShell().getShells()) {
            for (Control control : child.getChildren()) {
                if (control instanceof Slider track
                        && track.getMaximum() == (int) Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES) {
                    return child;
                }
            }
        }
        throw new IllegalStateException("the settings popup offers no track for the angle");
    }
}
