package io.github.tomusin.voyager.swt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.swt.SWT;
import org.eclipse.swt.accessibility.AccessibleListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.layout.RowData;
import org.eclipse.swt.layout.RowLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.ColorDialog;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Slider;

import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.Units;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.render.AntiAliasing;
import io.github.tomusin.voyager.swt.ViewerIcons.Glyph;

/**
 * The controls that act on the selection, as a widget of their own.
 *
 * <p>This is the third part of a Voyager view, alongside {@link SceneGraphPanel} (the scene tree) and
 * {@link Viewer3DPanel} (the render canvas). It used to live under the tree, which meant every button
 * and slider was height the tree did not get, and a host that wanted the controls somewhere else had
 * to tear the tree panel apart to get them. Here the three parts are separate composites over one
 * {@link RenderScene}, and a host is free to place each where it wants — {@link VoyagerView} floats
 * this one on top of the render canvas, which is where the controls are useful.</p>
 *
 * <h2>Rows, not columns</h2>
 *
 * <p>The controls flow left to right and wrap into as many rows as the width allows. A single long row
 * would ask for more width than a floated panel owns, and a fixed number of columns makes every
 * control cost a row of height. Wrapping means the same controls read as two rows in a wide viewport
 * and four in a narrow one, with nothing cut off either way.</p>
 *
 * <h2>Keeping in step</h2>
 *
 * <p>Like the tree, this panel subscribes to the scene, so a spread opened by a keyboard shortcut or a
 * colour set by a host shows up here without the host wiring anything. Those notifications arrive on
 * whichever thread made the change and are marshalled onto the display's UI thread.</p>
 */
public final class SceneControlsPanel extends Composite {

    /** The slider runs from 0 to this, which stands for a spread factor of 2. */
    private static final int SPREAD_STEPS = 200;

    /** How wide the spread slider wants to be; a slider's own preference is uselessly small. */
    private static final int SPREAD_SLIDER_WIDTH = 160;

    /**
     * The units offered in the picker: the metric ones a CAD file is likely to use, plus the inch
     * family. A file in any other unit is served by leaving this on millimetre and having the host set
     * the scale itself.
     */
    private static final Units[] UNITS = {Units.MICROMETRE, Units.MILLIMETRE, Units.CENTIMETRE,
            Units.METRE, Units.THOU, Units.INCH, Units.FOOT};

    private RenderScene scene;
    private final Consumer<RenderScene.Change> changeListener;
    /** Whether a refresh is already waiting in the queue, so a burst of changes costs one. */
    private final AtomicBoolean refreshQueued = new AtomicBoolean();

    private Combo upAxis;
    private Combo fileUnit;
    private Combo antiAliasing;
    /**
     * The ground grid tick, or {@code null} before it exists.
     *
     * <p>The grid is the 3D widget's state rather than the scene's, so this panel can neither read it
     * from the scene nor change it by itself; {@link #setGroundGridToggle(Consumer)} hands it the widget
     * it is allowed to talk to.</p>
     */
    private Button groundGrid;
    private Consumer<Boolean> groundGridSink;
    /** True while the tick is being set from the view, so the two do not chase each other. */
    private boolean applyingGrid;
    /**
     * The camera-hold tick, or {@code null} before it exists.
     *
     * <p>Like the grid this is view state rather than scene state, so the panel only mirrors it and
     * hands changes to the 3D widget through {@link #setCameraHoldToggle(Consumer)}.</p>
     */
    private Button cameraHold;
    private Consumer<Boolean> cameraHoldSink;
    /** True while the tick is being set from the view, so the two do not chase each other. */
    private boolean applyingHold;
    /** The interaction modes as one radio button each, in {@link RenderScene.InteractionMode}'s order. */
    private Button[] modeButtons;

    /** The pictures on this panel's buttons: made once, shared, freed with the panel. */
    private final ViewerIcons icons;
    private Slider spread;
    private Label spreadValue;
    private Button spreadAll;
    private Label colourSwatch;
    private Button colourSubtree;

    /** True while the slider is being set from the scene, so the two do not chase each other. */
    private boolean applyingSpread;
    /** The colour painted into the swatch, disposed and replaced each time it changes. */
    private Color swatchColor;
    /** The material the swatch currently shows, so a refresh that changes nothing allocates nothing. */
    private NodeMaterial swatchMaterial;

    private Runnable cameraReset;
    private Runnable cameraFit;
    private Runnable cameraFitSelection;

    /**
     * Creates the panel.
     *
     * @param parent the composite to build in
     * @param style  SWT style bits; {@code SWT.NONE} is normal
     * @param scene  the scene to act on, which must outlive the panel
     */
    public SceneControlsPanel(Composite parent, int style, RenderScene scene) {
        super(parent, style);
        this.scene = java.util.Objects.requireNonNull(scene, "scene");
        this.icons = new ViewerIcons(getDisplay());

        RowLayout rows = new RowLayout(SWT.HORIZONTAL);
        rows.wrap = true;
        rows.pack = true;
        rows.center = true;
        rows.spacing = 4;
        rows.marginWidth = 4;
        rows.marginHeight = 4;
        setLayout(rows);

        createActions();
        createModeRow();
        createSpreadRow();
        createColourRow();

        addListener(SWT.Dispose, this::onDispose);
        // A drag in Move mode announces a change per mouse-move event; the controls only have to agree
        // with the scene once per frame, so a burst is collapsed into one refresh.
        changeListener = change -> {
            if (refreshQueued.compareAndSet(false, true)) {
                getDisplay().asyncExec(() -> {
                    refreshQueued.set(false);
                    refresh();
                });
            }
        };
        scene.addListener(changeListener);

        refresh();
    }

    /** Creates the panel with the default style. */
    public SceneControlsPanel(Composite parent, RenderScene scene) {
        this(parent, SWT.NONE, scene);
    }

    /** The scene being acted on. */
    public RenderScene scene() {
        return scene;
    }

    /**
     * Shows {@code scene} instead of the scene the panel was built with, moving the listener over with
     * it, so a host that swaps the part being drawn keeps one panel for all of them.
     *
     * @param scene the scene to act on from now on
     * @throws IllegalStateException when the panel has been disposed
     */
    public void setScene(RenderScene scene) {
        if (isDisposed()) {
            throw new IllegalStateException("This controls panel has been disposed");
        }
        RenderScene next = java.util.Objects.requireNonNull(scene, "scene");
        if (next == this.scene) {
            return;
        }
        this.scene.removeListener(changeListener);
        this.scene = next;
        next.addListener(changeListener);
        refresh();
    }

    // ---------------------------------------------------------------- the rows

    private void createActions() {
        Button visibility = push(Glyph.EYE, "Show or hide the selected elements (H)", "Visible");
        visibility.addListener(SWT.Selection, event -> scene.toggleSelectedVisibility());

        Button resetNode = push(Glyph.RESET,
                "Put the selected elements back the way the file had them (R)", "Reset");
        resetNode.addListener(SWT.Selection, event -> scene.resetSelected());

        Button resetAll = push(Glyph.DISCARD, "Undo every edit made to the whole scene",
                "Discard all");
        resetAll.addListener(SWT.Selection, event -> scene.discardAllEdits());

        separator();

        Button resetCamera = push(Glyph.CAMERA,
                "Look straight at the part from the front, at the distance it was framed at",
                "Reset camera");
        resetCamera.addListener(SWT.Selection, event -> {
            if (cameraReset != null) {
                cameraReset.run();
            }
        });

        Button fitAll = push(Glyph.FIT_ALL, "Move in until the whole part fills the view (F)",
                "Fit all");
        fitAll.addListener(SWT.Selection, event -> {
            if (cameraFit != null) {
                cameraFit.run();
            }
        });

        Button fitSelection = push(Glyph.FIT_SELECTION,
                "Move in until the selected node fills the view (T)", "Fit selection");
        fitSelection.addListener(SWT.Selection, event -> {
            if (cameraFitSelection != null) {
                cameraFitSelection.run();
            }
        });

        separator();

        // A file says how its parts sit relative to each other, not which way the thing being modelled
        // stands, so the viewer has to be told. Both controls turn the scene rather than the camera, so
        // the 3D view, any other view of the scene, and the camera framing all follow along.
        new Label(this, SWT.NONE).setText("Up axis");
        upAxis = new Combo(this, SWT.READ_ONLY);
        String[] axisLabels = new String[RenderScene.UpAxis.values().length];
        for (int i = 0; i < axisLabels.length; i++) {
            axisLabels[i] = RenderScene.UpAxis.values()[i].label();
        }
        upAxis.setItems(axisLabels);
        upAxis.setToolTipText("Which axis of the file points up in the world it was modelled in");
        selectUpAxis();
        upAxis.addListener(SWT.Selection, event -> {
            int chosen = upAxis.getSelectionIndex();
            if (chosen >= 0) {
                scene.setUpAxis(RenderScene.UpAxis.values()[chosen]);
                if (cameraFit != null) {
                    cameraFit.run();
                }
            }
        });

        Button flip = push(Glyph.FLIP, "Turn the model over, whichever way up it was set", "Flip");
        flip.addListener(SWT.Selection, event -> {
            scene.flipUpsideDown();
            selectUpAxis();
            if (cameraFit != null) {
                cameraFit.run();
            }
        });

        // A file carries bare numbers and does not reliably say what they mean, so the viewer has to be
        // told. The scale is a display setting only: what the file said, and any export, stay as they are.
        new Label(this, SWT.NONE).setText("File unit");
        fileUnit = new Combo(this, SWT.READ_ONLY);
        String[] unitLabels = new String[UNITS.length];
        for (int i = 0; i < unitLabels.length; i++) {
            unitLabels[i] = UNITS[i].label();
        }
        fileUnit.setItems(unitLabels);
        fileUnit.setToolTipText("What one number in the file means. Scaling the view does not change what an export writes");
        selectFileUnit();
        fileUnit.addListener(SWT.Selection, event -> {
            int chosen = fileUnit.getSelectionIndex();
            if (chosen >= 0) {
                scene.setModelScale(UNITS[chosen].factorTo(Units.MILLIMETRE));
                if (cameraFit != null) {
                    cameraFit.run();
                }
            }
        });

        // The stair-steps along a part's silhouette are the first thing a person reads as poor quality.
        // The count is scene state, so a host with its own toolbar can set it too and this combo follows.
        new Label(this, SWT.NONE).setText("Anti-aliasing");
        antiAliasing = new Combo(this, SWT.READ_ONLY);
        int[] counts = AntiAliasing.SUPPORTED_SAMPLE_COUNTS;
        String[] countLabels = new String[counts.length];
        for (int i = 0; i < counts.length; i++) {
            countLabels[i] = AntiAliasing.label(counts[i]);
        }
        antiAliasing.setItems(countLabels);
        antiAliasing.setToolTipText("Samples per pixel along an edge. A machine without multisampling "
                + "draws fewer than asked for");
        selectSampleCount();
        antiAliasing.addListener(SWT.Selection, event -> {
            int chosen = antiAliasing.getSelectionIndex();
            if (chosen >= 0) {
                scene.setSampleCount(counts[chosen]);
            }
        });

        // The grid belongs to the view rather than to the scene: it says how the part is being shown,
        // not what the part is, so a host with its own toolbar drives it through the 3D widget and this
        // tick only mirrors that.
        groundGrid = new Button(this, SWT.CHECK);
        groundGrid.setText("Ground grid");
        groundGrid.setImage(icons.image(Glyph.GRID));
        groundGrid.setToolTipText("The measuring grid on the floor under the part");
        groundGrid.addListener(SWT.Selection, event -> {
            if (groundGridSink != null && !applyingGrid) {
                groundGridSink.accept(groundGrid.getSelection());
            }
        });

        // The camera hold is the other property of the view rather than of the scene. It sits next to
        // the grid because both answer "how am I looking at this?" rather than "what is in here?".
        cameraHold = new Button(this, SWT.CHECK);
        cameraHold.setText("Hold camera");
        cameraHold.setImage(icons.image(Glyph.CAMERA_HOLD));
        cameraHold.setToolTipText("Keep the view exactly as it is while a part is moved or resized, so "
                + "it stays under the cursor; switched off, the view follows the middle of the scene");
        // Checked because that is how the 3D widget behaves until a host says otherwise; a tick that
        // opens disagreeing with the picture is a lie the user has no way to check.
        cameraHold.setSelection(true);
        cameraHold.addListener(SWT.Selection, event -> {
            if (cameraHoldSink != null && !applyingHold) {
                cameraHoldSink.accept(cameraHold.getSelection());
            }
        });

        separator();
    }

    /**
     * The three interaction modes as a radio group.
     *
     * <p>Select is the plain behaviour: a click highlights parts and the mouse only ever moves the
     * camera. Move and Scale draw a gizmo over the selection whose handles the mouse can grab, which
     * is why they are offered as a choice rather than always on — a gizmo in the way of a pick is
     * worse than no gizmo when all the user wanted was to select something.</p>
     */
    private void createModeRow() {
        new Label(this, SWT.NONE).setText("Mode");
        RenderScene.InteractionMode[] modes = RenderScene.InteractionMode.values();
        modeButtons = new Button[modes.length];
        for (int i = 0; i < modes.length; i++) {
            RenderScene.InteractionMode mode = modes[i];
            Button radio = new Button(this, SWT.RADIO);
            radio.setText(mode.label());
            radio.setImage(icons.image(switch (mode) {
                case SELECT -> Glyph.CURSOR;
                case TRANSLATE -> Glyph.MOVE;
                case SCALE -> Glyph.SCALE;
            }));
            radio.setToolTipText(switch (mode) {
                case SELECT -> "Click selects parts; the mouse only moves the camera.";
                case TRANSLATE -> "Drag an arrow to move the selection along that axis.";
                case SCALE -> "Drag a staff to stretch the selection along that axis.";
            });
            radio.addListener(SWT.Selection, event -> {
                if (radio.getSelection()) {
                    scene.setInteractionMode(mode);
                }
            });
            modeButtons[i] = radio;
        }
    }

    private void createSpreadRow() {
        new Label(this, SWT.NONE).setText("Spread");
        spread = new Slider(this, SWT.HORIZONTAL);
        spread.setMinimum(0);
        spread.setMaximum(SPREAD_STEPS);
        spread.setIncrement(SPREAD_STEPS / 20);
        spread.setPageIncrement(SPREAD_STEPS / 4);
        spread.setLayoutData(new RowData(SPREAD_SLIDER_WIDTH, SWT.DEFAULT));
        spread.addListener(SWT.Selection, event -> {
            if (!applyingSpread) {
                applySpread(spreadFactor());
            }
        });
        spreadValue = new Label(this, SWT.NONE);

        Button spreadReset = push(Glyph.COLLAPSE, "Undo the spread", "Collapse");
        spreadReset.addListener(SWT.Selection, event -> {
            spread.setSelection(0);
            applySpread(0.0f);
        });
        spreadAll = new Button(this, SWT.CHECK);
        spreadAll.setText("Whole assembly");
        spreadAll.addListener(SWT.Selection, event -> {
            applySpread(spreadFactor());
            // Ticking the box is what makes a group available, and at 0% the scene has nothing to
            // announce, so the slider has to be re-enabled straight from here.
            syncSpread();
        });
    }

    private void createColourRow() {
        new Label(this, SWT.NONE).setText("Colour");
        colourSwatch = new Label(this, SWT.NONE);
        RowData swatchData = new RowData();
        swatchData.width = 46;
        swatchData.height = 16;
        colourSwatch.setLayoutData(swatchData);

        Button pickColour = push(Glyph.DROPLET,
                "Repaint the selected elements; the file's own colour comes back with reset",
                "Colour");
        pickColour.addListener(SWT.Selection, event -> chooseColour());

        Button clearColour = push(Glyph.RESET,
                "Let the colour the file carries show through again", "Reset colour");
        clearColour.addListener(SWT.Selection, event -> resetColour());

        colourSubtree = new Button(this, SWT.CHECK);
        colourSubtree.setText("Whole subtree");
        colourSubtree.setToolTipText("Repaint everything under the selection as well");
    }

    // ---------------------------------------------------------------- colours

    /**
     * Opens the colour picker and paints what it applies to.
     *
     * <p>The picker starts from the colour the first target is already drawing with, so the dialog
     * shows the truth rather than a grey that happens to be the fallback.</p>
     */
    private void chooseColour() {
        Collection<RenderSceneNode> targets = colourTargets();
        if (targets.isEmpty()) {
            return;
        }
        ColorDialog dialog = new ColorDialog(getShell());
        dialog.setText("Colour");
        NodeMaterial current = scene.materialFor(targets.iterator().next());
        dialog.setRGB(toSwRgb(current));
        RGB chosen = dialog.open();
        if (chosen == null) {
            return;
        }
        scene.setMaterial(targets, new NodeMaterial(chosen.red / 255.0f, chosen.green / 255.0f,
                chosen.blue / 255.0f, current.alpha()));
    }

    /**
     * Turns a material into the colour SWT expects.
     *
     * <p>SWT does have an {@link RGB} constructor that takes floats, but it measures in hundredths
     * (0 to 100) rather than the [0,1] range a material carries, so {@code new RGB(0.9f, 0.1f, 0.1f)}
     * comes back as 230, 26, 23. Going through 0..255 integers is the only reading that survives.</p>
     */
    private static RGB toSwRgb(NodeMaterial material) {
        return new RGB(Math.round(material.red() * 255.0f),
                Math.round(material.green() * 255.0f),
                Math.round(material.blue() * 255.0f));
    }

    /** Lets the file's colour back in for everything the picker would have painted. */
    private void resetColour() {
        for (RenderSceneNode node : colourTargets()) {
            scene.clearMaterial(node);
        }
    }

    /**
     * What a colour change applies to: the selection, plus its descendants when the tick is on.
     *
     * <p>The scene keeps colours per element rather than pushing them down a subtree, because a file
     * that colours each child individually would be wiped by a repaint of the assembly. The tick is
     * how a person asks for that anyway.</p>
     */
    private Collection<RenderSceneNode> colourTargets() {
        List<RenderSceneNode> picked = scene.selection();
        if (picked.isEmpty()) {
            return List.of();
        }
        if (!colourSubtree.getSelection()) {
            return picked;
        }
        List<RenderSceneNode> all = new ArrayList<>(picked);
        for (RenderSceneNode node : picked) {
            collectSubtree(node, all);
        }
        return all;
    }

    private void collectSubtree(RenderSceneNode node, List<RenderSceneNode> into) {
        for (RenderSceneNode child : node.children()) {
            into.add(child);
            collectSubtree(child, into);
        }
    }

    /** Puts the swatch in step with what the selection is drawing with. */
    private void syncColour() {
        Collection<RenderSceneNode> targets = colourTargets();
        if (targets.isEmpty()) {
            if (swatchColor != null) {
                swatchColor.dispose();
                swatchColor = null;
            }
            swatchMaterial = null;
            colourSwatch.setBackground((Color) null);
            colourSwatch.setToolTipText(null);
            return;
        }
        RenderSceneNode first = targets.iterator().next();
        NodeMaterial material = scene.materialFor(first);
        if (swatchColor != null && material.equals(swatchMaterial)) {
            return;
        }
        if (swatchColor != null) {
            swatchColor.dispose();
        }
        swatchMaterial = material;
        swatchColor = new Color(toSwRgb(material));
        colourSwatch.setBackground(swatchColor);
        colourSwatch.setToolTipText(String.format(java.util.Locale.ROOT,
                "%d element%s, red %.2f, green %.2f, blue %.2f, alpha %d%%, %s",
                targets.size(), targets.size() == 1 ? "" : "s",
                material.red(), material.green(), material.blue(),
                Math.round(material.alpha() * 100.0f),
                material.equals(first.material()) ? "from the file" : "set by you"));
    }

    // ---------------------------------------------------------------- the spread

    private float spreadFactor() {
        return spread.getSelection() / (SPREAD_STEPS / 2.0f);
    }

    /**
     * Opens the spread the person asked for: the whole assembly when ticked, otherwise the group that
     * is already open, otherwise the current selection. Nothing happens with an empty selection and the
     * tick off, because then there is no group to open and guessing one would move parts nobody picked;
     * {@link #syncSpread()} keeps the slider greyed out in that case rather than swallowing the drag.
     */
    private void applySpread(float factor) {
        Collection<RenderSceneNode> group = spreadGroup(factor);
        if (group == null) {
            syncSpread();
            return;
        }
        scene.setExplosionFactor(factor, group);
    }

    private Collection<RenderSceneNode> spreadGroup(float factor) {
        if (spreadAll.getSelection()) {
            return scene.roots();
        }
        Collection<RenderSceneNode> opened = scene.explosionTargets();
        if (!opened.isEmpty() && factor > 0.0f) {
            return opened;
        }
        return scene.selection().isEmpty() ? null : scene.selection();
    }

    /** Puts the slider and its label in step with the scene. */
    private void syncSpread() {
        float factor = scene.explosionFactor();
        applyingSpread = true;
        try {
            int position = Math.round(factor * (SPREAD_STEPS / 2.0f));
            spread.setSelection(Math.max(spread.getMinimum(), Math.min(spread.getMaximum(), position)));
            spreadValue.setText(Math.round(factor * 100.0f) + "%");
            boolean canSpread = spreadAll.getSelection() || !scene.selection().isEmpty()
                    || !scene.explosionTargets().isEmpty();
            if (spread.isEnabled() != canSpread) {
                spread.setEnabled(canSpread);
            }
            if (!canSpread) {
                spread.setToolTipText("Select something to spread apart, or tick \"Whole assembly\"");
            } else if (spreadAll.getSelection()) {
                spread.setToolTipText("Spread the whole assembly");
            } else {
                spread.setToolTipText("Spread the selected elements");
            }
        } finally {
            applyingSpread = false;
        }
    }

    /** Puts the combo in step with the scene, which matters after a flip or a host's own call. */
    private void selectUpAxis() {
        RenderScene.UpAxis axis = scene.upAxis();
        upAxis.select(axis == null ? -1 : axis.ordinal());
    }

    /** Puts the combo in step with the scene, which matters after a host's own call. */
    private void selectFileUnit() {
        float scale = scene.modelScale();
        for (int i = 0; i < UNITS.length; i++) {
            if (UNITS[i].factorTo(Units.MILLIMETRE) == scale) {
                fileUnit.select(i);
                return;
            }
        }
        fileUnit.select(-1);
    }

    /**
     * Puts the anti-aliasing combo in step with the scene.
     *
     * <p>The scene holds the count that was asked for, not the count the driver agreed to, so the combo
     * always has a match. A host could still set a count the built-in list has dropped; that leaves
     * nothing selected rather than pointing at the wrong row.</p>
     */
    private void selectSampleCount() {
        int[] counts = AntiAliasing.SUPPORTED_SAMPLE_COUNTS;
        int wanted = scene.sampleCount();
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] == wanted) {
                antiAliasing.select(i);
                return;
            }
        }
        antiAliasing.select(-1);
    }

    // ---------------------------------------------------------------- the camera

    /**
     * Lets the panel reset the camera of a 3D view it was paired with. {@link VoyagerView} wires this
     * up; a host that builds the parts itself can pass the same thing through
     * {@link Viewer3DPanel#resetView()}.
     */
    public void setCameraReset(Runnable reset) {
        this.cameraReset = reset;
    }

    /**
     * Lets the panel fit a 3D view it was paired with to its scene. {@link VoyagerView} wires this
     * up; a host that builds the parts itself can pass the same thing through
     * {@link Viewer3DPanel#fitAll()}.
     */
    public void setCameraFit(Runnable fit) {
        this.cameraFit = fit;
    }

    /**
     * Lets the panel move a 3D view in onto the node selected in the tree. {@link VoyagerView} wires
     * this up; a host that builds the parts itself can pass the same thing through
     * {@link Viewer3DPanel#fitSelection()}.
     */
    public void setCameraFitSelection(Runnable fit) {
        this.cameraFitSelection = fit;
    }

    /**
     * Lets the panel switch the ground grid of the 3D view it was paired with.
     *
     * <p>The grid is a property of the view rather than of the scene, so unlike every other control here
     * it has no scene state to read or write; the sink is the widget it belongs to. {@link VoyagerView}
     * wires this up; a host that builds the parts itself can pass the same thing through
     * {@link Viewer3DPanel#setGroundGrid(boolean)}.</p>
     */
    public void setGroundGridToggle(Consumer<Boolean> sink) {
        this.groundGridSink = sink;
    }

    /**
     * Shows the grid tick as checked or unchecked, without acting on anything.
     *
     * <p>For a host that owns the grid — its own toolbar, or a saved setting — so the tick reads the
     * truth instead of contradicting the picture.</p>
     */
    public void setGroundGridSelected(boolean enabled) {
        if (groundGrid == null || groundGrid.getSelection() == enabled) {
            return;
        }
        // The tick's listener would otherwise send the same value back into the widget that just
        // reported it. Harmless, but it makes a host's own setter look like a loop.
        applyingGrid = true;
        groundGrid.setSelection(enabled);
        applyingGrid = false;
    }

    /** Whether the grid tick is showing itself checked. */
    public boolean groundGridSelected() {
        return groundGrid != null && groundGrid.getSelection();
    }

    /**
     * Lets the panel change whether the 3D view it was paired with keeps its camera still while a part
     * is manipulated.
     *
     * <p>Like the grid, this is a property of the view rather than of the scene, so the sink is the
     * widget it belongs to. {@link VoyagerView} wires this up; a host that builds the parts itself can
     * pass the same thing through
     * {@link Viewer3DPanel#setCameraHoldsWhileManipulating(boolean)}.</p>
     */
    public void setCameraHoldToggle(Consumer<Boolean> sink) {
        this.cameraHoldSink = sink;
    }

    /**
     * Shows the camera-hold tick as checked or unchecked, without acting on anything.
     *
     * <p>For a host that owns the mode — its own toolbar, the viewer's context menu, or a saved
     * setting — so the tick reads the truth instead of contradicting the picture.</p>
     */
    public void setCameraHoldSelected(boolean hold) {
        if (cameraHold == null || cameraHold.getSelection() == hold) {
            return;
        }
        applyingHold = true;
        cameraHold.setSelection(hold);
        applyingHold = false;
    }

    /** Whether the camera-hold tick is showing itself checked. */
    public boolean cameraHoldSelected() {
        return cameraHold != null && cameraHold.getSelection();
    }

    // ---------------------------------------------------------------- keeping in step

    private void refresh() {
        if (isDisposed()) {
            return;
        }
        // A flip from the 3D view's keyboard, or a host calling setUpAxis itself, has to show here too.
        selectUpAxis();
        selectFileUnit();
        selectSampleCount();
        selectMode();
        syncSpread();
        syncColour();
    }

    /**
     * Marks the radio for the mode the scene is in.
     *
     * <p>The scene is the one that knows, so a host calling {@link RenderScene#setInteractionMode} —
     * or a shortcut key added later — moves the selection here rather than leaving the two out of step.
     * {@link Button#setSelection} does not notify listeners, so this cannot bounce back into the scene.</p>
     */
    private void selectMode() {
        RenderScene.InteractionMode current = scene.interactionMode();
        RenderScene.InteractionMode[] modes = RenderScene.InteractionMode.values();
        for (int i = 0; i < modeButtons.length; i++) {
            modeButtons[i].setSelection(modes[i] == current);
        }
    }

    private void onDispose(Event event) {
        scene.removeListener(changeListener);
        icons.dispose();
        swatchColor = null;
    }

    // ---------------------------------------------------------------- Knöpfe

    /**
     * A push button: the glyph with {@code name} painted under it.
     *
     * <p>The word is painted into the picture rather than set as the button's text because SWT draws
     * text beside an image and never below it. It is kept rather than traded for the picture alone:
     * a picture of a camera could be a screenshot, and the tooltip only appears once the mouse is
     * already over the button. What shrinks is the wording, not the meaning — "Reset camera" becomes
     * "Camera" because the camera glyph has already said the rest.</p>
     */
    private Button push(Glyph glyph, String hilfe, String name) {
        Button button = new Button(this, SWT.PUSH);
        button.setImage(icons.image(glyph, name));
        button.setToolTipText(hilfe);
        named(button, name);
        return button;
    }

    /**
     * Gives a picture-only control a name a screen reader can speak.
     *
     * <p>A button with no text has nothing for accessibility to read, so the "+X" that the
     * arrow used to spell out would simply be gone. SWT answers that question through a
     * listener rather than a setter.</p>
     */
    private static void named(Button button, String name) {
        button.getAccessible().addAccessibleListener(AccessibleListener.getNameAdapter(event -> {
            if (event.result == null || event.result.isEmpty()) {
                event.result = name;
            }
        }));
    }

    /**
     * A vertical rule between the groups of controls, so the eye sorts them before the
     * brain has read a word.
     */
    private void separator() {
        Label rule = new Label(this, SWT.SEPARATOR);
        RowData data = new RowData();
        data.height = icons.captionedHeight() + 10;
        rule.setLayoutData(data);
    }
}
