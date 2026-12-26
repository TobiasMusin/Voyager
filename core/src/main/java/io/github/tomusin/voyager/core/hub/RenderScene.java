package io.github.tomusin.voyager.core.hub;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Predicate;

import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.JtLayers;
import io.github.tomusin.voyager.core.Light;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.NodeId;
import io.github.tomusin.voyager.core.NodeKind;
import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.NodeShading;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.hub.SceneSession.SceneNode;
import io.github.tomusin.voyager.core.render.AntiAliasing;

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
            LIGHTS,
            /** A {@link RenderScene#setMaterial material override} was set or cleared. */
            MATERIAL,
            /** A {@link RenderScene#setShading shading override} was set or cleared. */
            SHADING,
            /** {@link RenderScene#setInteractionMode what a drag on the canvas does} changed. */
            INTERACTION_MODE,
            /** The whole scene draws with different edges: {@link RenderScene#sampleCount()} changed. */
            ANTI_ALIASING
        }
    }

    /**
     * What a drag on the canvas means, and therefore what a viewer draws to drag with.
     *
     * <p>The three states a person works in: pick parts, move parts, resize parts. They are held by
     * the scene rather than by whichever panel happens to be showing, because a scene-graph tree, a
     * canvas and a controls strip all read the same scene and have to agree about what a click is
     * going to do — and a host with its own toolbar can drive the same
     * switch from its own buttons.</p>
     */
    public enum InteractionMode {
        /** A click picks a part; nothing is dragged by hand. */
        SELECT("Select"),
        /** A drag slides the selection along one of the scene's axes. */
        TRANSLATE("Move"),
        /** A drag stretches the selection along one of the scene's axes. */
        SCALE("Scale");

        private final String label;

        InteractionMode(String label) {
            this.label = label;
        }

        /** Human-readable name for a picker. */
        public String label() {
            return label;
        }
    }

    /**
     * One axis of the space the scene draws in.
     *
     * <p>A gizmo handle, a nudge button and a drag all name a direction this way, which keeps them
     * talking about the same line: the axes of the scene, not the axes of whichever part happens to be
     * selected. Moving a group along the scene's X carries every part the same way, whatever direction
     * its own placement points in.</p>
     */
    public enum Axis {
        /** The scene's X axis. */
        X("X", 1.0f, 0.0f, 0.0f),
        /** The scene's Y axis. */
        Y("Y", 0.0f, 1.0f, 0.0f),
        /** The scene's Z axis. */
        Z("Z", 0.0f, 0.0f, 1.0f);

        private final String label;
        private final float x;
        private final float y;
        private final float z;

        Axis(String label, float x, float y, float z) {
            this.label = label;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        /** Human-readable name for a handle or a picker. */
        public String label() {
            return label;
        }

        /** The axis' direction in the space the scene draws in. */
        public float x() {
            return x;
        }

        /** See {@link #x()}. */
        public float y() {
            return y;
        }

        /** See {@link #x()}. */
        public float z() {
            return z;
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
     * The multiplier on whatever ambient the file authored, until a host says otherwise.
     *
     * <p>One means the file's ambient is the whole ambient floor, which is what a scene that never
     * mentions it has always had. A host reproducing a renderer that scaled the material ambient by
     * its own global ambient asks for that factor instead — such a renderer lit a part with a global
     * ambient of 0.2 multiplied into each part's own.</p>
     */
    public static final float DEFAULT_GLOBAL_AMBIENT = 1.0f;

    /**
     * Samples per pixel a scene asks for until a host says otherwise.
     *
     * <p>Eight rather than none: the stair-stepping along a part's silhouette is the first thing a
     * person reads as poor quality. Four was the first default and it is not enough — a nearly
     * horizontal edge is the case multisampling handles worst, because the samples of one pixel
     * straddle the edge at only a few different heights, so the edge still lands on one colour or the
     * other. Eight halves that error again, and a desktop GPU hides the cost at the sizes a viewer is
     * opened at. A driver with no multisampling still gets a picture — each surface lowers the request
     * to what it can build, and 0 is always buildable.</p>
     *
     * <p>A host that would rather trade edges for frame rate says so with
     * {@link #setSampleCount(int)}; the value is a starting point, not a promise.</p>
     */
    public static final int DEFAULT_SAMPLE_COUNT = 8;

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

    /**
     * Everything selected right now, in the order it was picked.
     *
     * <p>A set rather than a list because picking the same part twice - by clicking it, then clicking
     * it again with the modifier held - must not double it: a doubled node would be moved twice by one
     * drag and counted twice by an explosion. Insertion order is kept so the last thing picked is
     * available as the anchor without a search.</p>
     */
    private final Set<RenderSceneNode> selection = new LinkedHashSet<>();

    /**
     * Everything the selection draws: each selected node that carries geometry, and every element that
     * carries geometry under a selected node.
     *
     * <p>Kept apart from {@link #selection} because the two answer different questions. The selection is
     * what the user picked - usually one row of a tree, often an assembly with no mesh of its own. What
     * that pick <em>shows</em> is the whole subtree, because an assembly node draws nothing and every
     * gesture on it acts on its descendants: a gizmo drag moves them all, an explosion opens them all.
     * Highlighting only the picked row would therefore light up nothing at all for an assembly, which is
     * exactly what a user reads as "my click did nothing".</p>
     *
     * <p>Recomputed whenever the selection changes, so the draw list can ask it per node instead of
     * walking the tree per frame. A node that is both picked and a descendant of another picked node
     * appears once.</p>
     */
    private final Set<RenderSceneNode> highlighted = new LinkedHashSet<>();

    /**
     * The anchor of the selection: the last node picked, or {@code null} when nothing is selected.
     *
     * <p>Kept alongside the set because a one-node selection is the overwhelmingly common case and
     * everything that has to name one node - a zoom to selection, a details panel, where a range starts
     * - wants the answer without a search.</p>
     */
    private RenderSceneNode selectedNode;

    /**
     * What a drag on the canvas means right now. {@link #setInteractionMode(InteractionMode)} changes it.
     *
     * <p>Held here so the tree, the canvas and the controls cannot disagree, and so a host with its own
     * toolbar has one place to switch it.</p>
     */
    private InteractionMode interactionMode = InteractionMode.SELECT;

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
     * Extra ambient the host asks the renderer to add over the file's own, as a multiplier.
     * One leaves the authored ambient alone.
     */
    private float globalAmbient = DEFAULT_GLOBAL_AMBIENT;

    /**
     * Samples per pixel every surface drawing this scene should ask its driver for.
     *
     * <p>A request, not a promise: {@code GL_MAX_SAMPLES} has the final say, and a surface that cannot
     * multisample draws single-sampled. It is scene state rather than view state because a scene is
     * what a tree, a canvas and a controls strip all read, and because the count has to be in hand
     * before a surface is built — which is before any view-state replay could deliver it.</p>
     */
    private int sampleCount = DEFAULT_SAMPLE_COUNT;

    /**
     * Colours the host asked for, in the order they were set, empty when the file's own colours are all
     * still in use.
     *
     * <p>Kept here rather than on the node because the node's material is resolved once, from the file,
     * while a scene is what a viewer is allowed to repaint. It is deliberately <b>not</b> an edit: a
     * colour is how the thing looks, not where it sits, so it survives "reset the parts" and never
     * appears in a patch written back to the file.</p>
     */
    private Map<RenderSceneNode, NodeMaterial> materialOverrides = Map.of();

    /**
     * How the host said the parts reflect light, empty while every part still reflects the way its file
     * authored.
     *
     * <p>A separate map from {@link #materialOverrides} rather than one record holding both, because the
     * two are set independently: recolouring a part must not decide how glossy it is, and a material
     * library that ships a diffuse colour with no specular data has nothing to say about the exponent.
     * Like a colour, this is how a thing looks rather than where it sits, so it is not an edit: it
     * survives "reset the parts" and is never written back to the file.</p>
     */
    private Map<RenderSceneNode, NodeShading> shadingOverrides = Map.of();

    /**
     * The elements an explosion is currently spread out, empty while nothing is exploded.
     *
     * <p>Remembered because the spread is stored as ordinary edits: moving a slider back to zero has
     * to leave the elements exactly where they were, and only the scene knows where that was.</p>
     */
    private List<RenderSceneNode> exploded = List.of();

    public enum SpreadMode { EQUAL_SPACING, PROPORTIONAL }

    /** One independent displacement of a group, optionally projected onto a scene axis. */
    public record Spread(List<RenderSceneNode> targets, float factor, Axis axis, SpreadMode mode) {
        public Spread(List<RenderSceneNode> targets, float factor, Axis axis) {
            this(targets, factor, axis, SpreadMode.EQUAL_SPACING);
        }

        public Spread {
            Objects.requireNonNull(mode, "mode");
            targets = List.copyOf(targets);
            if (targets.size() < 2 || !Float.isFinite(factor) || new HashSet<>(targets).size() != targets.size()) {
                throw new IllegalArgumentException("A spread needs distinct targets and a finite factor");
            }
        }
    }

    private List<Spread> spreads = List.of();
    private record SpreadLayout(List<RenderSceneNode> targets, SpreadMode mode) {}
    private final Map<SpreadLayout, float[]> spreadVectors = new HashMap<>();
    private Set<SceneNode> sharedSources;
    private final Set<RenderSceneNode> hiddenOccurrences = new HashSet<>();
    private AppliedLayerFilters appliedLayerFilters;

    /**
     * Combined travel of each element in {@link #exploded}, as a shift in the space the
     * scene draws in.
     *
     * <p>The spread is never composed onto the previous one. Each factor is applied from scratch on top
     * of {@link #explodedBaseline}, which is what stops a slider dragged up and down from accumulating
     * rounding residue into the parts' placements.</p>
     */
    private List<float[]> explodedTravel = List.of();

    /**
     * The edit each element in {@link #exploded} carried before it was spread out, {@code null} where
     * the element sat in its file pose. The travel in {@link #explodedTravel} is applied outside this.
     */
    private Matrix4x4f[] explodedBaseline = new Matrix4x4f[0];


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
            // The reader keeps every level of detail of a RangeLOD span, and drawing all of them paints
            // the same part once smoothly and once faceted. The tiers the session's selection throws
            // away are left out of the display tree here, once, rather than filtered every frame.
            Set<NodeId> discarded = new HashSet<>();
            for (SceneNode tier : source.discardedTiers()) {
                discarded.add(tier.id());
            }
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
                        Matrix4x4f.IDENTITY, null, null, discarded));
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

    /**
     * The anchor of the selection: the last node picked, or {@code null} when nothing is selected.
     *
     * <p>Reads the anchor rather than the whole set on purpose - a caller that wants every selected
     * node asks {@link #selection()}. This is the node a details panel describes and the one a
     * "zoom to selection" frames when only one thing is picked.</p>
     */
    public RenderSceneNode selectedNode() {
        return selectedNode;
    }

    /**
     * Every selected node, in the order it was picked.
     *
     * <p>A snapshot copy, so a caller can walk it while the selection changes underneath it - which a
     * listener moving or hiding the selection would otherwise do.</p>
     */
    public synchronized List<RenderSceneNode> selection() {
        return List.copyOf(selection);
    }

    /** How many nodes are selected. */
    public synchronized int selectionSize() {
        return selection.size();
    }

    /** Whether this node is part of the selection. */
    public synchronized boolean isSelected(RenderSceneNode node) {
        return node != null && selection.contains(node);
    }

    /**
     * Whether this node draws highlighted: it is selected, or it draws under something selected.
     *
     * <p>The question the renderer asks. Only elements that carry geometry can be highlighted, so an
     * assembly node is never highlighted itself - its parts are. See {@link #highlighted}.</p>
     */
    public synchronized boolean isHighlighted(RenderSceneNode node) {
        return node != null && highlighted.contains(node);
    }

    /** Every element that currently draws highlighted, in tree order beneath the selection. */
    public synchronized List<RenderSceneNode> highlightedNodes() {
        return List.copyOf(highlighted);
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

    /**
     * Selects one node, dropping any others. {@code null} clears the selection.
     *
     * <p>This is the gesture a plain click makes. A host that wants more than one node selected uses
     * {@link #addToSelection(RenderSceneNode)} or {@link #setSelection(java.util.Collection)}.</p>
     */
    public synchronized void select(RenderSceneNode node) {
        if (selectedNode == node && selection.size() == (node == null ? 0 : 1)) {
            return;
        }
        endDrag();
        setSelected(false, selection.toArray(RenderSceneNode[]::new));
        selection.clear();
        selectedNode = node;
        if (selectedNode != null) {
            selection.add(selectedNode);
            selectedNode.setSelected(true);
        }
        recomputeHighlight();
        notifyListeners(new Change(Change.Kind.SELECTION, node));
    }

    /**
     * Replaces the whole selection at once, which announces one change rather than one per node.
     *
     * <p>The anchor becomes the last node of {@code nodes} that is not {@code null}, so a host
     * restoring a saved multi-selection ends up with the same anchor it saved. An empty or null
     * collection clears the selection.</p>
     */
    public synchronized void setSelection(Collection<? extends RenderSceneNode> nodes) {
        List<RenderSceneNode> wanted = new ArrayList<>();
        if (nodes != null) {
            for (RenderSceneNode node : nodes) {
                if (node != null && !wanted.contains(node)) {
                    wanted.add(node);
                }
            }
        }
        if (wanted.equals(List.copyOf(selection))) {
            return;
        }
        endDrag();
        setSelected(false, selection.toArray(RenderSceneNode[]::new));
        selection.clear();
        for (RenderSceneNode node : wanted) {
            selection.add(node);
            node.setSelected(true);
        }
        selectedNode = wanted.isEmpty() ? null : wanted.get(wanted.size() - 1);
        recomputeHighlight();
        notifyListeners(new Change(Change.Kind.SELECTION, selectedNode));
    }

    /**
     * Adds a node to the selection without dropping the rest, which is what a click with the modifier
     * held means. Adding a node that is already selected leaves the selection alone.
     */
    public synchronized void addToSelection(RenderSceneNode node) {
        if (node == null || !selection.add(node)) {
            return;
        }
        endDrag();
        node.setSelected(true);
        selectedNode = node;
        recomputeHighlight();
        notifyListeners(new Change(Change.Kind.SELECTION, node));
    }

    /**
     * Adds the node if it is unselected, removes it if it is not. What a checkbox in a tree does.
     *
     * <p>The anchor moves to the node when it joins and, when it leaves, falls back to whatever is
     * still selected, so a details panel never describes a node that is no longer picked.</p>
     */
    public synchronized void toggleSelection(RenderSceneNode node) {
        if (node == null) {
            return;
        }
        endDrag();
        if (selection.remove(node)) {
            node.setSelected(false);
            if (selectedNode == node) {
                selectedNode = lastOf(selection);
            }
        } else {
            selection.add(node);
            node.setSelected(true);
            selectedNode = node;
        }
        recomputeHighlight();
        notifyListeners(new Change(Change.Kind.SELECTION, selectedNode));
    }

    /** Drops the whole selection. */
    public synchronized void clearSelection() {
        if (selection.isEmpty()) {
            return;
        }
        endDrag();
        setSelected(false, selection.toArray(RenderSceneNode[]::new));
        selection.clear();
        selectedNode = null;
        recomputeHighlight();
        notifyListeners(new Change(Change.Kind.SELECTION, null));
    }

    /** The most recently added member of a linked set, without copying it. */
    private static RenderSceneNode lastOf(Set<RenderSceneNode> nodes) {
        RenderSceneNode last = null;
        for (RenderSceneNode node : nodes) {
            last = node;
        }
        return last;
    }

    private static void setSelected(boolean value, RenderSceneNode[] nodes) {
        for (RenderSceneNode node : nodes) {
            node.setSelected(value);
        }
    }

    /**
     * Rebuilds {@link #highlighted} from the current selection.
     *
     * <p>The same walk a drag uses, so what lights up is exactly what the gesture would move.</p>
     */
    private void recomputeHighlight() {
        highlighted.clear();
        highlighted.addAll(drawersOf(selection));
    }

    /**
     * Moves the anchor to the next node in tree order and makes that the whole selection.
     *
     * <p>Multi-node selections collapse to one, which is what the arrow keys mean: they walk the tree
     * one row at a time. Walking starts from the anchor, so the first press after a multi-selection
     * steps on from the last thing picked rather than from wherever the tree happens to begin.</p>
     */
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
     * Hides or shows every selected node at once. The edit lands on the session, so the draw list, the
     * scene tree and a later export all see it.
     *
     * <p>The whole selection is the subject, not the anchor: a band drawn round six parts and the key
     * pressed once is expected to switch those six off, and switching off only the last one picked
     * leaves five lit and reads as a broken control. A selection whose members disagree about
     * visibility is resolved by the anchor, exactly as {@link #setSelectedVisibility(boolean)} resolves
     * it, so pressing the key again always ends with everything shown.</p>
     */
    public synchronized void toggleSelectedVisibility() {
        if (selection.isEmpty()) {
            return;
        }

        RenderSceneNode subject = selectedNode != null ? selectedNode : lastOf(selection);
        if (subject != null) {
            setSelectedVisibility(!subject.visible());
        }
    }

    /** Replace the host's layer mask without rewriting user edits. Accepting every layer clears it. */
    public synchronized void setLayerFilter(Predicate<JtLayers> include) {
        Objects.requireNonNull(include, "include");
        for (RenderSceneNode node : nodes()) {
            if (node.hasGeometry()) {
                node.setLayerExcluded(!include.test(node.layers()));
            }
        }
        notifyListeners(new Change(Change.Kind.VISIBILITY, null));
    }

    /**
     * Hides the geometry the file's named layer filters exclude, remembering the request so the host
     * can replay it on the next scene it builds.
     *
     * <p>A host says "apply the filters my user picked" once after opening a file and expects the
     * picture to stay filtered as it swaps parts in and out. Passing no names and no active filter
     * lifts the mask, which is what showing every layer means.</p>
     *
     * <p>An occurrence the filters cannot judge stays visible: layer data is often missing for whole
     * branches, and a part nobody wrote a rule for is not a part anybody asked to hide.</p>
     *
     * @param names                the filters to apply, in priority order
     * @param alsoApplyActiveFilter also judge every occurrence under the filter the file itself names
     *                             as active, which is how a host lets the file decide part by part
     */
    public synchronized void applyLayerFilters(List<String> names, boolean alsoApplyActiveFilter) {
        List<String> requested = names == null || names.isEmpty() ? List.of() : List.copyOf(names);
        if (requested.isEmpty() && !alsoApplyActiveFilter) {
            appliedLayerFilters = null;
        } else {
            appliedLayerFilters = new AppliedLayerFilters(requested, alsoApplyActiveFilter);
        }
        applyLayerFilters();
    }

    /** The filters in force, or {@code null} when nothing is masking the scene. */
    public synchronized AppliedLayerFilters appliedLayerFilters() {
        return appliedLayerFilters;
    }

    /** A record of what the host asked for, so the same decision can be re-made on a new scene. */
    public record AppliedLayerFilters(List<String> names, boolean alsoApplyActiveFilter) {
        public AppliedLayerFilters {
            names = List.copyOf(names);
        }
    }

    private synchronized void applyLayerFilters() {
        AppliedLayerFilters applied = appliedLayerFilters;
        for (RenderSceneNode node : nodes()) {
            if (node.hasGeometry()) {
                node.setLayerExcluded(applied != null && decidedExclusion(node, applied));
            }
        }
        notifyListeners(new Change(Change.Kind.VISIBILITY, null));
    }

    private static boolean decidedExclusion(RenderSceneNode node, AppliedLayerFilters applied) {
        return node.layers().decide(applied.names(), applied.alsoApplyActiveFilter()).map(verdict -> !verdict).orElse(false);
    }

    /** Hide at the branch root; showing also clears individually hidden descendants. */
    public synchronized void setBranchVisible(RenderSceneNode root, boolean visible) {
        requireOwnedByThisScene(root);
        List<RenderSceneNode> branch = new ArrayList<>();
        branch.add(root);
        for (int i = 0; i < branch.size(); i++) {
            RenderSceneNode node = branch.get(i);
            setNodeHidden(node, !visible);
            if (visible) {
                branch.addAll(node.children());
            }
        }
        notifyListeners(new Change(Change.Kind.VISIBILITY, root));
    }

    synchronized void setNodeHidden(RenderSceneNode node, boolean hidden) {
        if (!sharedSources().contains(node.sourceNode())) {
            node.session().setHidden(node.sourceNode().id(), hidden);
        } else if (hidden) {
            hiddenOccurrences.add(node);
        } else {
            hiddenOccurrences.remove(node);
        }
    }

    synchronized boolean occurrenceHidden(RenderSceneNode node) {
        return hiddenOccurrences.contains(node);
    }

    /**
     * Hides or shows every selected node at once.
     *
     * <p>One decision for the whole selection, which is what a person dragging a handful of parts out
     * of the way expects. A multi-selection whose members disagree about visibility is resolved by the
     * anchor, so pressing the key again after a mixed selection always shows everything.</p>
     */
    public synchronized void setSelectedVisibility(boolean visible) {
        if (selection.isEmpty()) {
            return;
        }
        for (RenderSceneNode node : selection) {
            node.setVisible(visible);
        }
    }

    /**
     * Shows {@code nodes} and hides everything else in the scene.
     *
     * <p>"Isolate this part" is the question people actually ask: an assembly of two thousand pieces
     * is unreadable, and switching the other nineteen hundred off by hand is not a gesture anyone
     * performs. The selection is the natural subject of the sentence, so the menu item that reads
     * "hide all others" calls this with it.</p>
     *
     * <p>Two rules make the result predictable. A node stays visible if it is in {@code nodes} or if
     * any ancestor is, because a part whose assembly has been hidden cannot be drawn — the draw list
     * prunes a hidden subtree — so hiding an ancestor of what was asked for would answer the request
     * with an empty canvas. And a node already hidden stays hidden: this reveals what the caller
     * asked for and switches off the rest, it does not resurrect parts somebody switched off earlier,
     * which is why it never calls {@code setVisible(true)} on anything.</p>
     *
     * <p>Nothing is undoable as a single step, and none of it needs to be: visibility is scene state
     * rather than an edit to the file, so {@link #discardAllEdits()} deliberately leaves it alone and
     * the tree's own checkboxes are the way back.</p>
     *
     * @param nodes the nodes to keep; {@code null} and empty both hide every geometry node, which is
     *              what a caller with no selection means when it asks to isolate the selection
     */
    public synchronized void hideAllExcept(Collection<? extends RenderSceneNode> nodes) {
        Set<RenderSceneNode> keep = new HashSet<>();
        if (nodes != null) {
            for (RenderSceneNode node : nodes) {
                for (RenderSceneNode walk = node; walk != null; walk = walk.parent()) {
                    keep.add(walk);
                }
            }
        }
        for (RenderSceneNode node : nodes()) {
            // visible() already answers false for anything under a hidden ancestor, so skipping those
            // both keeps the edits to the nodes that really change and leaves a subtree somebody hid
            // earlier exactly as they left it.
            if (!keep.contains(node) && node.visible()) {
                node.setVisible(false);
            }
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
        applyEditTransform(selectedNode, Matrix4x4f.translation(dx, dy, dz));
        notifyListeners(new Change(Change.Kind.TRANSFORM, selectedNode));
    }

    /**
     * Slides every selected node by {@code (dx, dy, dz)}, measured in scene axes rather than in each
     * node's own.
     *
     * <p>The distinction matters as soon as more than one part moves. A delta applied in a node's own
     * axes sends each part off in whatever direction its placement happens to point, so a group dragged
     * sideways fans out. A delta applied in scene axes carries the group as one rigid body, which is
     * what a drag on the screen means: the parts follow the cursor, all of them, the same distance.</p>
     *
     * <p>The step is applied to the node's own edit delta rather than replacing it, so a part that was
     * already moved by hand or by an explosion keeps that move and gains this one on top. Nothing here
     * touches the matrix the file stores, which is what makes the whole thing reversible with
     * {@link #resetSelected()}.</p>
     */
    public synchronized void moveSelected(float dx, float dy, float dz) {
        moveBy(selection, dx, dy, dz);
    }

    /**
     * Slides {@code nodes} by {@code (dx, dy, dz)} in scene axes, whether or not they are selected.
     *
     * <p>A host that has its own notion of "the things I want to shift" - a saved group, the result of
     * a query - moves those without disturbing what the user has clicked on.</p>
     */
    public synchronized void moveBy(Collection<? extends RenderSceneNode> nodes, float dx, float dy,
            float dz) {
        if (nodes == null || nodes.isEmpty()) {
            return;
        }
        if (dx == 0.0f && dy == 0.0f && dz == 0.0f) {
            return;
        }
        RenderSceneNode last = null;
        for (RenderSceneNode node : nodes) {
            if (node == null) {
                continue;
            }
            applyTranslation(node, dx, dy, dz);
            last = node;
        }
        if (last != null) {
            notifyListeners(new Change(Change.Kind.TRANSFORM, last));
        }
    }

    /**
     * Slides the selection along {@code axis} by {@code units}, measured in the space the scene draws
     * in. The pair to {@link #scaleSelectedBy(Axis, float)} for a stepper or a keyboard shortcut; a
     * drag on a gizmo handle wants {@link #beginDrag()} with {@link #translateSelectedTo(Axis, float)}.
     */
    public synchronized void translateSelectedAlong(Axis axis, float units) {
        Objects.requireNonNull(axis, "axis");
        moveSelected(axis.x() * units, axis.y() * units, axis.z() * units);
    }

    /**
     * Stretches the selection along {@code axis} by {@code factor} relative to how it stands now.
     * Repeated calls accumulate, which is what a stepper or a keyboard shortcut wants; a drag on a
     * gizmo handle wants {@link #beginDrag()} with {@link #scaleSelectedTo(Axis, float)}.
     *
     * <p>The stretch is anchored on the middle of the selection, so a part grows outwards from its own
     * centre rather than sliding along the axis while it grows.</p>
     */
    public synchronized void scaleSelectedBy(Axis axis, float factor) {
        Objects.requireNonNull(axis, "axis");
        if (!Float.isFinite(factor) || factor <= 0.0f || factor == 1.0f) {
            return;
        }
        List<RenderSceneNode> targets = drawersOf(selection);
        if (targets.isEmpty()) {
            return;
        }
        BoundingBox bounds = boundsOf(targets);
        float pivotX = bounds.isValid() ? bounds.centerX() : 0.0f;
        float pivotY = bounds.isValid() ? bounds.centerY() : 0.0f;
        float pivotZ = bounds.isValid() ? bounds.centerZ() : 0.0f;
        Matrix4x4f stretch = Matrix4x4f.scaledAlong(axis.x(), axis.y(), axis.z(), factor,
                pivotX, pivotY, pivotZ);
        for (RenderSceneNode node : targets) {
            applySimilar(node, stretch);
        }
        notifyListeners(new Change(Change.Kind.TRANSFORM, targets.get(targets.size() - 1)));
    }

    /** What a drag on the canvas means right now. */
    public synchronized InteractionMode interactionMode() {
        return interactionMode;
    }

    /**
     * Chooses what a drag on the canvas means: picking, moving or resizing.
     *
     * <p>Asking for the mode that is already set announces nothing, so a host that mirrors the mode in
     * several widgets cannot send itself into a loop. Everything reading the scene - the canvas drawing
     * a gizmo, the controls highlighting the right button, a status line - hears the change.</p>
     */
    public synchronized void setInteractionMode(InteractionMode mode) {
        InteractionMode wanted = Objects.requireNonNull(mode, "mode");
        if (interactionMode == wanted) {
            return;
        }
        interactionMode = wanted;
        notifyListeners(new Change(Change.Kind.INTERACTION_MODE, null));
    }

    // ------------------------------------------------------ one drag of a gizmo handle

    /** The nodes the open drag is moving, empty while none is. */
    private List<RenderSceneNode> dragTargets = List.of();

    /**
     * The edit each node in {@link #dragTargets} carried when the drag opened, {@code null} where it sat
     * in its file pose. Every amount is written from this rather than composed onto the amount applied
     * last time, which is what lets a handle be dragged out and back without drift.
     */
    private Matrix4x4f[] dragBaselines = new Matrix4x4f[0];

    /** The point the open drag stretches around, in the space the scene draws in. */
    private float dragPivotX;
    private float dragPivotY;
    private float dragPivotZ;

    /** How far the open drag has moved the selection along each scene axis, in scene units. */
    private float dragShiftX;
    private float dragShiftY;
    private float dragShiftZ;

    /** How large the open drag has made the selection along each scene axis, 1.0 for unchanged. */
    private float dragScaleX = 1.0f;
    private float dragScaleY = 1.0f;
    private float dragScaleZ = 1.0f;

    /**
     * The size the selection had along each scene axis when the drag opened.
     *
     * <p>A scale handle is dragged in pixels, and pixels have to become a factor. The only honest
     * divisor is the size the part had <em>before</em> the drag started: measured from the current
     * size, the same drag would mean a different factor at every step of itself, and a handle dragged
     * out and back would leave the part at a size it never had.</p>
     */
    private float dragSizeX;
    private float dragSizeY;
    private float dragSizeZ;

    /**
     * Opens a drag: remembers where the selected nodes sit now, and the middle of the selection.
     *
     * <p>A drag on a handle reports an absolute amount - "this part has moved 12 units", "it is at 140%
     * now" - rather than a stream of little steps. Composing a hundred tiny steps loses precision and
     * slowly walks the part away from the amount the user asked for, and it leaves a part that was
     * dragged out and back somewhere near, but not at, its starting pose. Writing every amount from the
     * pose remembered here gives the same placement for the same amount, and an amount of nothing gives
     * that pose back exactly.</p>
     *
     * <p>Opening a drag re-anchors on the current pose, so a part that was moved, stretched or spread
     * out by other means in the meantime is dragged from where it stands now. Every element that draws
     * under the selection is taken, because an edit delta only ever moves the node it is stored on:
     * writing it on a selected assembly alone would leave the parts underneath exactly where they were.
     * See {@link #drawersOf(Collection)}.</p>
     *
     * @return false when nothing is selected, so there is nothing to drag
     */
    public synchronized boolean beginDrag() {
        List<RenderSceneNode> nodes = drawersOf(selection);
        if (nodes.isEmpty()) {
            endDrag();
            return false;
        }
        dragTargets = nodes;
        dragBaselines = baselinesOf(nodes);
        BoundingBox bounds = boundsOf(nodes);
        dragPivotX = bounds.isValid() ? bounds.centerX() : 0.0f;
        dragPivotY = bounds.isValid() ? bounds.centerY() : 0.0f;
        dragPivotZ = bounds.isValid() ? bounds.centerZ() : 0.0f;
        dragShiftX = dragShiftY = dragShiftZ = 0.0f;
        dragScaleX = dragScaleY = dragScaleZ = 1.0f;
        dragSizeX = bounds.isValid() ? bounds.sizeX() : 0.0f;
        dragSizeY = bounds.isValid() ? bounds.sizeY() : 0.0f;
        dragSizeZ = bounds.isValid() ? bounds.sizeZ() : 0.0f;
        return true;
    }

    /** Closes the open drag without changing any placement. */
    public synchronized void endDrag() {
        dragTargets = List.of();
        dragBaselines = new Matrix4x4f[0];
        dragShiftX = dragShiftY = dragShiftZ = 0.0f;
        dragScaleX = dragScaleY = dragScaleZ = 1.0f;
        dragSizeX = dragSizeY = dragSizeZ = 0.0f;
    }

    /**
     * Whether a drag is open, i.e. whether {@link #translateAmount(Axis)} and {@link #scaleFactor(Axis)}
     * say anything about a drag the user is in the middle of.
     */
    public synchronized boolean isDragging() {
        return !dragTargets.isEmpty();
    }

    /**
     * Moves the selection so that it sits {@code units} along {@code axis} from where it stood when
     * {@link #beginDrag()} opened the drag. Dragging back to zero puts it exactly back.
     *
     * <p>Every axis the drag has moved so far is kept, so dragging one handle along X and the next along
     * Y carries the part diagonally instead of undoing the first move.</p>
     *
     * @return false when nothing is selected to move
     */
    public synchronized boolean translateSelectedTo(Axis axis, float units) {
        Objects.requireNonNull(axis, "axis");
        if (!Float.isFinite(units)) {
            throw new IllegalArgumentException("Eine Verschiebung braucht einen endlichen Betrag, nicht "
                    + units);
        }
        switch (axis) {
            case X -> dragShiftX = units;
            case Y -> dragShiftY = units;
            case Z -> dragShiftZ = units;
        }
        return writeDrag();
    }

    /**
     * Stretches the selection along {@code axis} to {@code factor} times the size it had when
     * {@link #beginDrag()} opened the drag. A factor of 1.0 gives that size back exactly.
     *
     * <p>Only the extent along that axis changes: the part grows in the direction of the handle and
     * stays as thick as it was across it, which is what dragging one coloured handle of a scale gizmo
     * means. The stretch is anchored on the middle of the selection, so it grows outwards from its
     * centre rather than sliding along the axis.</p>
     *
     * @return false when nothing is selected to stretch
     */
    public synchronized boolean scaleSelectedTo(Axis axis, float factor) {
        Objects.requireNonNull(axis, "axis");
        if (!Float.isFinite(factor) || factor <= 0.0f) {
            throw new IllegalArgumentException("Eine Skalierung braucht einen positiven Faktor, nicht "
                    + factor);
        }
        switch (axis) {
            case X -> dragScaleX = factor;
            case Y -> dragScaleY = factor;
            case Z -> dragScaleZ = factor;
        }
        return writeDrag();
    }

    /** How far the open drag has moved the selection along {@code axis}, in scene units. */
    public synchronized float translateAmount(Axis axis) {
        Objects.requireNonNull(axis, "axis");
        return switch (axis) {
            case X -> dragShiftX;
            case Y -> dragShiftY;
            case Z -> dragShiftZ;
        };
    }

    /** How large the selection has become along {@code axis} in the open drag, 1.0 for unchanged. */
    public synchronized float scaleFactor(Axis axis) {
        Objects.requireNonNull(axis, "axis");
        return switch (axis) {
            case X -> dragScaleX;
            case Y -> dragScaleY;
            case Z -> dragScaleZ;
        };
    }

    /**
     * How large the selection was along {@code axis} when {@link #beginDrag()} opened the drag, in
     * scene units.
     *
     * <p>This is the divisor a scale gesture needs: a handle dragged 40 pixels along X means
     * "X grew by however many units those pixels were", which is a factor of that distance over the
     * size X had at the start. Reading the size from the selection now would make the answer depend
     * on how far the handle has already been dragged, so the same mouse movement would stretch the
     * part faster and faster.</p>
     *
     * @return the size at the start of the drag, or 0 when no drag is open
     */
    public synchronized float dragSize(Axis axis) {
        Objects.requireNonNull(axis, "axis");
        if (dragTargets.isEmpty()) {
            return 0.0f;
        }
        return switch (axis) {
            case X -> dragSizeX;
            case Y -> dragSizeY;
            case Z -> dragSizeZ;
        };
    }

    /**
     * Writes the open drag's amounts onto every dragged node, from the pose each one had when the drag
     * opened.
     *
     * <p>The scene-space step is the shift outside the stretch, both measured around the middle of the
     * selection as it was at the start. Each node's edit delta is that step read back through the node's
     * own drawn basis, which is what keeps a turned or scaled model dragged in the direction the screen
     * says rather than the direction the file happens to point.</p>
     *
     * <p>Nothing here touches the matrices the file stores, so the whole drag stays reversible with
     * {@link #resetSelected()}.</p>
     */
    private boolean writeDrag() {
        if (dragTargets.isEmpty() && !beginDrag()) {
            return false;
        }
        if (dragShiftX == 0.0f && dragShiftY == 0.0f && dragShiftZ == 0.0f
                && dragScaleX == 1.0f && dragScaleY == 1.0f && dragScaleZ == 1.0f) {
            // Nothing asked for: hand every node back the pose the drag started from rather than
            // composing a near-identity, whose rounding residue would both count as an edit and
            // leave a part dragged out and back a hair away from where it began.
            for (int i = 0; i < dragTargets.size(); i++) {
                RenderSceneNode node = dragTargets.get(i);
                node.session().setTransform(node.sourceNode().id(),
                        i < dragBaselines.length ? dragBaselines[i] : null);
            }
            notifyListeners(new Change(Change.Kind.TRANSFORM, dragTargets.get(dragTargets.size() - 1)));
            return true;
        }
        Matrix4x4f sceneStep = Matrix4x4f.IDENTITY;
        if (dragScaleX != 1.0f) {
            sceneStep = sceneStep.multiply(Matrix4x4f.scaledAlong(Axis.X.x(), Axis.X.y(), Axis.X.z(),
                    dragScaleX, dragPivotX, dragPivotY, dragPivotZ));
        }
        if (dragScaleY != 1.0f) {
            sceneStep = sceneStep.multiply(Matrix4x4f.scaledAlong(Axis.Y.x(), Axis.Y.y(), Axis.Y.z(),
                    dragScaleY, dragPivotX, dragPivotY, dragPivotZ));
        }
        if (dragScaleZ != 1.0f) {
            sceneStep = sceneStep.multiply(Matrix4x4f.scaledAlong(Axis.Z.x(), Axis.Z.y(), Axis.Z.z(),
                    dragScaleZ, dragPivotX, dragPivotY, dragPivotZ));
        }
        if (dragShiftX != 0.0f || dragShiftY != 0.0f || dragShiftZ != 0.0f) {
            sceneStep = Matrix4x4f.translation(dragShiftX, dragShiftY, dragShiftZ).multiply(sceneStep);
        }
        boolean written = false;
        for (int i = 0; i < dragTargets.size(); i++) {
            RenderSceneNode node = dragTargets.get(i);
            Matrix4x4f step = sceneSimilar(node, sceneStep);
            if (step == null) {
                continue; // no usable axes: this part stays as it is rather than guess at a placement
            }
            Matrix4x4f baseline = i < dragBaselines.length ? dragBaselines[i] : null;
            node.session().setTransform(node.sourceNode().id(),
                    baseline == null ? step : step.multiply(baseline));
            written = true;
        }
        if (!written) {
            return false;
        }
        notifyListeners(new Change(Change.Kind.TRANSFORM, dragTargets.get(dragTargets.size() - 1)));
        return true;
    }

    /**
     * The box around {@code nodes} as they draw now, in scene units.
     *
     * <p>The middle of this box is where a gizmo is drawn and what a scale is anchored on, and the box
     * itself decides how long a gizmo handle has to be to be recognisable next to the part.</p>
     *
     * @return the box, or {@link BoundingBox#EMPTY} when none of the nodes carries geometry
     */
    public synchronized BoundingBox boundsOf(Collection<? extends RenderSceneNode> nodes) {
        BoundingBox bounds = BoundingBox.EMPTY;
        if (nodes == null) {
            return bounds;
        }
        for (RenderSceneNode node : nodes) {
            if (node == null) {
                continue;
            }
            DrawBounds box = boundsOfNode(node);
            if (box == null) {
                continue;
            }
            bounds = bounds.merge(new BoundingBox(box.minX(), box.minY(), box.minZ(),
                    box.maxX(), box.maxY(), box.maxZ()));
        }
        return bounds;
    }

    /** The box around the selection, or {@link BoundingBox#EMPTY} when it carries no geometry. */
    public synchronized BoundingBox selectionBounds() {
        return boundsOf(selection);
    }

    /**
     * Where {@code node} sits now, in the space the scene draws in, including its edit delta but
     * excluding the scene's own {@link #orientation()} and {@link #modelScale()}.
     *
     * <p>That is the same space {@link #moveBy(Collection, float, float, float)} measures a shift in,
     * so a host can read a pose, change it, and write it back with
     * {@link #setNodeGlobalTransform(RenderSceneNode, Matrix4x4f)}.</p>
     */
    public synchronized Matrix4x4f globalTransform(RenderSceneNode node) {
        requireOwnedByThisScene(node);
        return node.worldWithEdits();
    }

    /**
     * Where {@code node} sits relative to its parent in the scene graph, edit delta included.
     *
     * <p>A root node answers with its global transform. This is the pair to
     * {@link #setNodeLocalTransform(RenderSceneNode, Matrix4x4f)}, and it is what a host writes back
     * out when it saves a placement it read in.</p>
     */
    public synchronized Matrix4x4f localTransform(RenderSceneNode node) {
        requireOwnedByThisScene(node);
        Matrix4x4f global = globalTransform(node);
        RenderSceneNode parent = node.parent();
        if (parent == null) {
            return global;
        }
        try {
            return parentGlobal(parent).inverted().multiply(global);
        } catch (IllegalArgumentException degeneratePlacement) {
            return global;
        }
    }

    /**
     * Moves {@code node} so that it draws at {@code wanted}, given in the space the scene draws in.
     *
     * <p>Unlike {@link #moveBy(Collection, float, float, float)}, which slides a node by a step, this
     * places it absolutely: a host that knows where a part belongs - a pose read from a saved session,
     * a position computed from a measurement, a snap to a mate - states the pose and the part goes
     * there. The pose is still stored as the node's edit delta, so it stays reversible with
     * {@link #resetSelected()} and an export still writes the file's own matrix unless the edit is
     * baked in.</p>
     *
     * @return false when the node's placement is degenerate and has no inverse to solve against
     */
    public synchronized boolean setNodeGlobalTransform(RenderSceneNode node, Matrix4x4f wanted) {
        return setNodeTransform(node, Objects.requireNonNull(wanted, "wanted"), false);
    }

    /**
     * Moves {@code node} to {@code wanted} relative to its parent in the scene graph. A root node is
     * placed in the space the scene draws in, exactly as {@link #setNodeGlobalTransform}.
     *
     * @return false when the placement needed to solve the pose is degenerate
     */
    public synchronized boolean setNodeLocalTransform(RenderSceneNode node, Matrix4x4f wanted) {
        return setNodeTransform(node, Objects.requireNonNull(wanted, "wanted"), true);
    }

    /**
     * Solves the edit delta that puts {@code node} at {@code wanted} and stores it.
     *
     * <p>The node draws with {@code fileDisplay · edit}, so the delta wanted is
     * {@code fileDisplay⁻¹ · wanted}. For a local pose, {@code wanted} is read relative to the parent,
     * which is itself moved by its own edit, so the parent's current pose comes in first:
     * {@code fileDisplay⁻¹ · parentPose · wanted}. Reading the parent's pose rather than the file's is
     * what keeps a child glued to a parent that has already been dragged.</p>
     *
     * <p>A placement whose axes are degenerate has no inverse. Guessing at one would park the part
     * somewhere plausible rather than not at all, so the write is refused and reported.</p>
     */
    private boolean setNodeTransform(RenderSceneNode node, Matrix4x4f wanted, boolean relative) {
        requireOwnedByThisScene(node);
        Matrix4x4f target = wanted;
        if (relative) {
            RenderSceneNode parent = node.parent();
            if (parent != null) {
                target = parentGlobal(parent).multiply(wanted);
            }
        }
        Matrix4x4f file = node.fileDisplayTransform();
        Matrix4x4f edit;
        if (file.isIdentity()) {
            edit = target;
        } else {
            try {
                edit = file.inverted().multiply(target);
            } catch (IllegalArgumentException degeneratePlacement) {
                return false;
            }
        }
        recordEdit(node, edit);
        notifyListeners(new Change(Change.Kind.TRANSFORM, node));
        return true;
    }

    /** The parent's pose as it draws now, which is what a child's local pose is measured against. */
    private Matrix4x4f parentGlobal(RenderSceneNode parent) {
        return parent.worldWithEdits();
    }

    /**
     * Composes a scene-space shift into one node's edit delta.
     *
     * <p>The node draws with {@code fileWorld · edit}, and {@code fileWorld} is the node's axes written
     * in scene coordinates. A shift wanted in scene coordinates therefore has to be read back through
     * those axes first: {@code edit · (fileWorld⁻¹ · shift · fileWorld)}. The result is still a delta
     * on the right, so it keeps working with the {@link #modelScale()} and
     * {@link RenderScene#orientation()} that the scene multiplies in above it.</p>
     *
     * <p>A placement whose axes are degenerate has no inverse, and guessing at one would move the part
     * somewhere plausible rather than not at all, so the shift is refused for that node alone.</p>
     */
    private void applyTranslation(RenderSceneNode node, float dx, float dy, float dz) {
        Matrix4x4f shift = sceneShift(node, dx, dy, dz);
        if (shift == null) {
            return;
        }
        SceneSession session = node.session();
        NodeId id = node.sourceNode().id();
        Matrix4x4f recorded = session.editTransform(id);
        // The shift goes on the left: it is expressed in the space the scene draws in, so it belongs
        // outside everything the node itself contributes, including a move it already carries.
        session.setTransform(id, recorded == null ? shift : shift.multiply(recorded));
    }

    /**
     * The edit delta that carries a shift wanted in the space the scene draws in.
     *
     * <p>A node draws with {@code modelScale · orientation · fileWorld · edit}, so a shift written in
     * scene coordinates has to be read back through everything left of the edit:
     * {@code base⁻¹ · shift · base}. Leaving the scene's orientation and scale out of that would send a
     * dragged group off at an angle whenever the model is shown turned, and at the wrong distance
     * whenever it is shown scaled.</p>
     *
     * <p>A placement whose axes are degenerate has no inverse, and guessing at one would move the part
     * somewhere plausible rather than not at all, so the shift comes back {@code null} for that node.</p>
     */
    private Matrix4x4f sceneShift(RenderSceneNode node, float dx, float dy, float dz) {
        Matrix4x4f base = drawnBasis(node);
        Matrix4x4f step = Matrix4x4f.translation(dx, dy, dz);
        if (base.isIdentity()) {
            return step;
        }
        try {
            return base.inverted().multiply(step).multiply(base);
        } catch (IllegalArgumentException degeneratePlacement) {
            return null;
        }
    }

    /**
     * The edit delta that carries a stretch wanted in the space the scene draws in.
     *
     * <p>The same read-back as {@link #sceneShift(RenderSceneNode, float, float, float)}: a node draws
     * with {@code base · edit}, so a scene-space stretch {@code S} becomes {@code base⁻¹ · S · base} on
     * the node's delta. Reading it back through the scene's orientation and scale as well is what keeps
     * a stretched part upright and the right size when the model is shown turned or scaled.</p>
     */
    private Matrix4x4f sceneSimilar(RenderSceneNode node, Matrix4x4f sceneStep) {
        Matrix4x4f base = drawnBasis(node);
        if (base.isIdentity()) {
            return sceneStep;
        }
        try {
            return base.inverted().multiply(sceneStep).multiply(base);
        } catch (IllegalArgumentException degeneratePlacement) {
            return null;
        }
    }

    /** Everything the scene puts left of a node's edit delta: its scale, orientation and file pose. */
    private Matrix4x4f drawnBasis(RenderSceneNode node) {
        Matrix4x4f base = node.fileDisplayTransform();
        Matrix4x4f turned = orientation;
        if (!turned.isIdentity()) {
            base = turned.multiply(base);
        }
        float scale = modelScale;
        if (scale != 1.0f) {
            base = Matrix4x4f.scale(scale).multiply(base);
        }
        return base;
    }

    /**
     * Composes a scene-space stretch into one node's edit delta, on the left, exactly as
     * {@link #applyTranslation(RenderSceneNode, float, float, float)} does for a shift.
     */
    private void applySimilar(RenderSceneNode node, Matrix4x4f sceneStep) {
        Matrix4x4f step = sceneSimilar(node, sceneStep);
        if (step == null) {
            return;
        }
        SceneSession session = node.session();
        NodeId id = node.sourceNode().id();
        Matrix4x4f recorded = session.editTransform(id);
        session.setTransform(id, recorded == null ? step : step.multiply(recorded));
    }

    /**
     * The nodes a drag of {@code nodes} has to write: every element that draws under them, listed once.
     *
     * <p>An edit delta is stored on one node and is applied only to that node's own placement, so a
     * delta written on an assembly moves nothing its children draw - the children were placed by the
     * transforms the file composed on the way down, before the delta. A drag that stopped at the
     * selected assembly would therefore leave the parts where they are, and a selection holding both
     * the assembly and one of its parts would still have to be written on that part. Walking down to
     * the elements that carry geometry is what makes a gizmo drag move what the user can see, and
     * listing each of them once is what keeps a part selected under its own assembly from being
     * stretched twice.</p>
     *
     * <p>The same walk the explosion uses, for the same reason.</p>
     */
    private static List<RenderSceneNode> drawersOf(Collection<? extends RenderSceneNode> nodes) {
        List<RenderSceneNode> drawers = new ArrayList<>();
        for (RenderSceneNode node : nodes) {
            if (node != null) {
                collectDrawers(node, drawers);
            }
        }
        return drawers.size() > 1 ? new ArrayList<>(new LinkedHashSet<>(drawers)) : drawers;
    }

    /**
     * Composes a step given in one node's own axes into its edit delta.
     *
     * <p>The node draws with {@code fileWorld · edit}, so a step already expressed in the node's axes
     * simply goes on the right: {@code edit · step}. That is why repeated nudges accumulate in the
     * direction the key was pressed rather than rotating into a new direction each time.</p>
     */
    private void applyEditTransform(RenderSceneNode node, Matrix4x4f nodeStep) {
        Matrix4x4f recorded = node.session().editTransform(node.sourceNode().id());
        recordEdit(node, recorded == null ? nodeStep : recorded.multiply(nodeStep));
    }

    /**
     * Stores {@code edit} as the node's edit delta and keeps any explosion it belongs to coherent.
     *
     * <p>A part that is currently spread out keeps its explosion: the pose just written becomes the
     * new home the spread is measured from, so moving one part of an opened assembly does not close
     * it, and pushing the slider back to zero still brings it to where the file places it.</p>
     */
    private void recordEdit(RenderSceneNode node, Matrix4x4f edit) {
        node.session().setTransform(node.sourceNode().id(), edit);
        int spread = indexOfExploded(node);
        if (spread >= 0 && !sharedSources().contains(node.sourceNode())) {
            float[] travel = explodedTravel.get(spread);
            Matrix4x4f undo = sceneShift(node, -travel[0], -travel[1], -travel[2]);
            explodedBaseline[spread] = undo == null ? edit : undo.multiply(edit);
        }
    }

    /** Where {@code node} sits in {@link #exploded}, or -1 while it is not part of an explosion. */
    private int indexOfExploded(RenderSceneNode node) {
        for (int i = 0; i < exploded.size(); i++) {
            if (exploded.get(i) == node) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Takes the selected nodes apart along the line they are arranged on, at
     * {@link #explosionFactor()}.
     *
     * <p>Equivalent to setting the factor to 1.0, which is the amount a person means by "explode it"
     * without further specification.</p>
     */
    public synchronized void explodeSelected() {
        setExplosionFactor(1.0f);
    }

    /**
     * Takes the selected nodes apart <em>along with everything beneath them</em>, at
     * {@link #explosionFactor()}.
     *
     * <p>Spreading a selection that holds one element would otherwise move that element nowhere: a
     * group of one has no direction to travel. Including the children gives the spread something to
     * separate, which is what a person means by "explode this subassembly".</p>
     */
    public synchronized void explodeSelectedWithChildren() {
        setExplosionFactorWithChildren(1.0f);
    }

    /**
     * How far the selected nodes are spread apart, as a multiple of the gap that separates them.
     *
     * <p>0.0 draws the assembly as the file places it. 1.0 moves each part away from the centre of the
     * selection by roughly the distance between the two nearest parts, which is the separation that
     * makes a stack of plates readable without scattering the assembly across the screen. Larger values
     * spread further; the value is kept rather than clamped, because a host driving a slider decides
     * how far its own users may go.</p>
     *
     * <p>Shared definitions receive a display-path shift rather than a file edit, so other occurrences
     * remain in place. The spread reaches the draw list and fit bounds; {@link #resetSelected()} or
     * {@link #discardAllEdits()} undoes it. Setting it back to the value it already has does nothing,
     * which lets a slider drag without accumulating.</p>
     *
     * @throws IllegalArgumentException if {@code factor} is not a finite number
     */
    public synchronized void setExplosionFactor(float factor) {
        setSelectedSpread(factor, null);
    }

    /** Only the outermost picks move; a selected child rides with its selected parent. */
    public synchronized List<RenderSceneNode> spreadSelection() {
        return selection.stream().filter(node -> {
            for (RenderSceneNode parent = node.parent(); parent != null; parent = parent.parent()) {
                if (selection.contains(parent)) {
                    return false;
                }
            }
            return true;
        }).toList();
    }

    /** Spreads selected subassemblies as units. A null axis allows motion in all directions. */
    public synchronized void setSelectedSpread(float factor, Axis axis) {
        List<RenderSceneNode> group = spreadSelection();
        applyExplosion(factor, group, axis);
    }

    /**
     * Spreads the selection <em>and everything beneath it</em> apart, at {@code factor}.
     *
     * <p>The difference matters for a selection of one: naming only that element gives the spread no
     * pair to measure a gap between, so it would open nothing. Naming its descendants too gives it
     * something to separate.</p>
     */
    public synchronized void setExplosionFactorWithChildren(float factor) {
        setExplosionFactor(factor, selectionWithDescendants());
    }

    /**
     * Spreads {@code group} apart instead of the selection, at {@code factor}.
     *
     * <p>"Explode the whole assembly" is as common as "explode what I selected", and reaching it by
     * selecting every root first would move the user's selection out from under them. The group is
     * remembered as the spread, so a slider driven afterwards keeps working on the same parts.</p>
     */
    public synchronized void setExplosionFactor(float factor,
            Collection<? extends RenderSceneNode> group) {
        setExplosionFactor(factor, group, null);
    }

    /** Spreads a named group, optionally constrained to a scene axis. */
    public synchronized void setExplosionFactor(float factor,
            Collection<? extends RenderSceneNode> group, Axis axis) {
        applyExplosion(factor, factor == 0 || group == null ? List.of() : spreadGroupOf(List.copyOf(group)), axis);
    }

    private void applyExplosion(float factor, List<RenderSceneNode> targets, Axis axis) {
        if (!Float.isFinite(factor)) {
            throw new IllegalArgumentException("An explosion needs a finite factor, got " + factor);
        }
        if (factor == 0) {
            setSpreads(List.of());
            return;
        }
        if (targets.size() < 2) {
            return;
        }
        List<Spread> next = new ArrayList<>(spreads);
        SpreadMode mode = SpreadMode.EQUAL_SPACING;
        if (!next.isEmpty() && next.getLast().targets().equals(targets)) {
            mode = next.removeLast().mode();
        }
        next.add(new Spread(targets, factor, axis, mode));
        setSpreads(next);
    }

    /** The ordered spread modifiers, oldest first. */
    public synchronized List<Spread> spreads() {
        return spreads;
    }

    public synchronized List<RenderSceneNode> assemblySpreadTargets() {
        return List.copyOf(spreadGroupOf(roots()));
    }

    /** Evaluate every modifier against the same unspread placement, including overlapping branches. */
    public synchronized void setSpreads(List<Spread> modifiers) {
        List<Spread> next = List.copyOf(modifiers);
        if (next.equals(spreads)) {
            return;
        }
        for (Spread modifier : next) {
            modifier.targets().forEach(this::requireOwnedByThisScene);
        }
        List<RenderSceneNode> previous = exploded;
        writeExplosion(true);
        Map<RenderSceneNode, float[]> travel = new LinkedHashMap<>();
        Set<SpreadLayout> layouts = new HashSet<>();
        for (Spread modifier : next) {
            var group = modifier.targets();
            var layout = new SpreadLayout(group, modifier.mode());
            layouts.add(layout);
            float[] vectors = spreadVectors.computeIfAbsent(layout, RenderScene::explosionShift);
            for (int i = 0; i < group.size(); i++) {
                float[] sum = travel.computeIfAbsent(group.get(i), ignored -> new float[3]);
                for (int d = 0; d < 3; d++) {
                    if (modifier.axis() == null || modifier.axis().ordinal() == d) {
                        sum[d] += vectors[i * 3 + d] * modifier.factor();
                    }
                }
            }
        }
        spreadVectors.keySet().retainAll(layouts);
        exploded = List.copyOf(travel.keySet());
        explodedBaseline = baselinesOf(exploded);
        explodedTravel = List.copyOf(travel.values());
        writeExplosion(false);
        spreads = next;
        notifyListeners(new Change(Change.Kind.TRANSFORM, exploded.isEmpty() ? previous.getLast() : exploded.getLast()));
    }

    private Set<SceneNode> sharedSources() {
        if (sharedSources == null) {
            sharedSources = new HashSet<>();
            Set<SceneNode> seen = new HashSet<>();
            for (RenderSceneNode node : nodes()) {
                if (!seen.add(node.sourceNode())) {
                    sharedSources.add(node.sourceNode());
                }
            }
        }
        return sharedSources;
    }

    /** The current {@link #setExplosionFactor(float)}. */
    public synchronized float explosionFactor() {
        return spreads.isEmpty() ? 0 : spreads.getLast().factor();
    }

    public synchronized Axis explosionAxis() {
        return spreads.isEmpty() ? null : spreads.getLast().axis();
    }

    /**
     * The elements the current spread is applied to, empty while nothing is exploded.
     *
     * <p>A host with a slider wants the slider to keep working on the parts it opened the assembly
     * with, even if the user has since clicked something else.</p>
     */
    public synchronized List<RenderSceneNode> explosionTargets() {
        return spreads.isEmpty() ? List.of() : spreads.getLast().targets();
    }

    /**
     * The group a spread actually opens.
     *
     * <p>A group of one has no pair to measure a gap between, so it is widened to the elements drawing
     * beneath it. Most assemblies load as a single root, which is exactly that case: "explode the whole
     * assembly" has to open what is under the root rather than move the root nowhere.</p>
     */
    private static List<RenderSceneNode> spreadGroupOf(List<RenderSceneNode> named) {
        if (named.size() != 1) {
            return named;
        }
        List<RenderSceneNode> widened = new ArrayList<>();
        for (RenderSceneNode node : named) {
            collectDrawers(node, widened);
        }
        return widened.size() >= 2 ? widened : named;
    }

    /** The selection and every element drawing under it, with no element listed twice. */
    private List<RenderSceneNode> selectionWithDescendants() {
        List<RenderSceneNode> selection = selection();
        List<RenderSceneNode> group = new ArrayList<>(selection.size());
        for (RenderSceneNode node : selection) {
            collectDrawers(node, group);
        }
        if (group.size() > 1) {
            group = new ArrayList<>(new LinkedHashSet<>(group)); // a selected parent and child overlap
        }
        return group;
    }

    /**
     * Appends {@code node} and everything drawing under it to {@code out}, breadth first.
     *
     * <p>Only elements that carry geometry are collected. An assembly node has no mesh of its own, and
     * moving it would move its children again on top of their own travel.</p>
     */
    private static void collectDrawers(RenderSceneNode node, List<RenderSceneNode> out) {
        List<RenderSceneNode> pending = new ArrayList<>();
        pending.add(node);
        for (int i = 0; i < pending.size(); i++) {
            RenderSceneNode current = pending.get(i);
            if (current.hasGeometry()) {
                out.add(current);
            }
            pending.addAll(current.children());
        }
    }

    /**
     * The travel one explosion step gives each node: the direction it sits away from the centre of the
     * group, scaled by the spacing of the group. {@link #sceneShift} turns that travel, measured in the
     * space the scene draws in, into the edit delta stored on the node.
     *
     * <p>Spacing is the larger of the gap a part typically has to its nearest neighbour and a tenth of
     * the group's own size, so the spread is both right for the parts and always large enough to see.
     * Equal spacing uses ordered positions, proportional spacing uses the actual offsets.</p>
     */
    private static float[] explosionShift(SpreadLayout layout) {
        List<RenderSceneNode> nodes = layout.targets();
        int count = nodes.size();
        DrawBounds[] boxes = new DrawBounds[count];
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        int measured = 0;
        for (int i = 0; i < count; i++) {
            DrawBounds box = boundsOfNode(nodes.get(i));
            boxes[i] = box;
            if (box == null) {
                continue;
            }
            minX = Math.min(minX, box.minX);
            minY = Math.min(minY, box.minY);
            minZ = Math.min(minZ, box.minZ);
            maxX = Math.max(maxX, box.maxX);
            maxY = Math.max(maxY, box.maxY);
            maxZ = Math.max(maxZ, box.maxZ);
            measured++;
        }
        if (measured < 2) {
            return new float[count * 3];
        }
        // A spread has to read as an exploded view at a glance, so the gap the parts actually have is
        // only the lower bound when it is generous: a group packed tighter than a tenth of its own size
        // still opens by that tenth.
        float extent = Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ));
        float spacing = Math.max(typicalNearestGap(boxes, count), 0.1f * extent);
        if (!(spacing > 0.0f)) {
            // Every part sits on one point: there is no arrangement to pull apart, and inventing a
            // direction would move the assembly rather than open it.
            return new float[count * 3];
        }
        if (layout.mode() == SpreadMode.EQUAL_SPACING) {
            return equalSpacingShift(boxes, extent, spacing);
        }
        float centreX = (minX + maxX) * 0.5f;
        float centreY = (minY + maxY) * 0.5f;
        float centreZ = (minZ + maxZ) * 0.5f;
        // The shift is applied as one move per node, so it is laid out per node too.
        float[] shift = new float[count * 3];
        for (int i = 0; i < count; i++) {
            DrawBounds box = boxes[i];
            if (box == null) {
                continue;
            }
            // One scale for every centre also separates neighbours on the same ray.
            float scale = 2 * spacing / extent;
            shift[i * 3] = (box.centerX() - centreX) * scale;
            shift[i * 3 + 1] = (box.centerY() - centreY) * scale;
            shift[i * 3 + 2] = (box.centerZ() - centreZ) * scale;
        }
        return shift;
    }

    /** Equal extra clearance between successive centre positions, not equal final gaps. */
    private static float[] equalSpacingShift(DrawBounds[] boxes, float extent, float spacing) {
        float[] shift = new float[boxes.length * 3];
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < boxes.length; i++) {
            if (boxes[i] != null) {
                order.add(i);
            }
        }
        int maxIntervals = 1;
        for (Axis axis : Axis.values()) {
            order.sort(java.util.Comparator.comparingDouble(i -> boxes[i].centre(axis)));
            float position = boxes[order.getFirst()].centre(axis);
            int rank = 0;
            for (int i : order) {
                float centre = boxes[i].centre(axis);
                // Ignore small round-off differences between nominally aligned instances.
                if (centre - position > extent * 1e-6f) {
                    rank++;
                    position = centre;
                }
                shift[i * 3 + axis.ordinal()] = rank;
            }
            for (int i : order) {
                shift[i * 3 + axis.ordinal()] -= rank * 0.5f;
            }
            maxIntervals = Math.max(maxIntervals, rank);
        }
        // Keep the outside travel bounded even when hundreds of positions are selected.
        float gap = 2 * spacing / maxIntervals;
        for (int i = 0; i < shift.length; i++) {
            shift[i] *= gap;
        }
        return shift;
    }

    /**
     * The gap a part of this group typically has to its closest neighbour: the median of the nearest
     * gap of every part.
     *
     * <p>Discounting size matters: a stack of ten thin plates a millimetre apart and a pair of engines
     * two metres apart should both open by an amount that looks right for them, so the measure is the
     * gap between the surfaces rather than between the centres.</p>
     *
     * <p>The median of the per-part nearest gaps, rather than the smallest gap in the whole group, is
     * what makes the spread visible. A real assembly always contains one pair of faces that nearly
     * touch — a washer resting on a flange, a clip snapped into a panel — and a spread measured by that
     * single contact opens the whole assembly by a fraction of a millimetre, which is how an explode
     * command comes to look as though it did nothing. The median asks the opposite question: how far is
     * a part from the part nearest it, for a typical part? Overlapping parts have no positive gap, so
     * they fall back to a tenth of their own size, which keeps a tightly packed group measurable.</p>
     *
     * <p>Cost is the {@code O(n²)} scan of the boxes, once when a spread is opened rather than on every
     * slider step; a two-thousand-part assembly is a few million subtractions.</p>
     */
    private static float typicalNearestGap(DrawBounds[] boxes, int count) {
        float[] nearest = new float[count];
        int measured = 0;
        for (int a = 0; a < count; a++) {
            DrawBounds first = boxes[a];
            if (first == null) {
                continue;
            }
            float smallest = Float.MAX_VALUE;
            for (int b = 0; b < count; b++) {
                DrawBounds second = boxes[b];
                if (b == a || second == null) {
                    continue;
                }
                float dx = first.centerX() - second.centerX();
                float dy = first.centerY() - second.centerY();
                float dz = first.centerZ() - second.centerZ();
                float distance = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
                float gap = distance - 0.5f * (first.extent() + second.extent());
                if (gap < 0.0f) {
                    gap = Math.min(first.extent(), second.extent()) * 0.1f; // overlapping: size is the clue
                }
                if (gap > 0.0f && gap < smallest) {
                    smallest = gap;
                }
            }
            if (smallest != Float.MAX_VALUE) {
                nearest[measured++] = smallest;
            }
        }
        if (measured == 0) {
            return 0.0f;
        }
        float[] gaps = measured == nearest.length ? nearest : Arrays.copyOf(nearest, measured);
        Arrays.sort(gaps);
        return gaps[gaps.length / 2];
    }

    /**
     * The box a node and everything under it draw in, or {@code null} when neither has geometry.
     *
     * <p>Each node is measured with its own {@link RenderSceneNode#modelTransform()}, which already
     * carries the path it is displayed under, so the walk only has to visit the subtree.</p>
     */
    private static DrawBounds boundsOfNode(RenderSceneNode node) {
        Box box = new Box();
        List<RenderSceneNode> pending = new ArrayList<>();
        pending.add(node);
        for (int i = 0; i < pending.size(); i++) {
            RenderSceneNode current = pending.get(i);
            RenderMesh mesh = current.mesh();
            if (mesh != null) {
                box.addAll(mesh.positions(), current.modelTransform().storage());
            }
            pending.addAll(current.children());
        }
        return box.isEmpty() ? null : new DrawBounds(box.minX, box.minY, box.minZ, box.maxX, box.maxY,
                box.maxZ);
    }

    /**
     * Writes the edit delta of every exploded element from scratch: the pose it had before the assembly
     * was opened, plus this factor's share of its travel.
     *
     * <p>Nothing is composed onto the spread currently stored, which is what keeps a slider dragged up
     * and down honest. Composing a shift and its inverse leaves a little rounding residue behind on
     * every pass, and that residue both counts as an edit and slowly walks the parts away from where
     * the file places them. Writing the delta from the remembered baseline gives the same matrix for
     * the same factor, and a factor of zero gives the baseline back exactly - including no edit at all
     * for a part that had none.</p>
     */
    private void writeExplosion(boolean restore) {
        Matrix4x4f sceneToFile = restore || exploded.isEmpty() ? Matrix4x4f.IDENTITY : orientation.inverted();
        for (int i = 0; i < exploded.size(); i++) {
            RenderSceneNode node = exploded.get(i);
            Matrix4x4f baseline = explodedBaseline[i];
            boolean shared = sharedSources().contains(node.sourceNode());
            if (restore) {
                if (!shared) {
                    node.session().setTransform(node.sourceNode().id(), baseline);
                }
                node.setPathSpread(null, true);
                continue;
            }
            float[] travel = explodedTravel.get(i);
            float dx = travel[0], dy = travel[1], dz = travel[2];
            if (dx == 0 && dy == 0 && dz == 0) {
                continue;
            }
            if (!shared) {
                Matrix4x4f spread = sceneShift(node, dx, dy, dz);
                if (spread == null) {
                    continue;
                }
                node.session().setTransform(node.sourceNode().id(),
                        baseline == null ? spread : spread.multiply(baseline));
            }
            if (shared || !node.children().isEmpty()) {
                Matrix4x4f step = Matrix4x4f.translation(dx / modelScale, dy / modelScale, dz / modelScale);
                node.setPathSpread(sceneToFile.multiply(step).multiply(orientation), shared);
            }
        }
    }

    /** The edit each node carries right now, {@code null} where it sits in its file pose. */
    private static Matrix4x4f[] baselinesOf(List<RenderSceneNode> nodes) {
        Matrix4x4f[] baselines = new Matrix4x4f[nodes.size()];
        for (int i = 0; i < baselines.length; i++) {
            RenderSceneNode node = nodes.get(i);
            baselines[i] = node.session().editTransform(node.sourceNode().id());
        }
        return baselines;
    }

    /** An axis-aligned box in scene units. */
    private record DrawBounds(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        float centre(Axis axis) {
            return switch (axis) {
                case X -> centerX();
                case Y -> centerY();
                case Z -> centerZ();
            };
        }

        float centerX() {
            return (minX + maxX) * 0.5f;
        }

        float centerY() {
            return (minY + maxY) * 0.5f;
        }

        float centerZ() {
            return (minZ + maxZ) * 0.5f;
        }

        float extent() {
            return Math.max(Math.max(maxX - minX, maxY - minY), maxZ - minZ);
        }
    }

    /** Running minimum and maximum, used only while measuring a subtree. */
    private static final class Box {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        private boolean empty = true;

        void addAll(float[] positions, float[] model) {
            for (int i = 0; i + 2 < positions.length; i += 3) {
                float x = positions[i], y = positions[i + 1], z = positions[i + 2];
                if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                    continue;
                }
                // Column-major: column c starts at 4*c, so the x row is m00, m01, m02, m03.
                float wx = model[0] * x + model[4] * y + model[8] * z + model[12];
                float wy = model[1] * x + model[5] * y + model[9] * z + model[13];
                float wz = model[2] * x + model[6] * y + model[10] * z + model[14];
                if (!Float.isFinite(wx) || !Float.isFinite(wy) || !Float.isFinite(wz)) {
                    continue;
                }
                empty = false;
                if (wx < minX) minX = wx;
                if (wy < minY) minY = wy;
                if (wz < minZ) minZ = wz;
                if (wx > maxX) maxX = wx;
                if (wy > maxY) maxY = wy;
                if (wz > maxZ) maxZ = wz;
            }
        }

        boolean isEmpty() {
            return empty;
        }
    }


    /**
     * Drops every edit on the selected nodes, restoring what the file says. An edit can be a hide or a
     * move, and clearing one may undo either, so both kinds are announced.
     *
     * <p>The whole selection is reset rather than just the anchor: a person who selected five parts,
     * moved them and pressed reset expects all five back where they were.</p>
     *
     * <p>Resetting part of an opened assembly closes the whole thing. Half an explosion is worse than
     * none: the parts that were not reset would stay floating with nothing left to bring them back.</p>
     */
    public synchronized void resetSelected() {
        if (selection.isEmpty()) {
            return;
        }
        endDrag(); // the poses a drag was measured from are about to be gone
        setSpreads(spreads.stream().filter(s -> Collections.disjoint(s.targets(), selection)).toList());
        for (RenderSceneNode node : selection) {
            hiddenOccurrences.remove(node);
            node.session().clearEdit(node.sourceNode().id());
        }
        RenderSceneNode anchor = selectedNode;
        notifyListeners(new Change(Change.Kind.VISIBILITY, anchor));
        notifyListeners(new Change(Change.Kind.TRANSFORM, anchor));
    }

    /** Forgets which parts an explosion was spread over, without touching their edits. */
    private void forgetExplosion() {
        for (RenderSceneNode node : exploded) {
            node.setPathSpread(null, true);
        }
        spreads = List.of();
        spreadVectors.clear();
        exploded = List.of();
        explodedTravel = List.of();
        explodedBaseline = new Matrix4x4f[0];
    }

    /** Drops the edits on every node of every session in the scene. */
    public synchronized void discardAllEdits() {
        endDrag(); // every baseline a drag was measured from is about to be gone
        hiddenOccurrences.clear();
        for (SceneSession session : sessions) {
            session.discardEdits();
        }
        // The spread lives in those edits, so it is gone with them; remembering it would leave a
        // later slider move trying to take back a spread that no longer exists.
        forgetExplosion();
        notifyListeners(new Change(Change.Kind.EDITS_DISCARDED, null));
    }

    /** How many nodes carry a viewer edit across the whole scene. */
    public synchronized int editCount() {
        int total = hiddenOccurrences.size();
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
     * The box around everything that would be drawn right now, in scene units.
     *
     * <p>This is the question a camera has to answer before it can place itself: how big is the thing,
     * and where is its middle. A renderer only measures it as a by-product of assembling a frame, so a
     * host that wants the answer before the first frame - to place a saved camera, to report a
     * measurement, to decide what a "fit" would do - otherwise has to walk the tree and multiply the
     * matrices itself.</p>
     *
     * <p>Hidden parts are left out, because that is what "what I can see" means; a part the user hid
     * should not drag the framing with it. Moved parts count where they now sit, since the box is
     * measured through the same matrices the draw uses.</p>
     *
     * @return the box, or {@link BoundingBox#EMPTY} when nothing visible holds geometry
     */
    public synchronized BoundingBox visibleGeometryBounds() {
        BoundingBox bounds = BoundingBox.EMPTY;
        for (RenderSceneNode node : visibleGeometryNodes()) {
            RenderMesh mesh = node.mesh();
            if (mesh == null) {
                continue;
            }
            bounds = bounds.merge(boundsOf(mesh.positions(), modelTransform(node).storage()));
        }
        return bounds;
    }

    /**
     * The box around {@code positions} as drawn under {@code model}, both column-major.
     *
     * <p>Done by hand rather than through a maths library because core carries no vector type: the
     * three rows of the matrix are written out, which is the same arithmetic a shader applies.</p>
     */
    private static BoundingBox boundsOf(float[] positions, float[] model) {
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        float maxZ = -Float.MAX_VALUE;
        for (int i = 0; i + 2 < positions.length; i += 3) {
            float x = positions[i];
            float y = positions[i + 1];
            float z = positions[i + 2];
            float wx = model[0] * x + model[4] * y + model[8] * z + model[12];
            float wy = model[1] * x + model[5] * y + model[9] * z + model[13];
            float wz = model[2] * x + model[6] * y + model[10] * z + model[14];
            minX = Math.min(minX, wx);
            minY = Math.min(minY, wy);
            minZ = Math.min(minZ, wz);
            maxX = Math.max(maxX, wx);
            maxY = Math.max(maxY, wy);
            maxZ = Math.max(maxZ, wz);
        }
        return new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ);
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

    /**
     * The multiplier on the ambient every part authored, which is how a host raises the floor of the
     * whole picture without touching a single material.
     *
     * <p>One by default: a scene that never asks for a global ambient is lit exactly as it was before
     * the idea existed. See {@link #setGlobalAmbient(float)}.</p>
     */
    public synchronized float globalAmbient() {
        return globalAmbient;
    }

    /**
     * Says how much ambient the renderer adds over each part's own, and tells the listeners.
     *
     * <p>The number scales the file's ambient rather than replacing it, so a part authored with a
     * floor of 0.2 sits at 0.2 under the default and at 0.04 if a host asks for 0.2. A host
     * reproducing a renderer whose global ambient was 0.2 asks for 0.2 and leaves the materials
     * alone; the two multiply, which is what that renderer did with its own material ambient.</p>
     *
     * @param globalAmbient the multiplier; 0 removes the authored floor entirely, and anything above
     *                      one washes the picture out, which is the host's business rather than a
     *                      value to be clamped away
     * @throws IllegalArgumentException if the number is not finite or is negative
     */
    public synchronized void setGlobalAmbient(float globalAmbient) {
        if (!Float.isFinite(globalAmbient) || globalAmbient < 0.0f) {
            throw new IllegalArgumentException("global ambient must be a finite number of at least 0, was "
                    + globalAmbient);
        }
        if (globalAmbient == this.globalAmbient) {
            return;
        }
        this.globalAmbient = globalAmbient;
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
     * Samples per pixel the surfaces drawing this scene should ask for.
     *
     * <p>0 means no multisampling. What a frame actually gets can be lower: a surface lowers the
     * request to the driver's {@code GL_MAX_SAMPLES}, and a surface with no multisampling at all draws
     * one sample per pixel. Read the result back from the surface when it matters.</p>
     */
    public synchronized int sampleCount() {
        return sampleCount;
    }

    /**
     * Says how many samples per pixel to ask for, and tells the listeners.
     *
     * <p>Changing this is not a redraw: a surface builds its colour and depth buffers at a sample count,
     * so a viewer has to rebuild them, which is why the change is announced as its own
     * {@link Change.Kind#ANTI_ALIASING} rather than folded in with the rest.</p>
     *
     * @param sampleCount one of {@link AntiAliasing#SUPPORTED_SAMPLE_COUNTS}
     * @throws IllegalArgumentException if it is not one of them — 3 is refused rather than rounded to 4,
     *                                  because a driver handed an unsupported count picks one silently
     */
    public synchronized void setSampleCount(int sampleCount) {
        AntiAliasing.requireSupportedSampleCount(sampleCount);
        if (sampleCount == this.sampleCount) {
            return;
        }
        this.sampleCount = sampleCount;
        notifyListeners(new Change(Change.Kind.ANTI_ALIASING, null));
    }

    /**
     * The colour this node draws with: the host's override if there is one, otherwise the file's.
     *
     * <p>The one accessor a renderer should use. A node's own {@link RenderSceneNode#material()} is what
     * the file said; this is what the picture should show.</p>
     */
    public synchronized NodeMaterial materialFor(RenderSceneNode node) {
        NodeMaterial override = materialOverrides.get(node);
        return override != null ? override : node.material();
    }

    /**
     * How this node's geometry reflects light: the host's override if there is one, otherwise the file's.
     *
     * <p>The matching accessor for {@link #materialFor(RenderSceneNode)}, and the one a renderer should
     * use. A file's authored reflection is the honest answer for a viewer that only reads files, but a
     * host that owns a material library — a host whose parts carry a Gouraud response
     * with its own specular colour and exponent — has to be able to say so, or every part in the picture
     * is drawn with Voyager's made-up gloss and the scene stops resembling the workspace it came
     * from.</p>
     */
    public synchronized NodeShading shadingFor(RenderSceneNode node) {
        NodeShading override = shadingOverrides.get(node);
        return override != null ? override : node.shading();
    }

    /**
     * Says how one node's surface reflects light, and tells the listeners.
     *
     * <p>Travels no further than the node named, exactly as a colour does: a library that answers for an
     * assembly's children individually would be overwritten by a host that answered for the assembly.</p>
     *
     * @throws NullPointerException     if either argument is null
     * @throws IllegalArgumentException if {@code node} belongs to another scene
     */
    public synchronized void setShading(RenderSceneNode node, NodeShading shading) {
        setShading(java.util.List.of(node), shading);
    }

    /**
     * Says how several nodes' surfaces reflect light, and tells the listeners <b>once</b>.
     *
     * <p>Passing {@link NodeShading#DEFAULT} is not the same as clearing: it pins the nodes to that
     * response, so a later clear still leaves them at Voyager's default rather than returning what the
     * file authored. Use {@link #clearShading(RenderSceneNode)} for that.</p>
     *
     * @param nodes   the nodes to answer for; every element must belong to this scene
     * @param shading the reflection to draw with
     * @throws NullPointerException     if either argument, or any element of {@code nodes}, is null
     * @throws IllegalArgumentException if any node belongs to another scene
     */
    public synchronized void setShading(Collection<? extends RenderSceneNode> nodes, NodeShading shading) {
        Objects.requireNonNull(nodes, "nodes");
        Objects.requireNonNull(shading, "shading");
        RenderSceneNode[] targets = nodes.toArray(new RenderSceneNode[0]);
        for (RenderSceneNode node : targets) {
            requireOwnedByThisScene(node);
        }
        Map<RenderSceneNode, NodeShading> next = new LinkedHashMap<>(shadingOverrides);
        for (RenderSceneNode node : targets) {
            next.put(node, shading);
        }
        if (next.equals(shadingOverrides)) {
            return;
        }
        shadingOverrides = Collections.unmodifiableMap(next);
        notifyListeners(new Change(Change.Kind.SHADING, targets.length == 1 ? targets[0] : null));
    }

    /**
     * Lets the file's own reflection back in for one node, and tells the listeners.
     *
     * <p>Does nothing when the node was never overridden, and announces nothing either, so a host can
     * offer "reset material" on any row without checking first.</p>
     */
    public synchronized void clearShading(RenderSceneNode node) {
        Objects.requireNonNull(node, "node");
        if (!shadingOverrides.containsKey(node)) {
            return;
        }
        Map<RenderSceneNode, NodeShading> next = new LinkedHashMap<>(shadingOverrides);
        next.remove(node);
        shadingOverrides = Map.copyOf(next);
        notifyListeners(new Change(Change.Kind.SHADING, node));
    }

    /** Drops every shading override, so the whole scene reflects the way its files authored. */
    public synchronized void clearAllShadings() {
        if (shadingOverrides.isEmpty()) {
            return;
        }
        shadingOverrides = Map.of();
        notifyListeners(new Change(Change.Kind.SHADING, null));
    }

    /** How many nodes currently reflect something other than what their files authored. */
    public synchronized int shadingOverrideCount() {
        return shadingOverrides.size();
    }

    /**
     * Repaints one node, and tells the listeners.
     *
     * <p>Only the node named changes: colour does not travel down a subtree on its own, because a file
     * that colours an assembly's children individually would be overwritten by a host that recoloured
     * the assembly. A host that wants the whole subtree painted says so by passing the subtree.</p>
     *
     * @throws NullPointerException     if either argument is null
     * @throws IllegalArgumentException if {@code node} belongs to another scene
     */
    public synchronized void setMaterial(RenderSceneNode node, NodeMaterial material) {
        setMaterial(java.util.List.of(node), material);
    }

    /**
     * Repaints several nodes at once, and tells the listeners <b>once</b>.
     *
     * <p>Passing {@link NodeMaterial#DEFAULT} is not the same as clearing: it pins the node to that grey,
     * so a later clear still leaves it grey rather than returning the file's colour. Use
     * {@link #clearMaterial(RenderSceneNode)} to let the file's colour back in.</p>
     *
     * @param nodes    the nodes to repaint; every element must belong to this scene
     * @param material the colour to draw them with
     * @throws NullPointerException     if either argument, or any element of {@code nodes}, is null
     * @throws IllegalArgumentException if any node belongs to another scene
     */
    public synchronized void setMaterial(Collection<? extends RenderSceneNode> nodes, NodeMaterial material) {
        Objects.requireNonNull(nodes, "nodes");
        Objects.requireNonNull(material, "material");
        RenderSceneNode[] targets = nodes.toArray(new RenderSceneNode[0]);
        for (RenderSceneNode node : targets) {
            requireOwnedByThisScene(node);
        }
        Map<RenderSceneNode, NodeMaterial> next = new LinkedHashMap<>(materialOverrides);
        for (RenderSceneNode node : targets) {
            next.put(node, material);
        }
        if (next.equals(materialOverrides)) {
            return;
        }
        materialOverrides = Collections.unmodifiableMap(next);
        notifyListeners(new Change(Change.Kind.MATERIAL, targets.length == 1 ? targets[0] : null));
    }

    /**
     * Lets the file's own colour back in for one node, and tells the listeners.
     *
     * <p>Does nothing when the node was never overridden, and announces nothing either, so a host can
     * offer "reset colour" on any row without checking first.</p>
     */
    public synchronized void clearMaterial(RenderSceneNode node) {
        Objects.requireNonNull(node, "node");
        if (!materialOverrides.containsKey(node)) {
            return;
        }
        Map<RenderSceneNode, NodeMaterial> next = new LinkedHashMap<>(materialOverrides);
        next.remove(node);
        materialOverrides = Map.copyOf(next);
        notifyListeners(new Change(Change.Kind.MATERIAL, node));
    }

    /** Drops every override, so the whole scene wears the colours the files gave it. */
    public synchronized void clearAllMaterials() {
        if (materialOverrides.isEmpty()) {
            return;
        }
        materialOverrides = Map.of();
        notifyListeners(new Change(Change.Kind.MATERIAL, null));
    }

    /** How many nodes are currently overridden. Zero means the scene is entirely the file's colours. */
    public synchronized int materialOverrideCount() {
        return materialOverrides.size();
    }

    /**
     * Fails unless {@code node} is one of this scene's nodes.
     *
     * <p>A scene keys its overrides by node identity, so a node from another scene would be accepted,
     * stored, and never drawn - a silent no-op that looks like a broken colour picker.</p>
     */
    private void requireOwnedByThisScene(RenderSceneNode node) {
        Objects.requireNonNull(node, "node");
        if (node.scene() != this) {
            throw new IllegalArgumentException("the node belongs to another scene");
        }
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
     * @param inheritedShading  the nearest shading above this node, null when none was found yet
     * @param discardedTiers    nodes a level-of-detail selection rejected, which are not part of the
     *                          graph at all: their whole subtree is skipped
     */
    private static RenderSceneNode buildNode(RenderScene scene, SceneSession session, SceneNode sourceNode,
            Map<NodeId, RenderMesh> meshes, Set<Integer> path, Matrix4x4f parentWorld,
            NodeMaterial inheritedMaterial, NodeShading inheritedShading, Set<NodeId> discardedTiers) {
        path.add(sourceNode.objectId());
        // Composed along the path this node is reached by, not read from the snapshot: the snapshot
        // stores one world matrix per node, and a part instanced in forty places needs forty.
        Matrix4x4f world = parentWorld.multiply(sourceNode.localTransform());
        // A JT file colours the instance, not the shape it instances, so the nearest material going
        // up the display path wins and the shape's own attribute is only a fallback.
        NodeMaterial resolved = sourceNode.material() != null ? sourceNode.material() : inheritedMaterial;
        // The file states the colour and the reflection in one record, so the shading travels the same
        // route down the display path and inherits the same way.
        NodeShading resolvedShading = sourceNode.shading() != null ? sourceNode.shading() : inheritedShading;
        RenderMesh mesh = meshes.computeIfAbsent(sourceNode.id(), id -> decodeMesh(sourceNode));
        RenderSceneNode renderNode = new RenderSceneNode(scene, session, sourceNode, mesh, world,
                resolved == null ? NodeMaterial.DEFAULT : resolved,
                resolvedShading == null ? NodeShading.DEFAULT : resolvedShading);

        for (SceneNode sourceChild : sourceNode.children()) {
            if (isSceneGraphNode(sourceChild) && !path.contains(sourceChild.objectId())
                    && !discardedTiers.contains(sourceChild.id())) {
                renderNode.addChild(buildNode(scene, session, sourceChild, meshes, path, world, resolved,
                        resolvedShading, discardedTiers));
            }
        }
        // The instance's own placement is the transform just composed, so hanging the target's
        // subtree here is what puts a repeated part where the file says it sits.
        SceneNode target = sourceNode.instanceTarget();
        if (target != null && !path.contains(target.objectId()) && !discardedTiers.contains(target.id())) {
            renderNode.addChild(buildNode(scene, session, target, meshes, path, world, resolved,
                    resolvedShading, discardedTiers));
        }
        path.remove(sourceNode.objectId());
        return renderNode;
    }

    /**
     * Copies one hub {@link MeshView} into the interleaved layout the driver wants, rejecting a
     * mesh whose stored positions or indices are unusable rather than drawing garbage.
     *
     * <p>A mesh that authored a normal per triangle corner is laid out corner by corner instead of
     * vertex by vertex, because the normals of a crease belong to the corner, not to the position it
     * shares. {@link #decodeAuthoredNormals} un-welds it; the path here keeps the file's own welding
     * and such a mesh is shaded from the planes of its triangles.</p>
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
            RenderMesh authored = decodeAuthoredNormals(mesh, indexCount);
            if (authored != null) {
                return authored;
            }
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

    /**
     * Lays out a mesh that authored a normal per triangle corner, one output vertex per distinct
     * (position, normal) pair, or returns {@code null} when the mesh authored none or what it
     * authored cannot be used.
     *
     * <p>The corner stream is read rather than the triangle stream, because a corner is where a JT
     * file can state a normal: it names the position it shares and the normal it wants, so the two
     * streams never have to agree about ordering. Interning on the pair is what keeps a crease sharp
     * without inflating the mesh the way one slot per corner would — a cylinder's side shares each
     * position between two triangles that want the same normal, so it stays welded, while a
     * cylinder's rim wants two normals at one position and is split.</p>
     *
     * <p>Refusing the whole mesh over one unusable normal is deliberate: a half-normal mesh would
     * shade some corners from the authored surface and others from the triangle's plane, which reads
     * as a lighting artefact rather than as the fallback it is.</p>
     */
    private static RenderMesh decodeAuthoredNormals(MeshView mesh, int triangleIndexCount) {
        int cornerCount = mesh.cornerCount();
        if (cornerCount == 0 || cornerCount % 3 != 0 || !mesh.hasNormals() || cornerCount != triangleIndexCount) {
            // The corner stream describes the same triangles the index stream walks; the two
            // disagreeing means the file's topology is not what both decoders assume.
            return null;
        }
        int vertexCount = mesh.vertexCount();
        int normalCount = mesh.normalCount();
        PairInterner pairs = new PairInterner(cornerCount);
        for (int corner = 0; corner < cornerCount; corner++) {
            int vertex = mesh.corner(corner);
            int normal = mesh.cornerNormal(corner);
            if (vertex < 0 || vertex >= vertexCount || normal < 0 || normal >= normalCount) {
                return null;
            }
            pairs.intern(vertex, normal);
        }
        int outputVertexCount = pairs.count();
        float[] positions = new float[outputVertexCount * 3];
        float[] normals = new float[outputVertexCount * 3];
        boolean[] written = new boolean[outputVertexCount];
        int[] triangleIndices = new int[cornerCount];
        for (int corner = 0; corner < cornerCount; corner++) {
            int vertex = mesh.corner(corner);
            int normal = mesh.cornerNormal(corner);
            int slot = pairs.intern(vertex, normal);
            triangleIndices[corner] = slot;
            if (written[slot]) {
                continue;
            }
            written[slot] = true;
            float x = mesh.x(vertex);
            float y = mesh.y(vertex);
            float z = mesh.z(vertex);
            float nx = mesh.normalComponent(normal, 0);
            float ny = mesh.normalComponent(normal, 1);
            float nz = mesh.normalComponent(normal, 2);
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
                    || !Float.isFinite(nx) || !Float.isFinite(ny) || !Float.isFinite(nz)) {
                return null;
            }
            double length = Math.sqrt((double) nx * nx + (double) ny * ny + (double) nz * nz);
            if (length < 1e-6) {
                return null;
            }
            float inverse = (float) (1.0 / length);
            positions[slot * 3] = x;
            positions[slot * 3 + 1] = y;
            positions[slot * 3 + 2] = z;
            normals[slot * 3] = nx * inverse;
            normals[slot * 3 + 1] = ny * inverse;
            normals[slot * 3 + 2] = nz * inverse;
        }
        if (triangleIndexCount != cornerCount) {
            // The corner stream describes the same triangles the index stream walks, and the two
            // disagreeing means the file's topology is not what both decoders assume.
            return null;
        }
        return new RenderMesh(positions, triangleIndices, normals);
    }

    /**
     * Numbers distinct {@code (vertex, normal)} pairs, in order of first appearance.
     *
     * <p>Open addressing over two parallel arrays rather than a {@code HashMap<Long, Integer>}: a
     * tessellation interns one entry per corner, and boxing a key and a value per corner of a
     * quarter-million-triangle part costs more than the decode it is part of.</p>
     */
    private static final class PairInterner {
        private final long[] keys;
        private final int[] slots;
        private int count;

        PairInterner(int expectedPairs) {
            int capacity = 16;
            while (capacity < expectedPairs * 2 && capacity < (1 << 28)) {
                capacity <<= 1;
            }
            keys = new long[capacity];
            slots = new int[capacity];
            Arrays.fill(slots, -1);
        }

        /** The number of this pair, appending it when it has not been seen. */
        int intern(int vertex, int normal) {
            long key = ((long) vertex << 32) | (normal & 0xffffffffL);
            int mask = keys.length - 1;
            int index = mix(key) & mask;
            while (slots[index] != -1) {
                if (keys[index] == key) {
                    return slots[index];
                }
                index = (index + 1) & mask;
            }
            keys[index] = key;
            slots[index] = count;
            return count++;
        }

        int count() {
            return count;
        }

        /** Spreads the low bits of a key whose two halves are small counters. */
        private static int mix(long key) {
            long hashed = key * 0x9E3779B97F4A7C15L;
            return (int) (hashed ^ (hashed >>> 32));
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
