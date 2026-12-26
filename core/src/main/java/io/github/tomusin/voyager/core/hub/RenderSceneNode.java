package io.github.tomusin.voyager.core.hub;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

import io.github.tomusin.voyager.core.JtLayers;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.NodeShading;
import io.github.tomusin.voyager.core.hub.SceneSession.SceneNode;

/**
 * A drawable node: the hub's node, plus the render state a viewer decides at runtime.
 *
 * <p>Structure and geometry come from the hub {@link SceneNode}, and the two edits a viewer makes —
 * hiding a node and moving it — are stored on the {@link SceneSession} rather than here, so what is
 * drawn is exactly what an export writes. This class only tracks selection, and reports to its
 * {@link RenderScene} when a change it makes could be visible somewhere else.</p>
 */
public final class RenderSceneNode {
    private final RenderScene scene;
    private final SceneSession session;
    private final SceneNode sourceNode;
    private final String label;
    private final List<RenderSceneNode> children = new ArrayList<>();
    private final RenderMesh mesh;
    private final Matrix4x4f displayWorldTransform;
    private final NodeMaterial material;
    private final NodeShading shading;
    private final long nodeId;
    private RenderSceneNode parent;
    private volatile boolean selected;
    private volatile boolean layerExcluded;
    private volatile Matrix4x4f pathSpread;
    private String hostId;
    private String pathId;

    RenderSceneNode(RenderScene scene, SceneSession session, SceneNode sourceNode, RenderMesh mesh,
            Matrix4x4f displayWorldTransform, NodeMaterial material, NodeShading shading) {
        this.scene = Objects.requireNonNull(scene, "scene");
        this.session = Objects.requireNonNull(session, "session");
        this.sourceNode = Objects.requireNonNull(sourceNode, "sourceNode");
        this.label = createLabel(sourceNode);
        this.mesh = mesh;
        this.displayWorldTransform = Objects.requireNonNull(displayWorldTransform, "displayWorldTransform");
        this.material = Objects.requireNonNull(material, "material");
        // Never null, unlike the source's own shading: a file that states no material at all still
        // has to draw with a consistent response, so the scene fills in NodeShading.DEFAULT.
        this.shading = Objects.requireNonNull(shading, "shading");
        // Minted here rather than derived: position, path and object id all change or collide, and a
        // handle that silently means a different part is the worst failure a CAD viewer can have.
        this.nodeId = scene.mintNodeId();
    }

    public SceneNode sourceNode() {
        return sourceNode;
    }

    public int objectId() {
        return sourceNode.objectId();
    }

    /**
     * Voyager's own handle for this node: unique within one {@link RenderScene}, stable for the node's
     * lifetime, and never handed to another node even after this one is gone.
     *
     * <p>It is a runtime handle, not a persisted identity - it is re-minted on import, and two scenes
     * may both have node id 7. What survives a save is the host's own {@link #hostId()} and
     * {@link #pathId()}. Use it for picking results, highlighting and anything that has to name this
     * node cheaply and unambiguously while the scene is open.</p>
     */
    public long nodeId() {
        return nodeId;
    }

    /** The node's name as the file stores it, without the {@link #label()} suffix. May be {@code null}. */
    public String name() {
        return sourceNode.name();
    }

    /**
     * The host's own id for this node, or {@code null} when the host has not given it one.
     *
     * <p>Opaque to Voyager: stored, indexed and returned byte for byte. Set it at import time from the
     * host's data so a re-import can reach the same part. See {@link RenderScene#setHostId}.</p>
     */
    public String hostId() {
        return hostId;
    }

    /**
     * The host's concatenated path id for this node, or {@code null} when
     * the node has none.
     *
     * <p>Opaque to Voyager: stored and returned byte for byte, never parsed, split, trimmed or
     * re-derived, because the sibling numbering and the padding spaces inside it are the host's
     * business and a regenerated string would not match the ids the host shows elsewhere.</p>
     */
    public String pathId() {
        return pathId;
    }

    /**
     * Records the host's concatenated id. Only {@link RenderScene#setPathId} may call this: it keeps the
     * scene's index in step and rejects a duplicate, which is the only way a node can change hands.
     */
    void setPathId(String pathId) {
        this.pathId = pathId;
    }

    /** Records the host's own id. Only {@link RenderScene#setHostId} may call this. */
    void setHostId(String hostId) {
        this.hostId = hostId;
    }

    public String nodeType() {
        return sourceNode.nodeType();
    }

    public String label() {
        return label;
    }

    public List<RenderSceneNode> children() {
        return List.copyOf(children);
    }

    public boolean hasGeometry() {
        return mesh != null;
    }

    public RenderMesh mesh() {
        return mesh;
    }

    /** The session this node belongs to; the viewer's edits are recorded on it. */
    public SceneSession session() {
        return session;
    }

    /**
     * The scene this node is part of.
     *
     * <p>A host that was handed a node - by a pick, or by a lookup by id - needs the scene to change
     * anything about it, and the scene is what refuses a node that belongs to a different one.</p>
     */
    public RenderScene scene() {
        return scene;
    }

    public JtLayers layers() {
        var values = new LinkedHashMap<String, String>();
        for (RenderSceneNode n = this; n != null; n = n.parent) {
            JtLayers.collect(values, n.sourceNode.attributes(), n.sourceNode.properties());
        }
        return JtLayers.resolve(values);
    }

    public boolean layerExcluded() {
        return layerExcluded;
    }

    void setLayerExcluded(boolean excluded) {
        layerExcluded = excluded;
    }

    /** Visibility combines the file, layer filter, user edits and displayed ancestors. */
    public boolean visible() {
        // The display path, not the file's parent chain: a part definition sits outside the assembly
        // in a JT file, so hiding the instance that places it has to hide the copy being drawn.
        return !layerExcluded && !scene.occurrenceHidden(this) && sourceNode.visible() && (parent == null || parent.visible());
    }

    /** The node this one is displayed under, or {@code null} for a root of the forest. */
    public RenderSceneNode parent() {
        return parent;
    }

    /**
     * Hides or shows the node by editing the session, so the change also reaches an export. The scene
     * is told, which is what lets a tree and a renderer stay in step with each other.
     */
    public void setVisible(boolean visible) {
        scene.setNodeHidden(this, !visible);
        scene.announce(new RenderScene.Change(RenderScene.Change.Kind.VISIBILITY, this));
    }

    /** True when the node is hidden by a viewer edit rather than by a flag in the file. */
    public boolean hiddenByEdit() {
        return scene.occurrenceHidden(this) || session.isEditedHidden(sourceNode.id());
    }

    /**
     * The matrix the mesh is drawn with: the scene's {@link RenderScene#modelScale()} on top of its
     * {@link RenderScene#orientation()}, on top of the transform this node is displayed under, on top
     * of the viewer's move.
     *
     * <p>The transform is composed along the path this node is displayed under rather than read from
     * the file, because the file stores one world matrix per node while a part reached through several
     * instances draws in several places at once.</p>
     *
     * <p>The scale is a uniform multiplier above everything, so it costs one matrix per node per frame
     * and nothing per vertex, and everything that reads this matrix - bounds, framing, picking - is in
     * scene units automatically.</p>
     */
    public Matrix4x4f modelTransform() {
        Matrix4x4f world = worldWithEdits();
        Matrix4x4f orientation = scene.orientation();
        Matrix4x4f turned = orientation.isIdentity() ? world : orientation.multiply(world);
        float scale = scene.modelScale();
        return scale == 1.0f ? turned : Matrix4x4f.scale(scale).multiply(turned);
    }

    Matrix4x4f worldWithEdits() {
        Matrix4x4f delta = session.editTransform(sourceNode.id());
        Matrix4x4f world = delta == null ? displayWorldTransform : displayWorldTransform.multiply(delta);
        Matrix4x4f spread = pathSpread;
        return spread == null ? world : spread.multiply(world);
    }

    // Children have independent world transforms. Keep travel on the display path, not the
    // shared source mesh, so another instance of the same screw stays where it belongs.
    void setPathSpread(Matrix4x4f shift, boolean includeSelf) {
        if (includeSelf) {
            Matrix4x4f current = pathSpread;
            pathSpread = shift == null || current == null ? shift : current.multiply(shift);
        }
        for (RenderSceneNode child : children) {
            child.setPathSpread(shift, true);
        }
    }

    /** The transform composed from the file alone, without the viewer's move or the scene's orientation. */
    public Matrix4x4f fileDisplayTransform() {
        return displayWorldTransform;
    }

    /**
     * The colour this node's geometry draws with: its own material attribute if it carries one,
     * otherwise the nearest one above it along the path it is displayed under, otherwise
     * {@link NodeMaterial#DEFAULT}.
     *
     * <p>A JT file attaches the material to the instance rather than to the shape, and one shape can
     * be instanced in several places with different colours, so the answer belongs to this node in
     * this position rather than to the mesh.</p>
     */
    public NodeMaterial material() {
        return material;
    }

    /**
     * How this node's geometry reflects light: the file's authored ambient, specular, emission and
     * shininess, inherited the same way {@link #material()} is, or {@link NodeShading#DEFAULT} when the
     * file states no material at all.
     *
     * <p>Kept apart from the colour because the two answer different questions and change for different
     * reasons: a host that repaints a part should not quietly reset how glossy it is.</p>
     */
    public NodeShading shading() {
        return shading;
    }

    public boolean selected() {
        return selected;
    }

    void setSelected(boolean selected) {
        this.selected = selected;
    }

    void addChild(RenderSceneNode child) {
        children.add(Objects.requireNonNull(child, "child"));
        child.parent = this;
    }

    private static String createLabel(SceneNode node) {
        String name = node.name();
        if (name != null && !name.isBlank()) {
            return name + " [" + node.objectId() + "]";
        }
        return node.nodeType() + " [" + node.objectId() + "]";
    }
}
