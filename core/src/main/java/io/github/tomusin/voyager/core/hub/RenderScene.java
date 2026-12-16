package io.github.tomusin.voyager.core.hub;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

import io.github.tomusin.voyager.core.Light;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.NodeId;
import io.github.tomusin.voyager.core.NodeKind;
import io.github.tomusin.voyager.core.NodeMaterial;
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
 *
 * <p>Because several panels read one scene - a tree on the left, a renderer on the right - the scene
 * also tells its {@link #addListener(Consumer) listeners} when something they display changed, so
 * each panel refreshes itself instead of having to know which other panel caused the change.</p>
 */
public final class RenderScene {
    /**
     * What changed. A listener decides what to do with it: a tree redraws a row, a renderer asks for
     * another frame, a status line counts the edits again.
     *
     * @param kind which kind of change happened
     * @param node the node affected, or {@code null} when the change covers the whole scene
     */
    public record Change(Kind kind, RenderSceneNode node) {
        public enum Kind {
            /** The selection moved, to a node or to nothing. */
            SELECTION,
            /** A node became visible or hidden, through an edit or through a change in the file. */
            VISIBILITY,
            /** A node's draw transform changed, through an edit or through a change in the file. */
            TRANSFORM,
            /** Edits were dropped from every node of every session. */
            EDITS_DISCARDED,
            /** The whole scene draws differently: the {@link RenderScene#orientation()} changed. */
            ORIENTATION,
            /** The whole scene draws differently: the {@link RenderScene#modelScale()} changed. */
            SCALE,
            /** The scene's {@link RenderScene#lights()} changed, or how many of them are evaluated. */
            LIGHTS
        }
    }

    /**
     * How many lights a frame evaluates unless the host says otherwise.
     *
     * <p>Eight is the number the shader's uniform arrays are sized for; {@link #setMaxLights(int)} can
     * lower it to zero (no registered light contributes, and the built-in look comes back) or raise it
     * to {@link #MAX_EVALUATED_LIGHTS}. Anything above that is refused rather than silently clamped,
     * because a host that asked for twenty and got eight would spend a long time hunting for the
     * missing twelve.</p>
     */
    public static final int DEFAULT_MAX_LIGHTS = 8;

    /** The largest {@link #setMaxLights(int)} accepts. The shader's arrays are this size. */
    public static final int MAX_EVALUATED_LIGHTS = 16;

    /**
     * Which way the thing a file models stands in the world it was modelled in.
     *
     * <p>CAD authors disagree: a JT file written by a Z-up modeller stores the height of the part in
     * z, and drawing it with world +Y up hangs it upside down. Choosing the axis here turns the scene
     * by the matrix that brings that axis to +Y, which is the only thing a viewer can do about it —
     * the file itself carries no answer unless it stores an upright matrix, which most do not.</p>
     */
    public enum UpAxis {
        /** World +Y is up: what a viewer draws without turning anything. */
        Y("Y up", Matrix4x4f.IDENTITY),
        /** World -Y is up: the same part turned over. */
        NEGATIVE_Y("Y down", Matrix4x4f.rotationX(180.0f)),
        /** World +Z is up, the usual convention for a CAD model. */
        Z("Z up", Matrix4x4f.rotationX(-90.0f)),
        /** World -Z is up. */
        NEGATIVE_Z("Z down", Matrix4x4f.rotationX(90.0f));

        private final String label;
        private final Matrix4x4f orientation;

        UpAxis(String label, Matrix4x4f orientation) {
            this.label = label;
            this.orientation = orientation;
        }

        /** Human-readable name for a picker. */
        public String label() {
            return label;
        }

        /** The matrix that brings this axis to world +Y. */
        public Matrix4x4f orientation() {
            return orientation;
        }

        /** The same axis taken the other way round, which is what "flip upside down" means. */
        public UpAxis opposite() {
            return switch (this) {
                case Y -> NEGATIVE_Y;
                case NEGATIVE_Y -> Y;
                case Z -> NEGATIVE_Z;
                case NEGATIVE_Z -> Z;
            };
        }
    }

    private final List<SceneSession> sessions;
    private final List<RenderSceneNode> roots;
    private final List<Consumer<Change>> listeners = new CopyOnWriteArrayList<>();
    private RenderSceneNode selectedNode;
    private Matrix4x4f orientation = Matrix4x4f.IDENTITY;
    private float modelScale = 1.0f;

    /**
     * Every light the scene knows about. Unlimited: the renderer decides per frame which of them
     * reach the picture. Empty by default, which is what keeps the built-in two-light look.
     */
    private List<Light> lights = List.of();

    /** How many of {@link #lights} a frame may evaluate. Between 0 and {@link #MAX_EVALUATED_LIGHTS}. */
    private int maxLights = DEFAULT_MAX_LIGHTS;

    /**
     * Next node id to hand out. Monotonic for the life of the scene and never reused, so an id kept by
     * a host for a node that has gone away resolves to nothing rather than to a different part.
     */
    private long nextNodeId = 1L;

    // Identity indexes, built on first use and kept in step by assignHostId/assignPathId. The tree
    // itself is fixed once the scene is built, so these never have to be rebuilt behind a query.
    private Map<Long, RenderSceneNode> nodesById;
    private Map<String, RenderSceneNode> nodesByHostId;
    private Map<String, RenderSceneNode> nodesByPathId;
    private Map<String, List<RenderSceneNode>> nodesByName;

    private RenderScene(List<SceneSession> sessions) {
        this.sessions = List.copyOf(sessions);
        this.roots = new ArrayList<>();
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
        // The scene exists before its nodes do, because every node needs to know the scene it belongs
        // to in order to report a change to it.
        RenderScene scene = new RenderScene(sources);
        for (SceneSession source : sources) {
            Set<Integer> instanced = instanceTargetIds(source);
            // One tessellation per hub node, shared by every place the tree reaches it, so a part
            // instanced forty times uploads once.
            Map<NodeId, RenderMesh> meshes = new HashMap<>();
            for (SceneNode sourceRoot : source.roots()) {
                if (!isSceneGraphNode(sourceRoot) || instanced.contains(sourceRoot.objectId())) {
                    continue;
                }
                // The scene's own orientation is folded in where a node is read rather than here, so
                // changing it never has to rebuild the tree or disturb the selection.
                scene.roots.add(buildNode(scene, source, sourceRoot, meshes, new HashSet<>(),
                        Matrix4x4f.IDENTITY, null));
            }
        }
        return scene;
    }

    /**
     * Whether a hub node belongs to the graph a person reads.
     *
     * <p>The reader makes a node out of every element record it parses, so a hub read from a JT file
     * also holds the property atoms, materials and transform attributes attached to that graph. They
     * answer questions about a node; they are not nodes of it, and a tree that listed them would show
     * thousands of rows of metadata beside the assembly. {@code JtSceneWriter} applies the same rule
     * when it writes a file back out.</p>
     */
    private static boolean isSceneGraphNode(SceneNode node) {
        return node.kind() != NodeKind.ATTRIBUTE;
    }

    /**
     * The object ids that at least one instance of this session points at.
     *
     * <p>A JT file keeps a part definition outside the assembly and hangs an instance off the
     * assembly for each copy. The reader has no edge to follow from the instance to the part, so the
     * part is left with no parent and appears as a root of its own. Showing it there would draw an
     * unplaced copy of every part at the origin next to the copies the instances place, so a part that
     * is instanced is shown only through its instances.</p>
     */
    private static Set<Integer> instanceTargetIds(SceneSession session) {
        Set<Integer> targets = new HashSet<>();
        for (SceneNode node : session.nodes()) {
            SceneNode target = node.instanceTarget();
            if (target != null) {
                targets.add(target.objectId());
            }
        }
        return targets;
    }

    /** The sessions this scene was projected from, in the order their trees appear in {@link #roots()}. */
    public List<SceneSession> sessions() {
        return sessions;
    }

    public List<RenderSceneNode> roots() {
        return List.copyOf(roots);
    }

    /**
     * Subscribes to {@link Change}s. The listener runs on the thread that made the change, which for
     * a viewer is the single UI thread that owns the scene, so a panel can touch its widgets directly.
     *
     * <p>A listener must only read the scene and update what it displays; mutating the scene from a
     * listener re-enters the code that is notifying it.</p>
     */
    public void addListener(Consumer<Change> listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
    }

    /** Unsubscribes a listener. Doing this for one that was never added changes nothing. */
    public void removeListener(Consumer<Change> listener) {
        listeners.remove(listener);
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

    /**
     * Hands out the next of Voyager's own node handles. Called by every {@link RenderSceneNode} as it
     * is constructed, so no node can be built without one and no two nodes in a scene share one.
     */
    long mintNodeId() {
        return nextNodeId++;
    }

    /**
     * The node Voyager gave this handle to, if it is still in the scene.
     *
     * <p>Ids are scene-scoped: another scene may well have the same id for a different part, and an id
     * for a node that has left this scene stays unresolvable forever rather than being reissued.</p>
     */
    public synchronized Optional<RenderSceneNode> nodeById(long nodeId) {
        return Optional.ofNullable(indexById().get(nodeId));
    }

    /** The node carrying this host id, if one does. Exact match; see {@link #setHostId}. */
    public synchronized Optional<RenderSceneNode> nodeByHostId(String hostId) {
        return Optional.ofNullable(indexByHostId().get(requireId(hostId, "hostId")));
    }

    /** The node carrying this concatenated id, if one does. Exact match, never a prefix; see {@link #setPathId}. */
    public synchronized Optional<RenderSceneNode> nodeByPathId(String pathId) {
        return Optional.ofNullable(indexByPathId().get(requireId(pathId, "pathId")));
    }

    /**
     * The nodes whose name matches, exact matches first in tree order, then the nodes whose name merely
     * contains {@code name}, also in tree order.
     *
     * <p>Names are not unique in a CAD file - an assembly of ten identical nuts has ten rows all called
     * "NUT" - so a host that needs one specific part selects by {@link #nodeByPathId} instead. The
     * contains pass is there for a host whose own search box types partial words; it costs one scan of
     * the name index, not a rebuild of it.</p>
     */
    public synchronized List<RenderSceneNode> nodesByName(String name) {
        String wanted = requireId(name, "name");
        List<RenderSceneNode> exact = indexByName().get(wanted);
        List<RenderSceneNode> matches = new ArrayList<>(exact == null ? List.of() : exact);
        for (Map.Entry<String, List<RenderSceneNode>> entry : indexByName().entrySet()) {
            if (!entry.getKey().equals(wanted) && entry.getKey().contains(wanted)) {
                matches.addAll(entry.getValue());
            }
        }
        return matches;
    }

    /**
     * Records the host's own id for a node, so a later query - or a later import of the same part - can
     * find it. {@code null} removes the id.
     *
     * <p>The string is opaque to Voyager: stored, indexed and returned byte for byte, never trimmed or
     * normalised. Two nodes in one scene are not allowed the same id; that is reported rather than
     * silently shadowing the first, because a shadowed id would quietly make half the host's selections
     * address the wrong part.</p>
     */
    public synchronized void setHostId(RenderSceneNode node, String hostId) {
        Objects.requireNonNull(node, "node");
        RenderSceneNode holder = Objects.requireNonNull(indexById(), "nodeId index").get(node.nodeId());
        if (holder != node) {
            throw new IllegalArgumentException("Node " + node.nodeId() + " does not belong to this scene");
        }
        Map<String, RenderSceneNode> index = indexByHostId();
        String previous = node.hostId();
        if (previous != null) {
            index.remove(previous, node);
        }
        if (hostId == null) {
            node.setHostId(null);
            return;
        }
        RenderSceneNode owner = index.get(hostId);
        if (owner != null && owner != node) {
            throw new IllegalArgumentException("Host id \"" + hostId + "\" is already on node " + owner.nodeId());
        }
        node.setHostId(hostId);
        index.put(hostId, node);
    }

    /**
     * Records the host's concatenated path id for a node. {@code null}
     * removes it. Stored byte for byte and never re-derived, and duplicates are rejected the same way
     * {@link #setHostId} rejects them.
     */
    public synchronized void setPathId(RenderSceneNode node, String pathId) {
        Objects.requireNonNull(node, "node");
        RenderSceneNode holder = Objects.requireNonNull(indexById(), "nodeId index").get(node.nodeId());
        if (holder != node) {
            throw new IllegalArgumentException("Node " + node.nodeId() + " does not belong to this scene");
        }
        Map<String, RenderSceneNode> index = indexByPathId();
        String previous = node.pathId();
        if (previous != null) {
            index.remove(previous, node);
        }
        if (pathId == null) {
            node.setPathId(null);
            return;
        }
        RenderSceneNode owner = index.get(pathId);
        if (owner != null && owner != node) {
            throw new IllegalArgumentException("Path id \"" + pathId + "\" is already on node " + owner.nodeId());
        }
        node.setPathId(pathId);
        index.put(pathId, node);
    }

    /** Selects the node with this host id. Returns false, leaving the selection alone, when none has it. */
    public synchronized boolean selectByHostId(String hostId) {
        Optional<RenderSceneNode> node = nodeByHostId(hostId);
        node.ifPresent(this::select);
        return node.isPresent();
    }

    /** Selects the node with this concatenated id. Returns false, leaving the selection alone, when none has it. */
    public synchronized boolean selectByPathId(String pathId) {
        Optional<RenderSceneNode> node = nodeByPathId(pathId);
        node.ifPresent(this::select);
        return node.isPresent();
    }

    /**
     * Selects the first node {@link #nodesByName} would return. Returns false, leaving the selection
     * alone, when no node matches.
     */
    public synchronized boolean selectByName(String name) {
        List<RenderSceneNode> matches = nodesByName(name);
        if (matches.isEmpty()) {
            return false;
        }
        select(matches.get(0));
        return true;
    }

    private static String requireId(String id, String what) {
        Objects.requireNonNull(id, what);
        return id;
    }

    private Map<Long, RenderSceneNode> indexById() {
        if (nodesById == null) {
            Map<Long, RenderSceneNode> index = new HashMap<>();
            for (RenderSceneNode node : nodes()) {
                index.put(node.nodeId(), node);
            }
            nodesById = index;
        }
        return nodesById;
    }

    private Map<String, RenderSceneNode> indexByHostId() {
        if (nodesByHostId == null) {
            Map<String, RenderSceneNode> index = new HashMap<>();
            for (RenderSceneNode node : nodes()) {
                if (node.hostId() != null) {
                    index.put(node.hostId(), node);
                }
            }
            nodesByHostId = index;
        }
        return nodesByHostId;
    }

    private Map<String, RenderSceneNode> indexByPathId() {
        if (nodesByPathId == null) {
            Map<String, RenderSceneNode> index = new HashMap<>();
            for (RenderSceneNode node : nodes()) {
                if (node.pathId() != null) {
                    index.put(node.pathId(), node);
                }
            }
            nodesByPathId = index;
        }
        return nodesByPathId;
    }

    private Map<String, List<RenderSceneNode>> indexByName() {
        if (nodesByName == null) {
            // LinkedHashMap so the partial-match pass below walks the names in tree order too.
            Map<String, List<RenderSceneNode>> index = new LinkedHashMap<>();
            // Tree order, so the first match of a repeated name is the first one a tree would show.
            for (RenderSceneNode node : nodes()) {
                String name = node.name();
                if (name != null) {
                    index.computeIfAbsent(name, key -> new ArrayList<>()).add(node);
                }
            }
            nodesByName = index;
        }
        return nodesByName;
    }

    public void select(RenderSceneNode node) {
        if (selectedNode == node) {
            return;
        }
        if (selectedNode != null) {
            selectedNode.setSelected(false);
        }
        selectedNode = node;
        if (selectedNode != null) {
            selectedNode.setSelected(true);
        }
        notifyListeners(new Change(Change.Kind.SELECTION, node));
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
        notifyListeners(new Change(Change.Kind.TRANSFORM, selectedNode));
    }

    /**
     * Drops every edit on the selected node, restoring what the file says. An edit can be a hide or a
     * move, and clearing one may undo either, so both kinds are announced.
     */
    public synchronized void resetSelected() {
        if (selectedNode == null) {
            return;
        }
        selectedNode.session().clearEdit(selectedNode.sourceNode().id());
        notifyListeners(new Change(Change.Kind.VISIBILITY, selectedNode));
        notifyListeners(new Change(Change.Kind.TRANSFORM, selectedNode));
    }

    /** Drops the edits on every node of every session in the scene. */
    public synchronized void discardAllEdits() {
        for (SceneSession session : sessions) {
            session.discardEdits();
        }
        notifyListeners(new Change(Change.Kind.EDITS_DISCARDED, null));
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

    /**
     * How the whole scene is turned on the way to the screen: {@link Matrix4x4f#IDENTITY} unless
     * someone says otherwise.
     *
     * <p>A JT file says where its parts sit relative to each other; it does not say which way the
     * thing being modelled stands in the world. The file's own up axis is a convention of whoever
     * modelled it, and a viewer that draws world +Y up will hang an assembly modelled Z-up upside
     * down. This matrix is where that convention is settled: it is applied to every node, above the
     * transforms the file stores and below nothing else.</p>
     *
     * <p>It belongs to the scene rather than to the camera because it is a statement about the model,
     * not about where the eye is: orbiting afterwards still orbits the turned model, and a host that
     * knows its files are Z-up can set it once per file. It is deliberately not applied to what an
     * export writes out — {@link RenderSceneNode#fileDisplayTransform()} and the session's transforms
     * stay exactly as the file has them.</p>
     */
    public synchronized Matrix4x4f orientation() {
        return orientation;
    }

    /**
     * Turns the whole scene, and tells the listeners. Passing {@link Matrix4x4f#IDENTITY} draws the
     * file exactly as it stores itself.
     */
    public synchronized void setOrientation(Matrix4x4f orientation) {
        Matrix4x4f wanted = Objects.requireNonNull(orientation, "orientation");
        if (wanted.equals(this.orientation)) {
            return;
        }
        this.orientation = wanted;
        notifyListeners(new Change(Change.Kind.ORIENTATION, null));
    }

    /**
     * The {@link UpAxis} the scene is drawn with, or null when the orientation is a turn the picker
     * does not offer.
     */
    public synchronized UpAxis upAxis() {
        for (UpAxis axis : UpAxis.values()) {
            if (axis.orientation().equals(orientation)) {
                return axis;
            }
        }
        return null;
    }

    /** Chooses one of the four offered axes. Equivalent to {@code setOrientation(axis.orientation())}. */
    public synchronized void setUpAxis(UpAxis axis) {
        setOrientation(Objects.requireNonNull(axis, "axis").orientation());
    }

    /**
     * Hands the model over: the top becomes the bottom. For any of the four offered axes this is
     * exactly that axis taken the other way round; for an orientation a host set by hand it is a turn
     * of 180 degrees about the world x axis.
     */
    public synchronized void flipUpsideDown() {
        UpAxis axis = upAxis();
        setOrientation(axis == null
                ? Matrix4x4f.rotationX(180.0f).multiply(orientation)
                : axis.opposite().orientation());
    }

    /**
     * How file coordinates become scene coordinates: 1.0 unless someone says otherwise.
     *
     * <p>A JT file carries bare numbers and does not reliably declare what they mean, so Voyager does
     * not guess: it draws in <em>millimetres</em> and interprets a file's numbers through this one
     * multiplier. A host that knows its files are metres sets {@code 1000.0f} - or writes
     * {@link io.github.tomusin.voyager.core.Units#METRE}{@code .factorTo(Units.MILLIMETRE)} - once per
     * file, and every length afterwards means millimetres.</p>
     *
     * <p>Every coordinate that crosses to or from a host is in <em>scene units</em>, meaning file units
     * multiplied by this scale: camera pose, light positions, pick results, bounds, and the framing of
     * {@link #modelTransform(RenderSceneNode)}. The scale is a transform, never a data edit:
     * {@link RenderSceneNode#fileDisplayTransform()} and what a session exports stay exactly as the
     * file has them, so a file imported at {@code 1000.0f} exports byte for byte as one imported at
     * {@code 1.0f}.</p>
     *
     * <p>Float32 vertex and depth precision is comfortable while a model's extent sits roughly between
     * 1e-3 and 1e6. A scale that pushes it outside that range brings back z-fighting and vertex wobble;
     * the camera's near and far planes track the extent, so they cannot rescue a badly chosen scale.</p>
     */
    public synchronized float modelScale() {
        return modelScale;
    }

    /**
     * Says what a file's numbers mean, and tells the listeners. Passing 1.0 draws the file's numbers
     * as millimetres.
     *
     * @throws IllegalArgumentException if {@code scale} is not a positive finite number
     */
    public synchronized void setModelScale(float scale) {
        if (!(scale > 0.0f) || Float.isInfinite(scale)) {
            throw new IllegalArgumentException("model scale must be a positive finite number, was " + scale);
        }
        if (scale == this.modelScale) {
            return;
        }
        this.modelScale = scale;
        notifyListeners(new Change(Change.Kind.SCALE, null));
    }

    /**
     * Every light the scene knows about, in the order they were registered.
     *
     * <p>Empty by default. An empty list is not "no light": the renderer keeps the two-light studio
     * look it has always had, which is what makes a scene without lights render exactly as it did
     * before lights existed. See {@link #setLights(List)}.</p>
     */
    public synchronized List<Light> lights() {
        return lights;
    }

    /**
     * Replaces the scene's lights and tells the listeners.
     *
     * <p>Any number of lights may be registered — a file with five hundred lamps reads in fine. At most
     * {@link #maxLights()} of them contribute to a frame, and <b>which</b> ones is decided every frame
     * by distance from the middle of what is being drawn, with every directional light always
     * included. A host that expects all five hundred to be visibly present is asking something a
     * per-fragment forward renderer cannot do, and needs baked ambient light or light probes instead.</p>
     *
     * <p>Passing an empty list goes back to the built-in look rather than to a black scene.</p>
     *
     * @throws NullPointerException if {@code lights} or any element of it is null
     */
    public synchronized void setLights(List<Light> lights) {
        Objects.requireNonNull(lights, "lights");
        Light[] copy = lights.toArray(new Light[0]);
        for (Light light : copy) {
            Objects.requireNonNull(light, "a null light in the list");
        }
        this.lights = List.of(copy);
        notifyListeners(new Change(Change.Kind.LIGHTS, null));
    }

    /** How many of {@link #lights()} a frame evaluates. Between 0 and {@link #MAX_EVALUATED_LIGHTS}. */
    public synchronized int maxLights() {
        return maxLights;
    }

    /**
     * Says how many lights a frame evaluates, and tells the listeners.
     *
     * <p>Zero means no registered light contributes and the built-in two-light look comes back. The
     * shader's arrays are sized for {@link #MAX_EVALUATED_LIGHTS}, so raising the cap to that number
     * costs shader work per fragment, not a recompile.</p>
     *
     * @throws IllegalArgumentException if {@code maxLights} is negative or above
     *                                  {@link #MAX_EVALUATED_LIGHTS}
     */
    public synchronized void setMaxLights(int maxLights) {
        if (maxLights < 0 || maxLights > MAX_EVALUATED_LIGHTS) {
            throw new IllegalArgumentException("max lights must be between 0 and " + MAX_EVALUATED_LIGHTS
                    + ", was " + maxLights);
        }
        if (maxLights == this.maxLights) {
            return;
        }
        this.maxLights = maxLights;
        notifyListeners(new Change(Change.Kind.LIGHTS, null));
    }

    /**
     * Tells the listeners that something they display changed.
     *
     * <p>Everything a scene or a node does to itself is announced already. A host that edits the
     * underlying {@link SceneSession} directly - restoring a saved state, applying a batch of moves -
     * calls this so the panels catch up.</p>
     */
    public void announce(Change change) {
        notifyListeners(Objects.requireNonNull(change, "change"));
    }

    private void notifyListeners(Change change) {
        for (Consumer<Change> listener : listeners) {
            listener.accept(change);
        }
    }

    /**
     * Builds one node of the display tree, its subtree, and the transform its mesh draws with.
     *
     * <p>{@code path} holds the object ids already on the way down. The reader links whatever a file
     * claims, so a corrupt or self-referencing file can point an instance at its own ancestor; the
     * guard stops the walk there instead of recursing until the stack runs out.</p>
     *
     * @param inheritedMaterial the nearest material above this node, null when none was found yet
     */
    private static RenderSceneNode buildNode(RenderScene scene, SceneSession session, SceneNode sourceNode,
            Map<NodeId, RenderMesh> meshes, Set<Integer> path, Matrix4x4f parentWorld,
            NodeMaterial inheritedMaterial) {
        path.add(sourceNode.objectId());
        // Composed along the path this node is reached by, not read from the snapshot: the snapshot
        // stores one world matrix per node, and a part instanced in forty places needs forty.
        Matrix4x4f world = parentWorld.multiply(sourceNode.localTransform());
        // A JT file colours the instance, not the shape it instances, so the nearest material going
        // up the display path wins and the shape's own attribute is only a fallback.
        NodeMaterial resolved = sourceNode.material() != null ? sourceNode.material() : inheritedMaterial;
        RenderMesh mesh = meshes.computeIfAbsent(sourceNode.id(), id -> decodeMesh(sourceNode));
        RenderSceneNode renderNode = new RenderSceneNode(scene, session, sourceNode, mesh, world,
                resolved == null ? NodeMaterial.DEFAULT : resolved);

        for (SceneNode sourceChild : sourceNode.children()) {
            if (isSceneGraphNode(sourceChild) && !path.contains(sourceChild.objectId())) {
                renderNode.addChild(buildNode(scene, session, sourceChild, meshes, path, world, resolved));
            }
        }
        // The instance's own placement is the transform just composed, so hanging the target's
        // subtree here is what puts a repeated part where the file says it sits.
        SceneNode target = sourceNode.instanceTarget();
        if (target != null && !path.contains(target.objectId())) {
            renderNode.addChild(buildNode(scene, session, target, meshes, path, world, resolved));
        }
        path.remove(sourceNode.objectId());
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
