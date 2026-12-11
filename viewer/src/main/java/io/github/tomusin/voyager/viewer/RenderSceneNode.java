package io.github.tomusin.voyager.viewer;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.github.tomusin.voyager.core.hub.SceneSession.SceneNode;

/**
 * A viewer-owned node: the hub's node, plus the render state the viewer decides at runtime.
 *
 * <p>Structure and geometry come from the hub {@link SceneNode}; this class only tracks whether the
 * user hid the node and whether it is selected.</p>
 */
public final class RenderSceneNode {
    private final SceneNode sourceNode;
    private final String label;
    private final List<RenderSceneNode> children = new ArrayList<>();
    private final RenderMesh mesh;
    private volatile boolean userVisible = true;
    private volatile boolean selected;

    RenderSceneNode(SceneNode sourceNode, RenderMesh mesh) {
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

    /** True unless the user hid this node or the file hid it (or either of them hid an ancestor). */
    public boolean visible() {
        return userVisible && sourceNode.visible();
    }

    public void setVisible(boolean visible) {
        this.userVisible = visible;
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
