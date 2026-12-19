package io.github.tomusin.voyager.swt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.events.MouseTrackListener;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.ColorDialog;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Slider;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;

import io.github.tomusin.voyager.core.Attributes;
import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.Units;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;

/**
 * The Voyager scene graph as an SWT widget.
 *
 * <p>The left-hand half of the pair: a tree of the nodes in a {@link RenderScene}, with the controls
 * that act on the selected node. It is the counterpart of {@link Viewer3DPanel} and shares one thing
 * with it — neither owns the scene. Both read and write the same object, which is what makes
 * selecting in the tree light up the geometry and clicking the geometry move the tree.</p>
 *
 * <h2>Keeping in step</h2>
 *
 * <p>The panel subscribes to the scene's change notifications, so a change made anywhere — a click in
 * the 3D view, a keyboard shortcut, a host calling {@link RenderScene#select} — is reflected here
 * without the host wiring anything up. Those notifications arrive on whichever thread made the change,
 * so they are marshalled onto the display's UI thread before touching a widget.</p>
 */
public final class SceneGraphPanel extends Composite {

    /** Move steps offered to the host, in model units. A spinner would do, but SWT's is integer-only. */
    private static final String[] MOVE_STEPS = {"0.1", "0.5", "1", "5", "25", "100"};

    /** Rows of tree the panel insists on, so the tree never disappears under the controls. */
    private static final int MIN_TREE_ROWS = 5;

    /**
     * How many lines the description may take. It is one long run of attributes, and a wrapping label
     * asked for its own height will claim enough for the whole paragraph, which is height the tree
     * does not get. Two lines is enough to read an id and a type; the rest is on the tooltip.
     */
    private static final int MAX_DETAILS_LINES = 2;

    private RenderScene scene;
    private final Consumer<RenderScene.Change> changeListener;

    private Tree tree;
    /** Everything below the tree that acts on the selection, hidden as one block. */
    private Composite controls;
    private GridData controlsData;
    private Button controlsToggle;
    private Label selectionLabel;
    private Label detailsLabel;
    private Label statusLabel;
    private Combo moveStep;
    private Combo upAxis;
    private Combo fileUnit;

    private boolean applyingSceneChange;
    private Color selectedColor;
    private Color hiddenColor;
    private Runnable cameraReset;
    private Runnable cameraFit;
    private Runnable cameraFitSelection;

    /**
     * Creates the panel.
     *
     * @param parent the composite to build in
     * @param style  SWT style bits; {@code SWT.NONE} is normal
     * @param scene  the scene to show, which must outlive the panel
     */
    public SceneGraphPanel(Composite parent, int style, RenderScene scene) {
        super(parent, style);
        this.scene = java.util.Objects.requireNonNull(scene, "scene");
        setLayout(new GridLayout(1, false));

        selectionLabel = new Label(this, SWT.NONE);
        selectionLabel.setLayoutData(fillHorizontally());
        selectionLabel.setText("No node selected");

        tree = new Tree(this, SWT.MULTI | SWT.CHECK | SWT.HIDE_SELECTION | SWT.V_SCROLL | SWT.H_SCROLL);
        GridData treeData = fillBoth();
        // The tree is the only row that gives height back, so it is the row that loses every contest.
        // A floor of a handful of rows keeps it readable however the column is resized, and it is also
        // what stops a SashForm divider from being dragged until the tree has vanished.
        treeData.minimumHeight = tree.getItemHeight() * MIN_TREE_ROWS;
        tree.setLayoutData(treeData);
        populate();

        // Every control that acts on the selection lives under one composite, so it can be hidden as a
        // block. The tree is the only thing in the panel that grows, and a wall of buttons under it
        // would otherwise decide how much of the column the tree gets.
        controlsToggle = new Button(this, SWT.CHECK);
        controlsToggle.setText("Hide controls");
        controlsToggle.setToolTipText("Give the room back to the tree");
        controlsToggle.setLayoutData(fillHorizontally());

        controls = new Composite(this, SWT.NONE);
        GridLayout controlsLayout = new GridLayout(1, false);
        controlsLayout.marginWidth = 0;
        controlsLayout.marginHeight = 0;
        controlsLayout.verticalSpacing = 6;
        controls.setLayout(controlsLayout);
        controlsData = fillHorizontally();
        controls.setLayoutData(controlsData);
        controlsToggle.addListener(SWT.Selection, event -> showControls(controlsToggle.getSelection()));

        createControls();

        detailsLabel = new Label(this, SWT.WRAP);
        GridData detailsData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        detailsData.horizontalIndent = 0;
        // The description is one long run of attributes, and a wrapping label asked for its own height
        // claims enough for the whole paragraph, which is height the tree does not get. Two lines is
        // enough to read an id and a type; the rest is on the tooltip.
        detailsData.heightHint = lineHeightOf(detailsLabel) * MAX_DETAILS_LINES;
        detailsLabel.setLayoutData(detailsData);
        detailsLabel.setText(" ");

        statusLabel = new Label(this, SWT.NONE);
        statusLabel.setLayoutData(fillHorizontally());

        tree.addListener(SWT.SetData, this::onSetData);
        tree.addSelectionListener(SelectionListener.widgetSelectedAdapter(this::onTreeSelected));
        // The check mark is the per-node visibility switch, so it has to be handled apart from the
        // row selection it arrives with.
        tree.addListener(SWT.Selection, this::onTreeCheck);
        tree.addMouseTrackListener(MouseTrackListener.mouseEnterAdapter(this::onRowEntered));
        addListener(SWT.Dispose, this::onDispose);

        // The scene, not this panel, is the authority on selection and visibility, so every change
        // coming from anywhere has to land here. It may arrive on another thread.
        changeListener = change -> getDisplay().asyncExec(this::refresh);
        scene.addListener(changeListener);

        refresh();
    }

    /** Creates the panel with the default style. */
    public SceneGraphPanel(Composite parent, RenderScene scene) {
        this(parent, SWT.NONE, scene);
    }

    /** The scene being shown. */
    public RenderScene scene() {
        return scene;
    }

    /**
     * Shows {@code scene} instead of the scene the panel was built with.
     *
     * <p>The tree is rebuilt from the new scene and the listener moves over with it, so a host that
     * swaps the part being drawn keeps one panel for all of them. The old scene is left alone and the
     * new one starts with the tree collapsed to its roots.</p>
     *
     * @param scene the scene to show from now on
     * @throws IllegalStateException when the panel has been disposed
     */
    public void setScene(RenderScene scene) {
        if (isDisposed()) {
            throw new IllegalStateException("This scene graph panel has been disposed");
        }
        RenderScene next = java.util.Objects.requireNonNull(scene, "scene");
        if (next == this.scene) {
            return;
        }
        this.scene.removeListener(changeListener);
        this.scene = next;
        next.addListener(changeListener);
        refreshTree();
    }

    /**
     * Rebuilds the tree from the scene. Only needed when nodes themselves appear or disappear;
     * visibility, selection and edits are picked up automatically.
     */
    public void refreshTree() {
        if (isDisposed()) {
            return;
        }
        populate();
        refresh();
    }

    // ---------------------------------------------------------------- the tree

    private void populate() {
        RenderSceneNode selected = scene.selectedNode();
        Set<RenderSceneNode> open = expandedNodes();
        tree.removeAll();
        for (RenderSceneNode root : scene.roots()) {
            TreeItem item = new TreeItem(tree, SWT.NONE);
            fillItem(item, root, open);
        }
        if (selected != null) {
            reveal(selected);
        }
    }

    private void createItem(TreeItem parent, RenderSceneNode node, Set<RenderSceneNode> open) {
        fillItem(new TreeItem(parent, SWT.NONE), node, open);
    }

    private void fillItem(TreeItem item, RenderSceneNode node, Set<RenderSceneNode> open) {
        item.setData(node);
        item.setText(labelFor(node));
        item.setChecked(node.visible());
        if (open.contains(node)) {
            item.setExpanded(true);
        }
        for (RenderSceneNode child : node.children()) {
            createItem(item, child, open);
        }
    }

    /**
     * A tree rebuild throws away every item, which would collapse the whole tree. What was open is
     * remembered as the set of nodes whose items were open, not as the items themselves: those handles
     * are disposed by {@code removeAll} and reading one afterwards throws.
     */
    private Set<RenderSceneNode> expandedNodes() {
        Set<RenderSceneNode> open = Collections.newSetFromMap(new IdentityHashMap<>());
        collectExpanded(tree.getItems(), open);
        return open;
    }

    private void collectExpanded(TreeItem[] items, Set<RenderSceneNode> open) {
        for (TreeItem item : items) {
            if (item.getExpanded() && item.getData() instanceof RenderSceneNode node) {
                open.add(node);
            }
            collectExpanded(item.getItems(), open);
        }
    }

    /**
     * SWT's virtual-tree hook. The items are built eagerly, so this only has to keep the text and the
     * check mark current for the items SWT decides to draw, which is what makes a refresh cheap on a
     * large assembly.
     */
    private void onSetData(Event event) {
        if (event.item instanceof TreeItem item && item.getData() instanceof RenderSceneNode node) {
            item.setText(labelFor(node));
            item.setChecked(node.visible());
            item.setForeground(foregroundFor(node));
        }
    }

    /**
     * What the cursor is resting on. SWT has no per-item tooltip — {@code TreeItem} carries no tooltip
     * text — so the details of the row under the cursor go into a label under the tree, which is what
     * the Swing panel's tooltip used to say.
     */
    private void onRowEntered(MouseEvent event) {
        if (detailsLabel == null || isDisposed()) {
            return;
        }
        TreeItem item = tree.getItem(new Point(event.x, event.y));
        if (item != null && item.getData() instanceof RenderSceneNode node) {
            detailsLabel.setText(detailsFor(node));
        } else {
            detailsLabel.setText(" ");
        }
    }

    /**
     * A check mark was toggled. The same {@code SWT.Selection} signal also carries row selection, so
     * the check is only acted on when it disagrees with the scene — which is exactly when the user
     * clicked the box rather than the row.
     */
    private void onTreeCheck(Event event) {
        if (applyingSceneChange || !(event.item instanceof TreeItem item)
                || !(item.getData() instanceof RenderSceneNode node)) {
            return;
        }
        if (item.getChecked() != node.visible()) {
            node.setVisible(item.getChecked());
        }
    }

    private boolean isSelected(RenderSceneNode node) {
        return scene.isSelected(node);
    }

    private String labelFor(RenderSceneNode node) {
        String label = node.label();
        if (node.hiddenByEdit()) {
            return label + "  (hidden by edit)";
        }
        return label;
    }

    private Color selectedColor() {
        if (selectedColor == null) {
            selectedColor = getDisplay().getSystemColor(SWT.COLOR_BLUE);
        }
        return selectedColor;
    }

    private Color hiddenColor() {
        if (hiddenColor == null) {
            hiddenColor = getDisplay().getSystemColor(SWT.COLOR_DARK_GRAY);
        }
        return hiddenColor;
    }

    /**
     * The Swing panel marks visibility with a {@code [visible]}/{@code [hidden]} prefix; here the check
     * mark does that, so grey stands in for the prefix.
     */
    private Color foregroundFor(RenderSceneNode node) {
        if (isSelected(node)) {
            return selectedColor();
        }
        return node.visible() ? null : hiddenColor();
    }

    private void reveal(RenderSceneNode node) {
        TreeItem item = findItem(tree.getItems(), node);
        if (item == null) {
            return;
        }
        TreeItem parent = item.getParentItem();
        while (parent != null) {
            parent.setExpanded(true);
            parent = parent.getParentItem();
        }
        applyingSceneChange = true;
        try {
            TreeItem[] wanted = new TreeItem[scene.selectionSize()];
            int at = 0;
            for (RenderSceneNode selected : scene.selection()) {
                TreeItem found = findItem(tree.getItems(), selected);
                if (found != null) {
                    wanted[at++] = found;
                }
            }
            tree.setSelection(at == wanted.length ? wanted : new TreeItem[] { item });
        } finally {
            applyingSceneChange = false;
        }
        tree.showSelection();
    }

    private TreeItem findItem(TreeItem[] items, RenderSceneNode node) {
        for (TreeItem item : items) {
            if (item.getData() == node) {
                return item;
            }
            TreeItem found = findItem(item.getItems(), node);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private void onTreeSelected(SelectionEvent event) {
        if (applyingSceneChange) {
            return;
        }
        TreeItem[] selection = tree.getSelection();
        RenderSceneNode node = selection.length == 0 ? null : (RenderSceneNode) selection[0].getData();
        if (node == null) {
            scene.clearSelection();
        } else if ((event.stateMask & SWT.MOD1) != 0) {
            scene.toggleSelection(node);
        } else if ((event.stateMask & SWT.MOD2) != 0) {
            selectRangeFrom(node);
        } else {
            scene.select(node);
        }
    }

    /**
     * Shift-click selects the stretch of rows between the current anchor and the clicked row, which is
     * what a range means to someone working down a list of parts. The anchor is the last node picked
     * without a modifier, so it survives the modifier clicks that grow the group.
     */
    private void selectRangeFrom(RenderSceneNode node) {
        RenderSceneNode anchor = scene.selectedNode();
        if (anchor == null || anchor == node) {
            scene.select(node);
            return;
        }
        List<RenderSceneNode> visible = visibleNodes();
        int from = visible.indexOf(anchor);
        int to = visible.indexOf(node);
        if (from < 0 || to < 0) {
            scene.select(node);
            return;
        }
        if (from > to) {
            int swap = from;
            from = to;
            to = swap;
        }
        scene.setSelection(visible.subList(from, to + 1));
    }

    /** The rows the tree is actually showing, in display order. Collapsed branches are skipped. */
    private List<RenderSceneNode> visibleNodes() {
        List<RenderSceneNode> nodes = new ArrayList<>();
        collectVisible(tree.getItems(), nodes);
        return nodes;
    }

    private void collectVisible(TreeItem[] items, List<RenderSceneNode> into) {
        for (TreeItem item : items) {
            if (item.getData() instanceof RenderSceneNode node) {
                into.add(node);
            }
            if (item.getExpanded()) {
                collectVisible(item.getItems(), into);
            }
        }
    }

    /**
     * The details shown for the row under the cursor (and for the selection). Flattened into one string
     * because the replacement for the Swing tooltip is a single wrapping label.
     */
    private String detailsFor(RenderSceneNode node) {
        StringBuilder details = new StringBuilder()
                .append(node.label())
                .append("  |  ID: ").append(node.objectId())
                .append("  |  Type: ").append(node.nodeType())
                .append("  |  Geometry: ").append(node.hasGeometry() ? "yes" : "no")
                .append("  |  Visible: ").append(node.visible() ? "yes" : "no");
        Attributes attributes = node.sourceNode().attributes();
        if (!attributes.isEmpty()) {
            details.append("  |  ");
            for (Map.Entry<String, String> attribute : attributes.asMap().entrySet()) {
                details.append(attribute.getKey()).append(": ").append(attribute.getValue()).append("  ");
            }
        }
        return details.toString();
    }

    // ---------------------------------------------------------------- the controls

    /**
     * Builds a row of controls that wraps into as many lines as it needs.
     *
     * <p>A single wide line would ask the split pane for more width than it owns, and a split pane
     * cannot drag its sash past a child's minimum size, so a panel of controls in one long row
     * freezes the divider and pushes the tail of the row out of sight. Three columns keeps the panel
     * narrower than the narrowest half of a normal window.</p>
     */
    private static GridLayout controlGrid() {
        GridLayout grid = new GridLayout(CONTROL_COLUMNS, false);
        grid.marginWidth = 0;
        grid.marginHeight = 0;
        return grid;
    }

    private static final int CONTROL_COLUMNS = 3;

    /**
     * Shows or hides the block of controls, giving the freed height to the tree.
     *
     * <p>Hiding them is not the same as disabling them: the keyboard shortcuts and the 3D view's own
     * gestures keep working, so a person who has run out of room can reclaim it without losing the
     * ability to act on a selection.</p>
     */
    private void showControls(boolean show) {
        controls.setVisible(show);
        // GridLayout keeps the room of an invisible child unless it is excluded, so hiding the block
        // without this would leave a gap where the tree should have grown.
        controlsData.exclude = !show;
        controlsToggle.setText(show ? "Hide controls" : "Show controls");
        layout(true);
    }

    /** True when the block of controls is on show. */
    public boolean controlsVisible() {
        return controls.getVisible();
    }

    /** Shows or hides the block of controls. They start visible. */
    public void setControlsVisible(boolean show) {
        controlsToggle.setSelection(show);
        showControls(show);
    }

    private void createControls() {
        Composite actions = new Composite(this, SWT.NONE);
        actions.setLayout(controlGrid());
        actions.setLayoutData(fillHorizontally());

        Button visibility = new Button(actions, SWT.PUSH);
        visibility.setText("Toggle visibility");
        visibility.addListener(SWT.Selection, event -> scene.toggleSelectedVisibility());

        Button resetNode = new Button(actions, SWT.PUSH);
        resetNode.setText("Reset node");
        resetNode.addListener(SWT.Selection, event -> scene.resetSelected());

        Button resetAll = new Button(actions, SWT.PUSH);
        resetAll.setText("Discard all edits");
        resetAll.addListener(SWT.Selection, event -> scene.discardAllEdits());

        Button resetCamera = new Button(actions, SWT.PUSH);
        resetCamera.setText("Reset camera");
        resetCamera.addListener(SWT.Selection, event -> {
            if (cameraReset != null) {
                cameraReset.run();
            }
        });

        Button fitAll = new Button(actions, SWT.PUSH);
        fitAll.setText("Fit all");
        fitAll.addListener(SWT.Selection, event -> {
            if (cameraFit != null) {
                cameraFit.run();
            }
        });

        Button fitSelection = new Button(actions, SWT.PUSH);
        fitSelection.setText("Fit selection");
        fitSelection.setToolTipText("Move in until the selected node fills the view (T)");
        fitSelection.addListener(SWT.Selection, event -> {
            if (cameraFitSelection != null) {
                cameraFitSelection.run();
            }
        });

        // A file says how its parts sit relative to each other, not which way the thing being modelled
        // stands, so the viewer has to be told. Both controls turn the scene rather than the camera, so
        // the 3D view, any other view of the scene, and the camera framing all follow along.
        new Label(actions, SWT.NONE).setText("Up axis");
        upAxis = new Combo(actions, SWT.READ_ONLY);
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

        Button flip = new Button(actions, SWT.PUSH);
        flip.setText("Flip upside down");
        flip.setToolTipText("Turn the model over, whichever way up it was set");
        flip.addListener(SWT.Selection, event -> {
            scene.flipUpsideDown();
            selectUpAxis();
            if (cameraFit != null) {
                cameraFit.run();
            }
        });

        // A file carries bare numbers and does not reliably say what they mean, so the viewer has to be
        // told. The scale is a display setting only: what the file said, and any export, stay as they are.
        new Label(actions, SWT.NONE).setText("File unit");
        fileUnit = new Combo(actions, SWT.READ_ONLY);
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

        Composite move = new Composite(controls, SWT.NONE);
        move.setLayout(controlGrid());
        move.setLayoutData(fillHorizontally());

        new Label(move, SWT.NONE).setText("Move");
        moveStep = new Combo(move, SWT.READ_ONLY);
        moveStep.setItems(MOVE_STEPS);
        moveStep.select(2);
        for (String[] axis : new String[][] {{"-X", "-1", "0", "0"}, {"+X", "1", "0", "0"},
                {"-Y", "0", "-1", "0"}, {"+Y", "0", "1", "0"}, {"-Z", "0", "0", "-1"},
                {"+Z", "0", "0", "1"}}) {
            Button button = new Button(move, SWT.PUSH);
            button.setText(axis[0]);
            button.addListener(SWT.Selection, event -> nudge(axis));
        }

        // The spread belongs on one line of its own: hung straight off the block it would take a row per
        // control, and every row here is height the tree does not get.
        Composite spreadRow = new Composite(controls, SWT.NONE);
        spreadRow.setLayout(controlGrid());
        spreadRow.setLayoutData(fillHorizontally());

        new Label(spreadRow, SWT.NONE).setText("Spread");
        spread = new Slider(spreadRow, SWT.HORIZONTAL);
        spread.setMinimum(0);
        spread.setMaximum(SPREAD_STEPS);
        spread.setIncrement(SPREAD_STEPS / 20);
        spread.setPageIncrement(SPREAD_STEPS / 4);
        spread.setLayoutData(fillHorizontally());
        spread.addListener(SWT.Selection, event -> {
            if (!applyingSpread) {
                applySpread(spreadFactor());
            }
        });
        spreadValue = new Label(spreadRow, SWT.NONE);
        spreadValue.setLayoutData(fillHorizontally());

        Button spreadReset = new Button(spreadRow, SWT.PUSH);
        spreadReset.setText("Collapse");
        spreadReset.setToolTipText("Undo the spread");
        spreadReset.addListener(SWT.Selection, event -> {
            spread.setSelection(0);
            applySpread(0.0f);
        });
        spreadAll = new Button(spreadRow, SWT.CHECK);
        spreadAll.setText("Whole assembly");
        spreadAll.addListener(SWT.Selection, event -> applySpread(spreadFactor()));

        Composite colour = new Composite(controls, SWT.NONE);
        colour.setLayout(controlGrid());
        colour.setLayoutData(fillHorizontally());

        new Label(colour, SWT.NONE).setText("Colour");
        colourSwatch = new Label(colour, SWT.NONE);
        GridData swatchData = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        swatchData.widthHint = 46;
        swatchData.heightHint = 16;
        colourSwatch.setLayoutData(swatchData);

        Button pickColour = new Button(colour, SWT.PUSH);
        pickColour.setText("Colour...");
        pickColour.setToolTipText("Repaint the selected elements; the file's own colour comes back with reset");
        pickColour.addListener(SWT.Selection, event -> chooseColour());

        Button clearColour = new Button(colour, SWT.PUSH);
        clearColour.setText("Reset colour");
        clearColour.setToolTipText("Let the colour the file carries show through again");
        clearColour.addListener(SWT.Selection, event -> resetColour());

        colourSubtree = new Button(colour, SWT.CHECK);
        colourSubtree.setText("Whole subtree");
        colourSubtree.setToolTipText("Repaint everything under the selection as well");
    }

    // ---------------------------------------------------------------- colours

    private Label colourSwatch;
    private Button colourSubtree;
    /** The colour painted into the swatch, disposed and replaced each time it changes. */
    private Color swatchColor;
    /** The material the swatch currently shows, so a refresh that changes nothing allocates nothing. */
    private NodeMaterial swatchMaterial;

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

    /** The slider runs from 0 to this, which stands for a spread factor of 2. */
    private static final int SPREAD_STEPS = 200;

    private Slider spread;
    private Label spreadValue;
    private Button spreadAll;
    /** True while the slider is being set from the scene, so the two do not chase each other. */
    private boolean applyingSpread;

    private float spreadFactor() {
        return spread.getSelection() / (SPREAD_STEPS / 2.0f);
    }

    /**
     * Opens the spread the person asked for: the whole assembly when ticked, otherwise the group that
     * is already open, otherwise the current selection. Nothing happens with an empty selection and the
     * tick off, because then there is no group to open and guessing one would move parts nobody picked.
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
        } finally {
            applyingSpread = false;
        }
    }

    /** Puts the combo in step with the scene, which matters after a flip or a host's own call. */
    private void selectUpAxis() {
        RenderScene.UpAxis axis = scene.upAxis();
        upAxis.select(axis == null ? -1 : axis.ordinal());
    }

    /**
     * The units offered in the picker: the metric ones a CAD file is likely to use, plus the inch
     * family. A file in any other unit is served by leaving this on millimetre and having the host set
     * the scale itself.
     */
    private static final Units[] UNITS = {Units.MICROMETRE, Units.MILLIMETRE, Units.CENTIMETRE,
            Units.METRE, Units.THOU, Units.INCH, Units.FOOT};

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

    private void nudge(String[] axis) {
        float step = moveStepValue();
        scene.nudgeSelected(step * Float.parseFloat(axis[1]),
                step * Float.parseFloat(axis[2]), step * Float.parseFloat(axis[3]));
    }

    private float moveStepValue() {
        String text = moveStep.getText();
        try {
            return Float.parseFloat(text);
        } catch (NumberFormatException notANumber) {
            return 1.0f;
        }
    }

    /**
     * Lets the panel reset the camera of a 3D view it was paired with. {@link VoyagerView} wires this
     * up; a host that builds the two halves itself can pass the same thing through
     * {@link Viewer3DPanel#resetView()}.
     */
    public void setCameraReset(Runnable reset) {
        this.cameraReset = reset;
    }

    /**
     * Lets the panel fit a 3D view it was paired with to its scene. {@link VoyagerView} wires this
     * up; a host that builds the two halves itself can pass the same thing through
     * {@link Viewer3DPanel#fitAll()}.
     */
    public void setCameraFit(Runnable fit) {
        this.cameraFit = fit;
    }

    /**
     * Lets the panel move a 3D view in onto the node selected in the tree. {@link VoyagerView} wires
     * this up; a host that builds the two halves itself can pass the same thing through
     * {@link Viewer3DPanel#fitSelection()}.
     */
    public void setCameraFitSelection(Runnable fit) {
        this.cameraFitSelection = fit;
    }

    // ---------------------------------------------------------------- keeping in step

    private void refresh() {
        if (isDisposed()) {
            return;
        }
        RenderSceneNode selected = scene.selectedNode();
        int picked = scene.selectionSize();
        selectionLabel.setText(picked == 0 ? "No node selected"
                : picked == 1 ? selected.label()
                : picked + " elements selected");
        String details = selected == null ? " " : detailsFor(selected);
        detailsLabel.setText(details);
        // The label shows two lines at most, so the whole description goes on the tooltip.
        detailsLabel.setToolTipText(selected == null ? null : details);
        int edits = scene.editCount();
        statusLabel.setText(edits == 0 ? "No edits" : edits + (edits == 1 ? " edited node" : " edited nodes"));
        // A flip from the 3D view's keyboard, or a host calling setUpAxis itself, has to show here too.
        selectUpAxis();
        selectFileUnit();
        syncSpread();
        syncColour();
        for (TreeItem item : tree.getItems()) {
            applyToSubtree(item);
        }
        if (selected != null) {
            reveal(selected);
        }
        tree.redraw();
    }

    private void applyToSubtree(TreeItem item) {
        if (item.getData() instanceof RenderSceneNode node) {
            item.setText(labelFor(node));
            item.setChecked(node.visible());
            item.setForeground(foregroundFor(node));
        }
        for (TreeItem child : item.getItems()) {
            applyToSubtree(child);
        }
    }

    private void onDispose(Event event) {
        scene.removeListener(changeListener);
        selectedColor = null;
        hiddenColor = null;
        swatchColor = null;
    }

    private static GridData fillHorizontally() {
        GridData data = new GridData(SWT.FILL, SWT.CENTER, true, false);
        return data;
    }

    private static GridData fillBoth() {
        return new GridData(SWT.FILL, SWT.FILL, true, true);
    }

    /**
     * The height of one line in {@code label}'s font.
     *
     * <p>SWT only hands out font metrics through a {@code GC}, which is more machinery than a single
     * number deserves. A label of the same font asked for its own height answers the same question,
     * because it holds no text and so wants exactly one line.</p>
     */
    private static int lineHeightOf(Label label) {
        Label probe = new Label(label.getParent(), SWT.NONE);
        try {
            int height = probe.computeSize(SWT.DEFAULT, SWT.DEFAULT).y;
            return height > 0 ? height : 16;
        } finally {
            probe.dispose();
        }
    }
}
