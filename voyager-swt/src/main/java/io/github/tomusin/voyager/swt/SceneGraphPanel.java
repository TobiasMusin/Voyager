package io.github.tomusin.voyager.swt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.MouseEvent;
import org.eclipse.swt.events.MouseTrackListener;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.graphics.Color;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;

import io.github.tomusin.voyager.core.Attributes;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;

/**
 * The Voyager scene graph as an SWT widget.
 *
 * <p>The left-hand half of the pair: a tree of the nodes in a {@link RenderScene}. It is the
 * counterpart of {@link Viewer3DPanel} and shares one thing with it — neither owns the scene. Both
 * read and write the same object, which is what makes selecting in the tree light up the geometry and
 * clicking the geometry move the tree.</p>
 *
 * <p>The controls that act on the selection are a widget of their own, {@link SceneControlsPanel}.
 * They used to sit under this tree, where every button was height the tree did not get; keeping them
 * apart is also what lets a host float them over the 3D view instead.</p>
 *
 * <h2>Keeping in step</h2>
 *
 * <p>The panel subscribes to the scene's change notifications, so a change made anywhere — a click in
 * the 3D view, a keyboard shortcut, a host calling {@link RenderScene#select} — is reflected here
 * without the host wiring anything up. Those notifications arrive on whichever thread made the change,
 * so they are marshalled onto the display's UI thread before touching a widget.</p>
 */
public final class SceneGraphPanel extends Composite {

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
    private Label selectionLabel;
    private Label detailsLabel;
    private Label statusLabel;

    private boolean applyingSceneChange;
    private Color selectedColor;
    private Color hiddenColor;

    /** Whether a refresh is already waiting in the queue, so a burst of changes costs one. */
    private final AtomicBoolean refreshQueued = new AtomicBoolean();

    /**
     * Whether the queued refresh has to walk the tree. Only a change that cannot alter a row leaves it
     * out, so a burst that contains one is still walked in full.
     */
    private volatile boolean treeRefreshNeeded;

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
        changeListener = this::onSceneChange;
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

    // ---------------------------------------------------------------- keeping in step

    /**
     * Decides what a change coming from the scene owes this panel, and queues it once.
     *
     * <p>A drag in Move mode announces a change per mouse-move event, and a file load announces one per
     * node. Refreshing per announcement would rebuild the rows several times inside a single frame, which
     * is what makes such a drag stutter rather than follow the hand, so a burst is collapsed into one
     * refresh the way {@link Viewer3DPanel} collapses a burst into one frame.</p>
     *
     * <p>A transform is the exception worth making on its own: it changes no row's text, check mark or
     * colour, so it only has to re-read the lines above the tree. The tree is still walked for every other
     * kind of change, and for a burst that holds even one of them.</p>
     */
    private void onSceneChange(RenderScene.Change change) {
        if (isDisposed()) {
            return;
        }
        if (change.kind() != RenderScene.Change.Kind.TRANSFORM) {
            treeRefreshNeeded = true;
        }
        if (!refreshQueued.compareAndSet(false, true)) {
            return;
        }
        getDisplay().asyncExec(() -> {
            refreshQueued.set(false);
            boolean walkTree = treeRefreshNeeded;
            treeRefreshNeeded = false;
            if (walkTree) {
                refresh();
            } else {
                refreshSummary();
            }
        });
    }

    /** Re-reads the three lines above and below the tree, which is all a transform can change. */
    private void refreshSummary() {
        if (isDisposed()) {
            return;
        }
        RenderSceneNode selected = scene.selectedNode();
        int picked = scene.selectionSize();
        selectionLabel.setText(picked == 0 ? "No node selected"
                : picked == 1 ? selected.label()
                : picked + " elements selected");
        int edits = scene.editCount();
        statusLabel.setText(edits == 0 ? "No edits" : edits + (edits == 1 ? " edited node" : " edited nodes"));
    }

    private void refresh() {
        if (isDisposed()) {
            return;
        }
        refreshSummary();
        RenderSceneNode selected = scene.selectedNode();
        String details = selected == null ? " " : detailsFor(selected);
        detailsLabel.setText(details);
        // The label shows two lines at most, so the whole description goes on the tooltip.
        detailsLabel.setToolTipText(selected == null ? null : details);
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
