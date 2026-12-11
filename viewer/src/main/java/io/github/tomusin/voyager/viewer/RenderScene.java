package io.github.tomusin.voyager.viewer;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.hub.SceneSession.SceneNode;
import io.github.tomusin.voyager.core.geometry.MeshView;

/**
 * The viewer's scene: a projection of a {@link SceneSession} plus the state the viewer owns.
 *
 * <p>The hub supplies structure, visibility and geometry. This class mirrors the hub's node tree so
 * the scene-graph window and the camera have something stable to hold on to, and it keeps each
 * node's tessellation next to the node that owns it, so the draw list never has to search for a
 * mesh.</p>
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
                sceneRoots.add(buildNode(sourceRoot));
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

    public void toggleSelectedVisibility() {
        if (selectedNode != null) {
            selectedNode.setVisible(!selectedNode.visible());
        }
    }

    /** Nodes to draw this frame, in tree order; a hidden node prunes its whole subtree. */
    public List<RenderSceneNode> visibleGeometryNodes() {
        List<RenderSceneNode> geometryNodes = new ArrayList<>();
        for (RenderSceneNode root : roots) {
            collectVisibleGeometry(root, geometryNodes);
        }
        return geometryNodes;
    }

    private static RenderSceneNode buildNode(SceneNode sourceNode) {
        RenderSceneNode renderNode = new RenderSceneNode(sourceNode, decodeMesh(sourceNode));
        for (SceneNode sourceChild : sourceNode.children()) {
            renderNode.addChild(buildNode(sourceChild));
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
