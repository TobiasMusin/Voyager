package io.github.tomusin.voyager.core.hub;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.NodeId;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.hub.SceneSession.SceneNode;

/**
 * A scene ready to draw: a projection of a {@link SceneSession} plus the state a viewer owns.
 *
 * <p>The hub supplies structure, visibility and geometry. This class mirrors the hub's node tree so
 * a scene-graph panel and a camera have something stable to hold on to, and it keeps each node's
 * tessellation next to the node that owns it, so a draw list never has to search for a mesh.</p>
 *
 * <p>It lives in Core rather than in a viewer module because both the Swing tree and an embedded
 * toolkit's tree show the same thing, and neither should have to depend on a windowing toolkit to
 * read a scene.</p>
 */
public final class RenderScene {
    private final List<SceneSession> sessions;
    private final List<RenderSceneNode> roots;
    private RenderSceneNode selectedNode;

    private RenderScene(List<SceneSession> sessions, List<RenderSceneNode> roots) {
        this.sessions = List.copyOf(sessions);
        this.roots = List.copyOf(roots);
    }

    public static RenderScene fromSession(SceneSession source) {
        return fromSessions(List.of(source));
    }

    /**
     * Projects several sessions into one forest, which is how the CLI renders more than one file:
     * each file keeps its own tree, and the viewer draws them side by side.
     */
    public static RenderScene fromSessions(List<SceneSession> sources) {
        Objects.requireNonNull(sources, "sources");
        List<RenderSceneNode> sceneRoots = new ArrayList<>();
        for (SceneSession source : sources) {
            for (SceneNode sourceRoot : source.roots()) {
                sceneRoots.add(buildNode(source, sourceRoot));
            }
        }
        return new RenderScene(sources, sceneRoots);
    }

    /** The sessions this scene was projected from, in the order their trees appear in {@link #roots()}. */
    public List<SceneSession> sessions() {
        return sessions;
    }

    public List<RenderSceneNode> roots() {
        return roots;
    }

    public RenderSceneNode selectedNode() {
        return selectedNode;
    }

    public List<RenderSceneNode> nodes() {
        List<RenderSceneNode> nodes = new ArrayList<>();
        for (RenderSceneNode root : roots) {
            collectNodes(root, nodes);
        }
        return nodes;
    }

    public void select(RenderSceneNode node) {
        if (selectedNode != null) {
            selectedNode.setSelected(false);
        }
        selectedNode = node;
        if (selectedNode != null) {
            selectedNode.setSelected(true);
        }
    }

    public void selectNext(int direction) {
        List<RenderSceneNode> nodes = nodes();
        if (nodes.isEmpty()) {
            select(null);
            return;
        }
        int currentIndex = selectedNode == null ? -1 : nodes.indexOf(selectedNode);
        int nextIndex = Math.floorMod(currentIndex + direction, nodes.size());
        select(nodes.get(nextIndex));
    }

    /**
     * Hides or shows the selected node. The edit lands on the session, so the draw list, the scene
     * tree and a later export all see it.
     */
    public synchronized void toggleSelectedVisibility() {
        if (selectedNode != null) {
            selectedNode.setVisible(!selectedNode.visible());
        }
    }

    /**
     * Slides the selected node (and its subtree) by {@code (dx, dy, dz)} in its own axes. The step
     * composes with the move already recorded for the node, so repeated nudges accumulate, and it
     * never rewrites the matrix the file stores.
     */
    public synchronized void nudgeSelected(float dx, float dy, float dz) {
        if (selectedNode == null) {
            return;
        }
        SceneSession session = selectedNode.session();
        NodeId id = selectedNode.sourceNode().id();
        Matrix4x4f step = Matrix4x4f.translation(dx, dy, dz);
        Matrix4x4f recorded = session.editTransform(id);
        session.setTransform(id, recorded == null ? step : recorded.multiply(step));
    }

    /** Drops every edit on the selected node, restoring what the file says. */
    public synchronized void resetSelected() {
        if (selectedNode != null) {
            selectedNode.session().clearEdit(selectedNode.sourceNode().id());
        }
    }

    /** Drops the edits on every node of every session in the scene. */
    public synchronized void discardAllEdits() {
        for (SceneSession session : sessions) {
            session.discardEdits();
        }
    }

    /** How many nodes carry a viewer edit across the whole scene. */
    public synchronized int editCount() {
        int total = 0;
        for (SceneSession session : sessions) {
            total += session.editCount();
        }
        return total;
    }

    /** Nodes to draw this frame, in tree order; a hidden node prunes its whole subtree. */
    public synchronized List<RenderSceneNode> visibleGeometryNodes() {
        List<RenderSceneNode> geometryNodes = new ArrayList<>();
        for (RenderSceneNode root : roots) {
            collectVisibleGeometry(root, geometryNodes);
        }
        return geometryNodes;
    }

    /**
     * The matrix one node draws with. Read through the scene's monitor because the control window
     * writes edits from the Swing thread while the render loop reads them here.
     */
    public synchronized Matrix4x4f modelTransform(RenderSceneNode node) {
        return node.modelTransform();
    }

    private static RenderSceneNode buildNode(SceneSession session, SceneNode sourceNode) {
        RenderSceneNode renderNode = new RenderSceneNode(session, sourceNode, decodeMesh(sourceNode));
        for (SceneNode sourceChild : sourceNode.children()) {
            renderNode.addChild(buildNode(session, sourceChild));
        }
        return renderNode;
    }

    /**
     * Copies one hub {@link MeshView} into the interleaved layout the driver wants, rejecting a
     * mesh whose stored positions or indices are unusable rather than drawing garbage.
     */
    private static RenderMesh decodeMesh(SceneNode sourceNode) {
        if (!sourceNode.hasGeometry()) {
            return null;
        }
        MeshView mesh = sourceNode.mesh();
        if (mesh == null || !mesh.hasPositions()) {
            return null;
        }
        int vertexCount = mesh.vertexCount();
        int indexCount = mesh.triangleCount();
        if (vertexCount == 0 || indexCount == 0 || indexCount % 3 != 0) {
            return null;
        }
        try {
            float[] positions = new float[vertexCount * 3];
            for (int vertex = 0; vertex < vertexCount; vertex++) {
                float x = mesh.x(vertex);
                float y = mesh.y(vertex);
                float z = mesh.z(vertex);
                if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                    return null;
                }
                positions[vertex * 3] = x;
                positions[vertex * 3 + 1] = y;
                positions[vertex * 3 + 2] = z;
            }
            int[] triangleIndices = new int[indexCount];
            for (int index = 0; index < indexCount; index++) {
                int vertexIndex = mesh.triangle(index);
                if (vertexIndex < 0 || vertexIndex >= vertexCount) {
                    return null;
                }
                triangleIndices[index] = vertexIndex;
            }
            return new RenderMesh(positions, triangleIndices);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static void collectVisibleGeometry(RenderSceneNode node, List<RenderSceneNode> out) {
        if (!node.visible()) {
            return;
        }
        if (node.hasGeometry()) {
            out.add(node);
        }
        for (RenderSceneNode child : node.children()) {
            collectVisibleGeometry(child, out);
        }
    }

    private static void collectNodes(RenderSceneNode node, List<RenderSceneNode> nodes) {
        nodes.add(node);
        for (RenderSceneNode child : node.children()) {
            collectNodes(child, nodes);
        }
    }
}
