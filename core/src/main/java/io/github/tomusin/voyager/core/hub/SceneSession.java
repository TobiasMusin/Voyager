package io.github.tomusin.voyager.core.hub;

import io.github.tomusin.voyager.core.Attributes;
import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.LodSelector;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.MetadataStore;
import io.github.tomusin.voyager.core.NodeEditPatch;
import io.github.tomusin.voyager.core.NodeHandle;
import io.github.tomusin.voyager.core.NodeId;
import io.github.tomusin.voyager.core.NodeKind;
import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.NodeShading;
import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.core.geometry.MeshView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A {@link JtSnapshot} plus the edits a user has made on top of it.
 *
 * <p>This is the object a viewer, an exporter or an editor is handed: the hub of the architecture.
 * The snapshot stays exactly as the file describes it and is never copied, so several sessions can
 * share one decoded file, and closing a session leaves the snapshot untouched and reusable. What
 * the user changes lives in a small side table ({@link EditOverlay}) keyed by node index, so
 * hiding one node of a 100 000-node assembly costs one entry rather than a second scene graph.
 *
 * <p>Every handle this session hands out is a {@link SceneNode}, which answers the same questions
 * as {@link NodeHandle} but consults the overlay first. Consumers that draw or export should go
 * through a session rather than reading the snapshot directly, otherwise they silently ignore what
 * the user did.
 *
 * <p>Not thread-safe: a session belongs to the thread that owns the scene. The underlying snapshot
 * is still safe to read from other threads through its own handles.
 */
public final class SceneSession {

    private final JtSnapshot snapshot;
    private final EditOverlay overlay = new EditOverlay();

    private SceneSession(JtSnapshot snapshot) {
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
    }

    /** A session over a snapshot, with no edits yet. */
    public static SceneSession of(JtSnapshot snapshot) {
        return new SceneSession(snapshot);
    }

    /** The snapshot behind this session. It is never modified by the session. */
    public JtSnapshot snapshot() {
        return snapshot;
    }

    // --- edits -------------------------------------------------------------------------------

    /**
     * Hide or show a node. This is on top of the file's own ignore flag: a node the file hid stays
     * hidden however often it is shown here. Hiding a node hides everything below it.
     */
    public void setHidden(NodeId id, boolean hidden) {
        overlay.setHidden(id.index(), hidden);
    }

    /** Whether the user hid this node, ignoring what the file says. */
    public boolean isEditedHidden(NodeId id) {
        return overlay.isHidden(id.index());
    }

    /**
     * Move a node. The matrix is a delta applied on top of the transform the file gives the node,
     * which keeps the edit reversible: setting it back to the identity restores the file's pose.
     */
    public void setTransform(NodeId id, Matrix4x4f delta) {
        overlay.setTransform(id.index(), delta);
    }

    /** The user's transform delta for a node, or null when it keeps the file's pose. */
    public Matrix4x4f editTransform(NodeId id) {
        return overlay.transform(id.index());
    }

    /** Replace a node's editor tags (selection state, annotations, colours: whatever the UI needs). */
    public void setTags(NodeId id, String[] tags) {
        overlay.setTags(id.index(), tags);
    }

    /** A node's editor tags, or null when it has none. */
    public String[] tags(NodeId id) {
        return overlay.tags(id.index());
    }

    /** Forget every edit of a node, returning it to exactly what the file says. */
    public void clearEdit(NodeId id) {
        overlay.clear(id.index());
    }

    /** How many nodes carry an edit. */
    public int editCount() {
        return overlay.size();
    }

    /**
     * The edits of this session folded into the values a JT file would store.
     *
     * <p>A session keeps a reversible delta on top of the file. A file has no
     * "on top of", so each delta is baked here into the absolute value the node
     * element should carry, keyed by the node's object id.
     *
     * @return one patch per edited node, empty when nothing was edited
     */
    public Map<Integer, NodeEditPatch> nodeEditPatches() {
        if (overlay.isEmpty()) {
            return Map.of();
        }
        Map<Integer, NodeEditPatch> patches = new HashMap<>();
        overlay.forEach((edit, index) -> {
            NodeHandle node = snapshot.node(new NodeId(index));
            Matrix4x4f local = edit.transform() == null
                    ? null
                    : node.localTransform().multiply(edit.transform());
            patches.put(node.objectId(), new NodeEditPatch(edit.hidden(), local));
        });
        return patches;
    }

    /** Forget every edit at once, returning the scene to exactly what the file says. */
    public void discardEdits() {
        overlay.clearAll();
    }

    /**
     * True when neither the node nor any of its ancestors carries a user hide. The file's own ignore
     * flag is already pushed down the tree at freeze time, so only the sparse overlay needs walking.
     * A hide therefore behaves exactly like the file's: it reaches the whole subtree, and showing a
     * node cannot undo an ancestor's hide.
     */
    boolean visibleByEdits(NodeHandle handle) {
        NodeId id = handle.id();
        // A well-formed snapshot is a tree, so the chain is at most nodeCount() links long. Counting
        // the steps keeps a file that links a node into its own ancestor from spinning here forever:
        // a hide anywhere on the chain is still seen on the first lap, and a chain that never ends
        // is treated as unhidden.
        for (int steps = Math.max(snapshot.nodeCount(), 1); steps > 0; steps--) {
            if (overlay.isHidden(id.index())) {
                return false;
            }
            NodeHandle parent = snapshot.parent(id);
            if (parent == null) {
                return true;
            }
            id = parent.id();
        }
        return true;
    }

    // --- handles -----------------------------------------------------------------------------

    public SceneNode root() {
        NodeHandle handle = snapshot.root();
        return handle == null ? null : node(handle.id());
    }

    public List<SceneNode> roots() {
        List<SceneNode> out = new ArrayList<>();
        for (NodeHandle handle : snapshot.roots()) {
            out.add(new SceneNode(this, handle));
        }
        return out;
    }

    public SceneNode node(NodeId id) {
        return new SceneNode(this, snapshot.node(id));
    }

    public SceneNode byObjectId(int objectId) {
        NodeHandle handle = snapshot.byObjectId(objectId);
        return handle == null ? null : new SceneNode(this, handle);
    }

    /** Every node in ID order, edited or not. */
    public List<SceneNode> nodes() {
        List<SceneNode> out = new ArrayList<>();
        for (NodeHandle handle : snapshot.nodes()) {
            out.add(new SceneNode(this, handle));
        }
        return out;
    }

    /**
     * The draw list: every node that is visible, in preorder, with hidden subtrees left out. This
     * is what a renderer iterates and what an export walks, so hiding a node removes it and its
     * whole subtree from both.
     */
    public List<SceneNode> visibleNodes() {
        List<SceneNode> out = new ArrayList<>();
        for (SceneNode root : roots()) {
            collectVisible(root, out);
        }
        return out;
    }

    private void collectVisible(SceneNode node, List<SceneNode> out) {
        if (!node.visible()) {
            return;
        }
        out.add(node);
        for (SceneNode child : node.children()) {
            collectVisible(child, out);
        }
    }

    /**
     * The tessellations a level-of-detail selection keeps: every visible node whose geometry
     * {@code selection} admits, in depth-first order. This is the draw list to iterate when the
     * scene contains {@code RangeLOD} spans and showing every tier of each would draw the same
     * shape several times over.
     */
    public List<SceneNode> geometryNodes(LodSelector.Selection selection) {
        List<SceneNode> out = new ArrayList<>();
        for (SceneNode root : roots()) {
            LodSelector.collect(root, selection, node -> true, out);
        }
        return out;
    }

    /**
     * The tessellations this session was opened with, i.e. the selection its
     * {@link JtSnapshot#options()} imply.
     */
    public List<SceneNode> geometryNodes() {
        return geometryNodes(LodSelector.Selection.from(snapshot.options()));
    }

    /**
     * The tier roots {@code selection} throws away, i.e. the children of a {@code RangeLOD} span that
     * are not the ones to draw.
     *
     * <p>{@link #geometryNodes} answers what survives a walk that also prunes hidden subtrees, which
     * is what a draw list wants. A consumer that builds a tree of its own &mdash; a display tree that
     * must keep hidden parts so the user can show them again &mdash; needs the discard list instead, so
     * it can leave those subtrees out while keeping everything else exactly as the file has it.</p>
     */
    public List<SceneNode> discardedTiers(LodSelector.Selection selection) {
        List<SceneNode> out = new ArrayList<>();
        for (SceneNode root : roots()) {
            out.addAll(LodSelector.discardedTiers(root, selection));
        }
        return out;
    }

    /** The tiers the selection this session was opened with implies discards. */
    public List<SceneNode> discardedTiers() {
        return discardedTiers(LodSelector.Selection.from(snapshot.options()));
    }

    @Override
    public String toString() {
        return "SceneSession[" + snapshot + ", " + overlay + "]";
    }

    /**
     * A node as the session sees it: the same read API as {@link NodeHandle}, but visibility and
     * transform answer with the user's edits when there are any.
     */
    public static final class SceneNode implements LodSelector.LodNode<SceneNode> {

        private final SceneSession session;
        private final NodeHandle handle;

        SceneNode(SceneSession session, NodeHandle handle) {
            this.session = session;
            this.handle = handle;
        }

        /** The file's view of this node, edits excluded. */
        public NodeHandle fileNode() {
            return handle;
        }

        public NodeId id() {
            return handle.id();
        }

        public int objectId() {
            return handle.objectId();
        }

        public String typeGuid() {
            return handle.typeGuid();
        }

        public String nodeType() {
            return handle.nodeType();
        }

        public NodeKind kind() {
            return handle.kind();
        }

        public String name() {
            return handle.name();
        }

        /**
         * True unless the file hid the node or one of its ancestors, or the user hid it or an
         * ancestor here. Walking the chain keeps a node's answer the same however it is reached, so
         * a scene-graph tree and a flat draw list cannot disagree about a node.
         */
        public boolean visible() {
            return handle.visible() && session.visibleByEdits(handle);
        }

        /** The file's transform for this node, without the user's delta. */
        public Matrix4x4f fileWorldTransform() {
            return handle.worldTransform();
        }

        /**
         * Where this node sits now: the file's world transform with the user's delta applied on
         * top, so dragging a part in a viewer only ever touches the delta.
         */
        public Matrix4x4f worldTransform() {
            Matrix4x4f delta = session.overlay.transform(handle.id().index());
            Matrix4x4f file = handle.worldTransform();
            return delta == null ? file : file.multiply(delta);
        }

        public Matrix4x4f localTransform() {
            return handle.localTransform();
        }

        /**
         * The colour this node carries itself, or null when it has none. Use
         * {@code RenderSceneNode.material()} for the colour a part is actually drawn with, which
         * follows the tree.
         */
        public NodeMaterial material() {
            return handle.material();
        }

        /**
         * The reflection factors this node carries itself, or null when it has none. Resolved down
         * the tree the same way {@code RenderScene} resolves the colour.
         */
        public NodeShading shading() {
            return handle.shading();
        }

        public SceneNode instanceTarget() {
            NodeHandle target = handle.instanceTarget();
            return target == null ? null : new SceneNode(session, target);
        }

        public boolean isInstance() {
            return handle.isInstance();
        }

        public BoundingBox bounds() {
            return handle.bounds();
        }

        public boolean hasGeometry() {
            return handle.hasGeometry();
        }

        public GeometryRef geometry() {
            return handle.geometry();
        }

        public MeshView mesh() {
            return handle.mesh();
        }

        /** Which level of detail this node's tessellation came from; see {@link NodeHandle#lodTier()}. */
        public int lodTier() {
            return handle.lodTier();
        }

        /** The level-of-detail span this node declares, or null when it is not a tier choice point. */
        public LodSelector.LodSpan lodSpan() {
            return handle.lodSpan();
        }

        public Attributes attributes() {
            return handle.attributes();
        }

        public List<MetadataStore.Property> properties() {
            return handle.properties();
        }

        public List<SceneNode> children() {
            List<SceneNode> out = new ArrayList<>();
            for (NodeHandle child : handle.children()) {
                out.add(new SceneNode(session, child));
            }
            return out;
        }

        public SceneNode parent() {
            NodeHandle parent = handle.parent();
            return parent == null ? null : new SceneNode(session, parent);
        }

        public String[] tags() {
            return session.overlay.tags(handle.id().index());
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof SceneNode node && node.session == session
                    && node.handle.equals(handle);
        }

        @Override
        public int hashCode() {
            return handle.hashCode();
        }

        @Override
        public String toString() {
            return handle.toString();
        }
    }
}
