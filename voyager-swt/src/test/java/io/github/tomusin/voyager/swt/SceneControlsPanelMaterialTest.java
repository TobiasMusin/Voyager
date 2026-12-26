package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.NodeShading;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.plmxml.MaterialLibrary;
import io.github.tomusin.voyager.core.plmxml.MaterialPresets;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Shell;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The Material button answers "what is this part made of", which the colour row alone cannot.
 *
 * <p>Choosing a material sets a colour <em>and</em> a reflection, and both have to land in the scene,
 * because a colour with no specular response still renders like painted cardboard. A library entry that
 * states no reflection has to clear whatever an earlier choice left behind: an old gloss on a matte
 * material is a lie a person cannot see coming.</p>
 *
 * <p>Everything here applies to the selection, so each test selects one element first — the same thing
 * a person does by clicking it in the tree.</p>
 */
class SceneControlsPanelMaterialTest {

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

    /** Runs the display until nothing is queued, which is how an announced change reaches the panel. */
    private void pump() {
        for (int round = 0; round < 20; round++) {
            while (display.readAndDispatch()) {
                // drain the queue
            }
        }
    }

    /** The Material button, found by the name it was given. */
    private static Button materialButton(SceneControlsPanel panel) {
        for (Control child : panel.getChildren()) {
            if (child instanceof Button button
                    && "Material".equals(SceneControlsPanel.nameOf(button))) {
                return button;
            }
        }
        throw new AssertionError("the controls offer no Material button");
    }

    /**
     * The window the Material button opens over the toolbar.
     *
     * <p>Found by what it holds rather than by position: it is the only window under the panel's shell
     * with a list in it. The settings panel holds combos and no list, so the two cannot be confused.</p>
     */
    private static Shell materialWindow(SceneControlsPanel panel) {
        for (Shell candidate : panel.getShell().getShells()) {
            if (findList(candidate) != null) {
                return candidate;
            }
        }
        throw new AssertionError("the Material button opened no window with a list in it");
    }

    /**
     * The list of names inside a window.
     *
     * <p>SWT's {@code List} is a widget rather than a composite, so it is looked for among a composite's
     * children instead of by narrowing the composite itself.</p>
     */
    private static org.eclipse.swt.widgets.List findList(Composite root) {
        for (Control child : root.getChildren()) {
            if (child instanceof org.eclipse.swt.widgets.List list) {
                return list;
            }
            if (child instanceof Composite composite) {
                org.eclipse.swt.widgets.List found = findList(composite);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /**
     * Opens the panel the way a person does: press the button.
     *
     * <p>A real click lights the toggle before its listener runs, and the listener reads the face to
     * decide whether the panel should open or shut, so the test has to light it first too.</p>
     */
    private Shell openMaterialWindow(SceneControlsPanel panel) {
        Button button = materialButton(panel);
        button.setSelection(true);
        button.notifyListeners(SWT.Selection, new Event());
        pump();
        return materialWindow(panel);
    }

    /** Picks a row by name, which is how a material is recognised. */
    private void chooseRow(Shell window, String name) {
        org.eclipse.swt.widgets.List rows = findList(window);
        int index = rows.indexOf(name);
        assertTrue(index >= 0, "the panel does not offer " + name + ": " + rows.getItems());
        rows.select(index);
        rows.notifyListeners(SWT.Selection, new Event());
        pump();
    }

    /** Selects one element, because a material has to be applied to something. */
    private static RenderSceneNode selectOne(RenderScene scene) {
        List<RenderSceneNode> nodes = scene.nodes();
        for (RenderSceneNode node : nodes) {
            if (!node.children().isEmpty()) {
                RenderSceneNode child = node.children().get(0);
                scene.select(child);
                return child;
            }
        }
        RenderSceneNode only = nodes.get(0);
        scene.select(only);
        return only;
    }

    /** Without a library the button still works, because a viewer with no material files is normal. */
    @Test
    void withNoLibraryTheButtonOffersTheBuiltInPresets() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();
            assertNull(panel.materialLibrary(), "a fresh panel should have no library");

            List<String> names = List.of(findList(openMaterialWindow(panel)).getItems());
            assertEquals(MaterialPresets.entries().stream().map(MaterialLibrary.Entry::name)
                    .toList(), names, "the panel should offer exactly the built-in presets");
        }
    }

    /** A choice colours the part and gives it a reflection, in one go. */
    @Test
    void choosingAMaterialSetsColourAndReflection() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RenderSceneNode node = selectOne(scene);
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            chooseRow(openMaterialWindow(panel), "Rubber");

            NodeMaterial colour = scene.materialFor(node);
            assertFalse(colour.equals(node.material()), "the colour still says what the file said");
            assertTrue(colour.red() < 0.3f, "Rubber should be a near-black grey, not " + colour);

            NodeShading shading = scene.shadingFor(node);
            assertNotNull(shading, "the material set no reflection at all");
            assertTrue(shading.shininess() > 1f,
                    "Rubber should have some sheen, got " + shading.shininess());
            assertEquals(1, scene.shadingOverrideCount());
            assertEquals(1, scene.materialOverrideCount());
        }
    }

    /** A material that states no reflection must not leave an earlier gloss in place. */
    @Test
    void aMaterialWithoutReflectionClearsAnEarlierOne() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RenderSceneNode node = selectOne(scene);
            scene.setShading(node, new NodeShading(0.1f, 0.1f, 0.1f, 0.9f, 0.9f, 0.9f, 0f, 0f, 0f, 90f));
            assertEquals(1, scene.shadingOverrideCount());

            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();
            panel.setMaterialLibrary(new MaterialLibrary(null, List.of(
                    new MaterialLibrary.Entry("m1", "Ohne Reflexion",
                            new NodeMaterial(0.2f, 0.6f, 0.3f, 1f), null, ""))));

            chooseRow(openMaterialWindow(panel), "Ohne Reflexion");

            assertEquals(0, scene.shadingOverrideCount(),
                    "the old specular response survived the new material");
            assertEquals(node.shading(), scene.shadingFor(node),
                    "the scene still answers with the override rather than with the file");
            assertEquals(0.6f, scene.materialFor(node).green(), 0.001f,
                    "the colour should still have been set");
        }
    }

    /** A library the host supplies replaces the built-in names. */
    @Test
    void aLibraryFromTheHostReplacesThePresets(@TempDir Path folder) throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            Files.writeString(folder.resolve("MaterialDescription.plmxml"), """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <PLMXML>
                      <Material id="m1" name="Holz" diffuse="0.60 0.40 0.20" shininess="0.3"
                          ambient="0.2 0.15 0.1" emissive="0 0 0" specular="0.3 0.3 0.3"/>
                    </PLMXML>
                    """);
            RenderScene scene = openFixture();
            RenderSceneNode node = selectOne(scene);
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            panel.setMaterialLibrary(MaterialLibrary.openDirectory(folder));
            Shell window = openMaterialWindow(panel);
            assertEquals(List.of("Holz"), List.of(findList(window).getItems()),
                    "the library's names did not reach the panel");

            chooseRow(window, "Holz");
            NodeMaterial colour = scene.materialFor(node);
            assertEquals(0.6f, colour.red(), 0.001f);
            assertEquals(0.2f, colour.blue(), 0.001f);
            assertTrue(scene.shadingFor(node).shininess() > 1f,
                    "a shininess of 0.3 should have become a usable exponent");
        }
    }

    /** "Let the file's own material show" undoes both overrides, not just the colour. */
    @Test
    void lettingTheFilesOwnMaterialShowClearsBothOverrides() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RenderSceneNode node = selectOne(scene);
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            Shell window = openMaterialWindow(panel);
            chooseRow(window, "Metal");
            assertNotNull(scene.shadingFor(node));
            assertEquals(1, scene.materialOverrideCount());

            for (Control child : window.getChildren()) {
                if (child instanceof Button button
                        && "Let the file's own material show".equals(button.getText())) {
                    button.notifyListeners(SWT.Selection, new Event());
                }
            }
            pump();

            assertEquals(node.material(), scene.materialFor(node), "the colour override survived");
            assertEquals(node.shading(), scene.shadingFor(node), "the reflection override survived");
            assertEquals(0, scene.materialOverrideCount());
            assertEquals(0, scene.shadingOverrideCount());
        }
    }

    /** Pressing the button again shuts the panel and takes the lit face off it. */
    @Test
    void pressingTheButtonAgainShutsThePanel() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            selectOne(scene);
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();

            Shell window = openMaterialWindow(panel);
            assertTrue(window.getVisible(), "the panel did not open");
            assertTrue(materialButton(panel).getSelection(), "the button's face is not lit while open");

            // A second click goes the other way over the face before the listener runs, and the
            // listener reads the face to decide which way the panel should move.
            Button button = materialButton(panel);
            button.setSelection(false);
            button.notifyListeners(SWT.Selection, new Event());
            pump();

            assertFalse(window.getVisible(), "the panel stayed open");
            assertFalse(materialButton(panel).getSelection(), "the button stayed lit");
        }
    }

    /**
     * The Material button's picture is the same size as the colour buttons' pictures.
     *
     * <p>The panel sizes a button by the picture it is handed, so equal pictures are what makes the row
     * line up. The faces themselves come out a few pixels apart because SWT insets a toggle differently
     * to a push button, which is why the pictures, not the widgets, are what is compared.</p>
     */
    @Test
    void theMaterialButtonIsTheSameSizeAsTheColourButtons() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();
            pump();

            Button material = materialButton(panel);
            Point size = material.getSize();
            assertTrue(size.x > 0 && size.y > 0, "the Material button was never sized");
            int picture = material.getImage().getBounds().width;
            List<Button> group = List.of(buttonNamed(panel, "Colour"),
                    buttonNamed(panel, "Clear"), buttonNamed(panel, "Subtree"));
            for (Button other : group) {
                String name = SceneControlsPanel.nameOf(other);
                assertEquals(size.y, other.getSize().y,
                        name + " is not the height of the Material button");
                assertEquals(picture, other.getImage().getBounds().width,
                        name + "'s picture is not the width of the Material button's");
            }
        }
    }

    /**
     * The Colour button's drop takes on the colour that was just set.
     *
     * <p>The colour arrives through the scene's change announcement rather than from the code that set
     * it, because a host calling {@link RenderScene#setMaterial} has to light the button too. So the test
     * sets a colour the way the colour dialog does and checks the button's picture afterwards.</p>
     */
    @Test
    void theColourButtonShowsTheColourThatWasJustSet() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = openFixture();
            RenderSceneNode node = selectOne(scene);
            SceneControlsPanel panel = new SceneControlsPanel(shell, scene);
            shell.open();
            pump();

            Button colour = buttonNamed(panel, "Colour");
            Image before = colour.getImage();

            scene.setMaterial(node, new NodeMaterial(0.9f, 0.15f, 0.2f, 1f));
            pump();

            assertNotSame(before, colour.getImage(),
                    "the button kept the picture it had before the colour changed");
            RGB farbe = new RGB(230, 38, 51);
            assertTrue(paintedIn(colour.getImage().getImageData(), farbe) > 0,
                    "the Colour button shows no " + farbe);

            for (Control child : panel.getChildren()) {
                if (child instanceof Button button
                        && "Clear".equals(SceneControlsPanel.nameOf(button))) {
                    button.notifyListeners(SWT.Selection, new Event());
                }
            }
            pump();

            assertEquals(0, paintedIn(colour.getImage().getImageData(), farbe),
                    "the colour survived clear");
        }
    }

    /** How many pixels of the picture are the colour, ignoring the outline's ink. */
    private static int paintedIn(ImageData data, RGB farbe) {
        int getroffen = 0;
        for (int y = 0; y < data.height; y++) {
            for (int x = 0; x < data.width; x++) {
                RGB pixel = data.palette.getRGB(data.getPixel(x, y));
                if (Math.abs(pixel.red - farbe.red) <= 2 && Math.abs(pixel.green - farbe.green) <= 2
                        && Math.abs(pixel.blue - farbe.blue) <= 2) {
                    getroffen++;
                }
            }
        }
        return getroffen;
    }

    /** A control by the name it was given. */
    private static Button buttonNamed(SceneControlsPanel panel, String name) {
        for (Control child : panel.getChildren()) {
            if (child instanceof Button button && name.equals(SceneControlsPanel.nameOf(button))) {
                return button;
            }
        }
        throw new IllegalStateException("the controls offer no " + name + " button");
    }
}
