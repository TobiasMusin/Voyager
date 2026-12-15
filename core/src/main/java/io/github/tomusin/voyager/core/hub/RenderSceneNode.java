package io.github.tomusin.voyager.core.hub;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.github.tomusin.voyager.core.Matrix4x4f;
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
    private volatile boolean selected;

    RenderSceneNode(RenderScene scene, SceneSession session, SceneNode sourceNode, RenderMesh mesh) {
        this.scene = Objects.requireNonNull(scene, "scene");
        this.session = Objects.requireNonNull(session, "session");
        this.sourceNode = Objects.requireNonNull(sourceNode, "sourceNode");
        this.label = createLabel(sourceNode);
        this.mesh = mesh;
    }

    public SceneNode sourceNode() {
        return sourceNode;
    }

    public int objectId() {
        return sourceNode.objectId();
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

    /** True unless the user hid this node or the file hid it (or either of them hid an ancestor). */
    public boolean visible() {
        return sourceNode.visible();
    }

    /**
     * Hides or shows the node by editing the session, so the change also reaches an export. The scene
     * is told, which is what lets a tree and a renderer stay in step with each other.
     */
    public void setVisible(boolean visible) {
        session.setHidden(sourceNode.id(), !visible);
        scene.announce(new RenderScene.Change(RenderScene.Change.Kind.VISIBILITY, this));
    }

    /** True when the node is hidden by a viewer edit rather than by a flag in the file. */
    public boolean hiddenByEdit() {
        return session.isEditedHidden(sourceNode.id());
    }

    /**
     * The matrix the mesh is drawn with. Mesh vertices are stored in the node's own space, so this
     * is what places them in the scene; it folds the viewer's move on top of the transform the file
     * stores.
     */
    public Matrix4x4f modelTransform() {
        return sourceNode.worldTransform();
    }

    public boolean selected() {
        return selected;
    }

    void setSelected(boolean selected) {
        this.selected = selected;
    }

    void addChild(RenderSceneNode child) {
        children.add(Objects.requireNonNull(child, "child"));
    }

    private static String createLabel(SceneNode node) {
        String name = node.name();
        if (name != null && !name.isBlank()) {
            return name + " [" + node.objectId() + "]";
        }
        return node.nodeType() + " [" + node.objectId() + "]";
    }
}
