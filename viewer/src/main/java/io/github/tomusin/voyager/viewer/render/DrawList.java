package io.github.tomusin.voyager.viewer.render;

import io.github.tomusin.voyager.core.Light;
import io.github.tomusin.voyager.core.LightKind;
import io.github.tomusin.voyager.core.NodeShading;
import io.github.tomusin.voyager.core.hub.RenderMesh;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * What a scene contributes to the next frame: the meshes to draw, in scene order, the volume that
 * encloses them, and the lights that reach them.
 *
 * <p>Building this touches no OpenGL, which is what lets the viewer decide what to draw with no
 * context available — the case the headless tests cover, and the case an embedding host hits before
 * its widget is realized.</p>
 *
 * <h2>Why the lights are chosen here</h2>
 *
 * <p>A scene may register more lights than the shader can evaluate, so someone has to decide which
 * ones a given frame uses. That happens here, once per frame, rather than inside the renderer: this
 * is the only place the centre of what is being drawn is known, and deciding it without a driver is
 * what makes the rule testable. {@link #lights()} is already trimmed to what the frame will
 * evaluate, in the order the shader should see them.</p>
 *
 * @param entries one entry per visible mesh, in scene order
 * @param centerX scene centre x
 * @param centerY scene centre y
 * @param centerZ scene centre z
 * @param extent  longest side of the enclosing box, never below {@link #MINIMUM_EXTENT}
 * @param sizeX   the box's size along x
 * @param sizeY   the box's size along y
 * @param sizeZ   the box's size along z
 * @param lights  the lights this frame evaluates, at most {@code RenderScene.maxLights()} of them;
 *                empty means the renderer's built-in studio look
 * @param globalAmbient the multiplier on each entry's authored ambient; 1 leaves it alone
 */
public record DrawList(List<Entry> entries, float centerX, float centerY, float centerZ, float extent,
        float sizeX, float sizeY, float sizeZ, List<Light> lights, float globalAmbient) {

    /**
     * A list framed on a box as wide as it is tall, for callers that measured only the longest side.
     * {@link Camera#fitAll} then fits a sphere rather than the part, which is safe but leaves margin.
     */
    public DrawList(List<Entry> entries, float centerX, float centerY, float centerZ, float extent) {
        this(entries, centerX, centerY, centerZ, extent, extent, extent, extent, List.of(),
                RenderScene.DEFAULT_GLOBAL_AMBIENT);
    }

    /** A list with no registered lights, which is what a scene that defines none asks for. */
    public DrawList(List<Entry> entries, float centerX, float centerY, float centerZ, float extent,
            float sizeX, float sizeY, float sizeZ) {
        this(entries, centerX, centerY, centerZ, extent, sizeX, sizeY, sizeZ, List.of(),
                RenderScene.DEFAULT_GLOBAL_AMBIENT);
    }

    /** A list drawn under lights, leaving the file's ambient alone. */
    public DrawList(List<Entry> entries, float centerX, float centerY, float centerZ, float extent,
            float sizeX, float sizeY, float sizeZ, List<Light> lights) {
        this(entries, centerX, centerY, centerZ, extent, sizeX, sizeY, sizeZ, lights,
                RenderScene.DEFAULT_GLOBAL_AMBIENT);
    }

    public DrawList {
        lights = lights == null ? List.of() : List.copyOf(lights);
        globalAmbient = Float.isFinite(globalAmbient) && globalAmbient >= 0.0f ? globalAmbient
                : RenderScene.DEFAULT_GLOBAL_AMBIENT;
    }

    /**
     * A floor on the extent. A flat part, or a scene holding a single point, has a zero-width box,
     * and a zero extent collapses the camera distance, the projection matrix and the shader's
     * coordinate-colour divide.
     */
    public static final float MINIMUM_EXTENT = 1e-6f;

    /** The colour a mesh without a material is drawn in. */
    public static final float[] DEFAULT_RGBA = {0.48f, 0.48f, 0.48f, 1.0f};

    /**
     * How a mesh without a material reflects light: the ten components of {@link NodeShading#DEFAULT}
     * in upload order, which are the constants the shader used to hardcode.
     */
    public static final float[] DEFAULT_SHADING = NodeShading.DEFAULT.toFloatArray();

    /**
     * @param node        the node being drawn, for picking and for the status line; null when the
     *                    geometry belongs to no node, which is how the standalone demo passes bare
     *                    coordinate arrays
     * @param mesh        decoded geometry, never null
     * @param selected    whether to draw it highlighted
     * @param modelMatrix sixteen column-major floats placing the mesh in the scene, edits included
     * @param rgba        the colour to draw with, four floats in [0,1]; never null, and an alpha
     *                    below 1 means the entry is drawn after the opaque ones, blended
     * @param shading     how the surface reflects light, ten floats: ambient, specular and emission rgb
     *                    followed by the shininess exponent; never null
     */
    public record Entry(RenderSceneNode node, RenderMesh mesh, boolean selected, float[] modelMatrix,
            float[] rgba, float[] shading) {

        public Entry {
            rgba = rgba == null ? DEFAULT_RGBA.clone() : rgba;
            shading = shading == null ? DEFAULT_SHADING.clone() : shading;
        }

        /** An entry that draws in the fallback colour, for callers with no scene behind them. */
        public Entry(RenderSceneNode node, RenderMesh mesh, boolean selected, float[] modelMatrix) {
            this(node, mesh, selected, modelMatrix, DEFAULT_RGBA.clone(), DEFAULT_SHADING.clone());
        }

        /** An entry whose reflection the caller does not name, so it gets the shader's old response. */
        public Entry(RenderSceneNode node, RenderMesh mesh, boolean selected, float[] modelMatrix,
                float[] rgba) {
            this(node, mesh, selected, modelMatrix, rgba, DEFAULT_SHADING.clone());
        }

        /** True when anything behind this entry should show through it. */
        public boolean translucent() {
            return rgba[3] < 1.0f;
        }
    }

    /**
     * The frame {@code scene} asks for.
     *
     * <p>Hidden nodes and nodes with unusable geometry are left out of {@code entries}, but the
     * bounding box covers every node that has geometry, hidden or not, so hiding something never
     * jumps the camera.</p>
     *
     * <p>The lights are the scene's, trimmed to {@code maxLights()} by distance from the centre of
     * that box — see {@link #chooseLights(List, int, float, float, float)}.</p>
     */
    public static DrawList from(RenderScene scene) {
        List<Entry> entries = new ArrayList<>();
        BoundingBox bounds = new BoundingBox();

        for (RenderSceneNode node : scene.nodes()) {
            RenderMesh mesh = node.mesh();
            if (mesh == null) {
                continue;
            }
            float[] model = scene.modelTransform(node).storage();
            bounds.addAll(mesh.positions(), model);
            if (node.visible()) {
                entries.add(new Entry(node, mesh, scene.isHighlighted(node), model,
                        scene.materialFor(node).rgba(),
                        scene.shadingFor(node).toFloatArray()));
            }
        }

        DrawList frame = of(entries, bounds);
        return new DrawList(frame.entries(), frame.centerX(), frame.centerY(), frame.centerZ(),
                frame.extent(), frame.sizeX(), frame.sizeY(), frame.sizeZ(),
                chooseLights(scene.lights(), scene.maxLights(), frame.centerX(), frame.centerY(),
                        frame.centerZ()),
                scene.globalAmbient());
    }

    /** Assembles a draw list from entries the caller assembled by hand. */
    public static DrawList of(List<Entry> entries, BoundingBox bounds) {
        if (bounds.isEmpty()) {
            return new DrawList(entries, 0.0f, 0.0f, 0.0f, MINIMUM_EXTENT);
        }
        return new DrawList(entries, bounds.centerX(), bounds.centerY(), bounds.centerZ(),
                Math.max(bounds.extent(), MINIMUM_EXTENT), bounds.sizeX(), bounds.sizeY(), bounds.sizeZ());
    }

    /**
     * Trims {@code registered} to the lights one frame evaluates.
     *
     * <p>Every {@link LightKind#DIRECTIONAL} light is kept: it has no position, so it is equally near
     * whatever is being drawn, and dropping one because a lamp elsewhere happened to be closer would
     * be arbitrary. The remaining slots go to the nearest local lights, measured from the centre of
     * what is on screen. A local light at a non-finite position cannot be measured, so it is never
     * chosen while a usable one is registered.</p>
     *
     * <p>Registration order breaks ties, which keeps a frame stable: the same scene drawn twice is
     * lit the same way instead of flickering between two equally distant lamps.</p>
     *
     * @param maxLights slots available; 0 returns an empty list, which is the built-in look
     * @return at most {@code maxLights} lights — the directional ones in registration order, then the
     *         local ones nearest first
     */
    public static List<Light> chooseLights(List<Light> registered, int maxLights, float centerX,
            float centerY, float centerZ) {
        if (registered == null || registered.isEmpty() || maxLights <= 0) {
            return List.of();
        }
        int count = registered.size();
        boolean[] taken = new boolean[count];
        int[] rank = new int[count];
        float[] distance = new float[count];
        for (int i = 0; i < count; i++) {
            Light light = registered.get(i);
            rank[i] = rank(light);
            distance[i] = rank[i] == 1 ? distanceSquared(light, centerX, centerY, centerZ) : 0.0f;
        }
        List<Light> chosen = new ArrayList<>(Math.min(maxLights, count));
        // One scan per slot rather than a sort: the registered list can be long, but the number of
        // slots is capped at the shader's array size, so this is count * 8 cheap comparisons and it
        // allocates nothing beyond the result.
        while (chosen.size() < maxLights) {
            int best = -1;
            for (int i = 0; i < count; i++) {
                if (taken[i] || rank[i] < 0) {
                    continue;
                }
                if (best < 0 || rank[i] < rank[best]
                        || (rank[i] == rank[best] && Float.compare(distance[i], distance[best]) < 0)) {
                    best = i;
                }
            }
            if (best < 0) {
                break;
            }
            taken[best] = true;
            chosen.add(registered.get(best));
        }
        return chosen;
    }

    /**
     * Which kind of slot a light competes for: 0 for a directional light, which is always kept, 1 for
     * a local one, which competes on distance, and -1 for a local light that cannot be measured.
     */
    private static int rank(Light light) {
        if (light.kind() == LightKind.DIRECTIONAL) {
            return 0;
        }
        if (!Float.isFinite(light.positionX()) || !Float.isFinite(light.positionY())
                || !Float.isFinite(light.positionZ())) {
            return -1;
        }
        return 1;
    }

    private static float distanceSquared(Light light, float centerX, float centerY, float centerZ) {
        float dx = light.positionX() - centerX;
        float dy = light.positionY() - centerY;
        float dz = light.positionZ() - centerZ;
        return dx * dx + dy * dy + dz * dz;
    }

    /**
     * The box that encloses a node and everything hanging below it, in scene space.
     *
     * <p>This is what a "zoom to selection" measures. Each node contributes its own mesh through its
     * own {@link RenderSceneNode#modelTransform()}, so a moved or scaled part frames where it actually
     * draws rather than where the file put it.</p>
     *
     * <p>Hidden descendants count, exactly as they do in {@link #from(RenderScene)}: hiding a bolt
     * should not change how much of the assembly a fit shows. A node with no geometry of its own still
     * contributes whatever its children have, which is what makes fitting a picked group work.</p>
     *
     * @return an empty box when the subtree holds no usable geometry, which callers leave the camera alone
     */
    public static BoundingBox boundsOf(RenderSceneNode node) {
        BoundingBox bounds = new BoundingBox();
        if (node == null) {
            return bounds;
        }
        // An explicit stack rather than recursion: an assembly can be thousands of instances deep,
        // and a fit is not the place to discover the stack limit.
        List<RenderSceneNode> pending = new ArrayList<>();
        pending.add(node);
        for (int i = 0; i < pending.size(); i++) {
            RenderSceneNode current = pending.get(i);
            RenderMesh mesh = current.mesh();
            if (mesh != null) {
                bounds.addAll(mesh.positions(), current.modelTransform().storage());
            }
            pending.addAll(current.children());
        }
        return bounds;
    }

    /** The distinct meshes on the draw list, for the buffer cache's bookkeeping. */
    public Set<RenderMesh> meshes() {
        Set<RenderMesh> distinct = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Entry entry : entries) {
            distinct.add(entry.mesh());
        }
        return distinct;
    }

    /** Axis-aligned box in scene space, built from mesh-space vertices through a model matrix. */
    public static final class BoundingBox {
        private float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        private float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        private boolean empty = true;

        /**
         * @param positions x,y,z triples in the node's own space; non-finite entries are skipped
         * @param model     sixteen column-major floats, the node's transform
         */
        public void addAll(float[] positions, float[] model) {
            for (int i = 0; i + 2 < positions.length; i += 3) {
                float x = positions[i], y = positions[i + 1], z = positions[i + 2];
                if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) {
                    continue; // a bad dequantization must not decide where the camera sits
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

        public boolean isEmpty() {
            return empty;
        }

        /** Forget every vertex, so the box can be filled with the next node's geometry. */
        public void clear() {
            minX = Float.MAX_VALUE;
            minY = Float.MAX_VALUE;
            minZ = Float.MAX_VALUE;
            maxX = -Float.MAX_VALUE;
            maxY = -Float.MAX_VALUE;
            maxZ = -Float.MAX_VALUE;
            empty = true;
        }

        /** Smallest x. {@code Float.MAX_VALUE} for an empty box. */
        public float minX() {
            return minX;
        }

        /** Smallest y. {@code Float.MAX_VALUE} for an empty box. */
        public float minY() {
            return minY;
        }

        /** Smallest z. {@code Float.MAX_VALUE} for an empty box. */
        public float minZ() {
            return minZ;
        }

        /** Largest x. {@code -Float.MAX_VALUE} for an empty box. */
        public float maxX() {
            return maxX;
        }

        /** Largest y. {@code -Float.MAX_VALUE} for an empty box. */
        public float maxY() {
            return maxY;
        }

        /** Largest z. {@code -Float.MAX_VALUE} for an empty box. */
        public float maxZ() {
            return maxZ;
        }

        public float centerX() {
            return (minX + maxX) * 0.5f;
        }

        public float centerY() {
            return (minY + maxY) * 0.5f;
        }

        public float centerZ() {
            return (minZ + maxZ) * 0.5f;
        }

        public float extent() {
            return Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ));
        }

        /** Size along x. Zero for an empty box. */
        public float sizeX() {
            return empty ? 0.0f : maxX - minX;
        }

        /** Size along y. Zero for an empty box. */
        public float sizeY() {
            return empty ? 0.0f : maxY - minY;
        }

        /** Size along z. Zero for an empty box. */
        public float sizeZ() {
            return empty ? 0.0f : maxZ - minZ;
        }
    }
}
