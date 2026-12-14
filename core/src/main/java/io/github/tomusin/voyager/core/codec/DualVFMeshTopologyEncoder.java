package io.github.tomusin.voyager.core.codec;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Encodes a closed triangle mesh into the symbol streams of the JT TopoMesh
 * Topologically Compressed representation.
 *
 * <p>The coder stores a mesh as a bipartite graph: one coder vertex per triangle
 * (always valence three, one slot per corner) and one coder face per unique vertex
 * (its degree is that vertex's valence). Writing therefore means walking that graph
 * the same way {@link DualVFMeshTopologyDecoder} reads it: a face degree is counted in
 * the context of the vertex being read, an attribute mask in the context of the face's
 * degree, and a face that already exists is encoded as a split against the active-face
 * window rather than as a new degree. Keeping the two walks identical is what makes the
 * streams decodable — the decoder re-derives every slot from the graph, so the encoder
 * may not choose its own layout.
 *
 * <p>A face names its normals through an attribute mask: one bit per corner, and the number of set
 * bits is how many normals the face owns. The decoder walks the mask in slot order, counting set
 * bits and wrapping that count modulo the face's attribute count, so the only partition of a face's
 * corners the format can express is its <em>cyclic runs</em>: a normal is named at the slot where a
 * run of equal normals starts and is shared by the rest of the run. The encoder therefore sets a bit
 * exactly at those run starts, which is what keeps a file that shares a normal across the corners of
 * a face small instead of storing it once per corner. A normal reused on two separated runs has to be
 * stored twice, because no mask can join non-adjacent slots.
 *
 * <p>A vertex's triangles must form a single closed cycle. That is what a two-manifold gives,
 * and it is what the representation asks for: the coder and {@link DualVFMeshTopologyDecoder}
 * both treat a vertex's face array as circular, stepping off its last slot back onto its first,
 * and neither carries an end marker for an open fan. An open mesh is closed the way the format
 * prescribes: each boundary loop is capped by a <em>cover face</em>, which in this bipartite
 * coder is an extra dual <em>vertex</em> — one per loop, valence equal to the loop's edge count,
 * {@code vertexFlags = 1} and {@code vertexGroup = -1} — adjacent to every weld on the loop.
 * Each boundary weld's face therefore gains one slot, and the cover vertex's own face ring is the
 * loop traversed against the mesh's winding, which is what makes the cap face point the other way.
 * The decoder drops both again: it skips a dual vertex whose group is negative when collecting
 * corners and whose flag is set when emitting primal triangles, so the cover never reaches the
 * mesh that is read back.
 *
 * <p>A vertex whose triangles pinched into two cycles, an edge used twice in the same direction,
 * a weld that two different boundary loops touch, and a triangle that repeats a vertex are refused.
 * Each throws with the reason.
 */
public final class DualVFMeshTopologyEncoder {
    private static final int INLINE_MASK_BITS = 64;
    private static final int ACTIVE_SCAN_WIDTH = 16;
    /** Marks the cap slot a boundary weld's ring gains, standing for that loop's cover face. */
    private static final int COVER = -1;

    /**
     * The symbol streams, in the order the rep data record reads them. {@code faceAttributeMasks}
     * holds the eight mask contexts; for context 7 the value is the low half of the 64-bit mask and
     * {@code faceAttributeMaskHigh} carries the high half, which the decoder recombines. Faces too
     * wide for a 64-bit mask carry their bits in {@code highDegreeFaceAttributeMasks}.
     *
     * @param faceAttributeMaskAux the third context-7 field, which only exists below JT 10.x, where
     *                             each of the three fields is thirty bits wide and this one carries
     *                             the last four; it is empty for a JT 10.x encoding
     */
    public record Streams(
            int[][] faceDegrees,
            int[] vertexValences,
            int[] vertexGroups,
            int[] vertexFlags,
            int[][] faceAttributeMasks,
            int[] faceAttributeMaskHigh,
            int[] faceAttributeMaskAux,
            int[] highDegreeFaceAttributeMasks,
            int[] splitFaceSyms,
            int[] splitFacePositions) {
    }

    /**
     * The encoded streams plus the vertex records the coder implies. {@code positions} has one
     * entry per coder face in creation order and {@code normals} one per face attribute, which is
     * exactly how the rep data record's coordinate and normal arrays are ordered. Because the coder
     * names a primal vertex by its face, the coordinate index space is the coder's face order, not
     * the order of the caller's array; {@code faceToVertex} maps each coordinate index back to the
     * entry of {@code coords} it came from, and {@code cornerOfAttribute} maps each normal index
     * back to the corner of {@code triangles} its normal was taken from.
     */
    public record Result(Streams streams, float[] positions, float[] normals, int[] faceToVertex,
            int[] cornerOfAttribute) {
    }

    private DualVFMeshTopologyEncoder() {
    }

    /**
     * @param vertexCount   the number of entries in {@code coords}
     * @param coords        planar vertex positions, {@code [x…, y…, z…]}
     * @param triangles     flat triangle vertex indices, three per triangle
     * @param cornerNormals planar per-corner normals, {@code [x…, y…, z…]}, or null to encode a
     *                      mesh whose faces carry no attributes
     * @throws IllegalArgumentException when the mesh is not a closed two-manifold
     */
    public static Result encode(int vertexCount, float[] coords, int[] triangles, float[] cornerNormals) {
        return encode(vertexCount, coords, triangles, cornerNormals, 10);
    }

    /**
     * @param majorVersion  the JT major version the streams are destined for; below 10.x a wide
     *                      face's attribute mask is split into three thirty-bit fields instead of
     *                      two thirty-two-bit ones
     */
    public static Result encode(int vertexCount, float[] coords, int[] triangles, float[] cornerNormals,
                                int majorVersion) {
        return new Encoder(vertexCount, coords, triangles, cornerNormals, majorVersion).run();
    }

    private static final class Encoder {
        private final int vertexCount;
        private final float[] coords;
        private final int[] triangles;
        private final float[] cornerNormals;
        private final int triangleCount;
        private final boolean hasNormals;

        private int[] weldOfCorner;
        private int weldCount;
        private int[] weldBits;
        /** For each weld, the index in {@code coords} whose bits produced it. */
        private int[] weldToSource;
        private int[] incidentOfWeld;
        private int[] firstTriangleOfWeld;
        private int[][] rings;
        private Map<EdgeKey, Integer> edgeCorners;
        /** For each weld, the boundary loop that touches it, or -1. */
        private int[] coverLoopOfWeld;
        /** Per boundary loop, the welds it walks in the order the cover vertex names them. */
        private int[][] coverWelds = new int[0][];
        /** Per boundary loop, the coder vertex capping it, once the walk has created it. */
        private int[] coverVertexOfLoop = new int[0];
        /** For each coder vertex, the loop it caps, or -1 for an ordinary triangle vertex. */
        private int[] loopOfCoverVertex = new int[0];
        /**
         * Per cover coder vertex, the vertices of its loop in the order its face slots name them,
         * rotated so the face that created it sits at slot zero. Null for an ordinary vertex.
         */
        private int[][] coverWeldOrderOfVertex;
        /** How many boundary loops the walk has capped so far. */
        private int coverVertexCount;

        private final List<int[]> vertexFaces = new ArrayList<>();
        private final List<Integer> vertexValences = new ArrayList<>();
        private final List<Integer> vertexGroups = new ArrayList<>();
        private final List<Integer> vertexFlags = new ArrayList<>();

        private final List<int[]> faceVertices = new ArrayList<>();
        private final List<int[]> faceAttrSlots = new ArrayList<>();
        private final List<Integer> faceAttrCounts = new ArrayList<>();
        private final List<Long> faceAttrMasks = new ArrayList<>();
        private final List<int[]> faceMaskBits = new ArrayList<>();
        private final List<Integer> weldOfFace = new ArrayList<>();
        /**
         * Per face, the corner of {@code triangles} whose normal each of its own slots must carry,
         * in slot order. The mask is derived from these, and each attribute is filled from the corner
         * its mask bit names.
         */
        private final List<int[]> faceNormalCorner = new ArrayList<>();

        private final List<Integer> active = new ArrayList<>();
        private boolean[] removed;

        private int[] faceOfWeld;
        private int[] faceOffset;
        private int[] vertexOffset;
        private int[] coderVertexOfTriangle;
        private int[] triangleOfVertex;

        private final List<Integer>[] degreeStreams = newListArray(8);
        private final List<Integer>[] maskStreams = newListArray(8);
        private final List<Integer> maskHighStream = new ArrayList<>();
        private final List<Integer> maskAuxStream = new ArrayList<>();
        private final List<Integer> attrMaskLarge = new ArrayList<>();
        private final List<Integer> splitSyms = new ArrayList<>();
        private final List<Integer> splitPositions = new ArrayList<>();

        private int attributeCounter;
        private int lastSplitFace;
        private int lastSplitPosition;

        /** Bits per context-7 mask field: thirty below JT 10.x, thirty-two at 10.x and up. */
        private final int maskFieldBits;

        Encoder(int vertexCount, float[] coords, int[] triangles, float[] cornerNormals, int majorVersion) {
            if (vertexCount < 0) {
                throw new IllegalArgumentException("Negative vertex count: " + vertexCount);
            }
            if (coords.length < vertexCount * 3) {
                throw new IllegalArgumentException(
                        "Coordinate array holds " + coords.length + " values for " + vertexCount + " vertices");
            }
            if (triangles.length % 3 != 0) {
                throw new IllegalArgumentException(
                        "Triangle index count " + triangles.length + " is not a multiple of three");
            }
            this.vertexCount = vertexCount;
            this.coords = coords;
            this.triangles = triangles;
            this.cornerNormals = cornerNormals;
            this.triangleCount = triangles.length / 3;
            this.hasNormals = cornerNormals != null;
            this.maskFieldBits = majorVersion >= 10 ? 32 : 30;
        }

        Result run() {
            if (triangleCount == 0) {
                throw new IllegalArgumentException("Cannot encode a mesh without triangles");
            }
            weld();
            buildRings();
            buildCoverLoops();

            // Every boundary loop costs one extra coder vertex on top of the one per triangle.
            int coderVertexCapacity = triangleCount + coverWelds.length;
            faceOfWeld = new int[weldCount];
            Arrays.fill(faceOfWeld, -1);
            faceOffset = new int[weldCount];
            vertexOffset = new int[coderVertexCapacity];
            coderVertexOfTriangle = new int[triangleCount];
            Arrays.fill(coderVertexOfTriangle, -1);
            triangleOfVertex = new int[coderVertexCapacity];
            Arrays.fill(triangleOfVertex, -1);
            loopOfCoverVertex = new int[coderVertexCapacity];
            Arrays.fill(loopOfCoverVertex, -1);
            coverWeldOrderOfVertex = new int[coderVertexCapacity][];
            removed = new boolean[Math.max(1, triangleCount * 8)];

            for (int triangle = 0; triangle < triangleCount; triangle++) {
                if (coderVertexOfTriangle[triangle] >= 0) {
                    continue;
                }
                int vertex = newCoderVertex(triangle, 0);
                for (int slot = 0; slot < 3; slot++) {
                    activateFace(vertex, slot);
                }
                int face;
                while ((face = nextActiveFace()) >= 0) {
                    completeFace(face);
                    removed[face] = true;
                }
            }
            if (!active.isEmpty()) {
                throw new IllegalStateException("Active faces remained after the last component");
            }
            return finish();
        }

        // ---- welding and adjacency ------------------------------------------------------

        private void weld() {
            weldOfCorner = new int[triangles.length];
            int[] incident = new int[Math.max(1, triangles.length)];
            int[] firstTriangle = new int[Math.max(1, triangles.length)];
            Arrays.fill(firstTriangle, -1);
            weldToSource = new int[Math.max(1, triangles.length)];
            Map<WeldKey, Integer> welds = new HashMap<>();
            edgeCorners = new HashMap<>();
            int nextWeld = 0;
            for (int triangle = 0; triangle < triangleCount; triangle++) {
                int seenA = -1;
                int seenB = -1;
                for (int corner = 0; corner < 3; corner++) {
                    int source = triangles[triangle * 3 + corner];
                    if (source < 0 || source >= vertexCount) {
                        throw new IllegalArgumentException(
                                "Triangle index " + source + " outside the vertex range at triangle " + triangle);
                    }
                    WeldKey key = new WeldKey(
                            Float.floatToRawIntBits(coords[source]),
                            Float.floatToRawIntBits(coords[vertexCount + source]),
                            Float.floatToRawIntBits(coords[2 * vertexCount + source]));
                    Integer weld = welds.get(key);
                    if (weld == null) {
                        weld = nextWeld++;
                        welds.put(key, weld);
                        firstTriangle[weld] = triangle;
                        weldToSource[weld] = source;
                    }
                    if (weld == seenA || weld == seenB) {
                        throw new IllegalArgumentException("Degenerate triangle " + triangle);
                    }
                    if (seenB == -1) {
                        seenB = seenA;
                    }
                    seenA = weld;
                    weldOfCorner[triangle * 3 + corner] = weld;
                    incident[weld]++;
                }
            }
            weldCount = nextWeld;
            incidentOfWeld = Arrays.copyOf(incident, weldCount);
            firstTriangleOfWeld = Arrays.copyOf(firstTriangle, weldCount);
            weldToSource = Arrays.copyOf(weldToSource, weldCount);
            weldBits = new int[weldCount * 3];
            for (Map.Entry<WeldKey, Integer> entry : welds.entrySet()) {
                WeldKey key = entry.getKey();
                int weld = entry.getValue();
                weldBits[weld * 3] = key.x();
                weldBits[weld * 3 + 1] = key.y();
                weldBits[weld * 3 + 2] = key.z();
            }
            for (int weld = 0; weld < weldCount; weld++) {
                if (incident[weld] == 0) {
                    throw new IllegalArgumentException("Vertex " + weld + " is used by no triangle");
                }
            }
        }

        private void buildRings() {
            for (int triangle = 0; triangle < triangleCount; triangle++) {
                for (int corner = 0; corner < 3; corner++) {
                    int from = weldOfCorner[triangle * 3 + corner];
                    int to = weldOfCorner[triangle * 3 + (corner + 1) % 3];
                    EdgeKey edge = new EdgeKey(from, to);
                    if (edgeCorners.put(edge, triangle * 3 + corner) != null) {
                        throw new IllegalArgumentException(
                                "Edge " + from + "-" + to + " is used twice in the same direction, so the mesh is not consistently oriented");
                    }
                }
            }

            // The walk steps from a triangle to the one sharing the edge *arriving* at the vertex,
            // which is the counter-clockwise order around it. It stops at the fan end whose arriving
            // edge is unpaired, so a chain has to be seeded at the other end: the corner whose
            // leaving edge has no reverse. Seeding mid-chain would cover only part of it.
            int[] fanEnd = new int[weldCount];
            Arrays.fill(fanEnd, -1);
            for (int triangle = 0; triangle < triangleCount; triangle++) {
                for (int corner = 0; corner < 3; corner++) {
                    int weld = weldOfCorner[triangle * 3 + corner];
                    int next = weldOfCorner[triangle * 3 + (corner + 1) % 3];
                    if (fanEnd[weld] < 0 && !edgeCorners.containsKey(new EdgeKey(next, weld))) {
                        fanEnd[weld] = triangle * 3 + corner;
                    }
                }
            }

            rings = new int[weldCount][];
            int[] ringScratch = new int[triangles.length];
            int[] visited = new int[triangleCount];
            for (int weld = 0; weld < weldCount; weld++) {
                int length = 0;
                int triangle;
                int corner;
                if (fanEnd[weld] >= 0) {
                    triangle = fanEnd[weld] / 3;
                    corner = fanEnd[weld] % 3;
                } else {
                    triangle = firstTriangleOf(weld);
                    corner = cornerIndexOf(triangle, weld);
                }
                int start = triangle;
                while (true) {
                    if (visited[triangle] == weld + 1) {
                        throw new IllegalArgumentException(
                                "Triangles around vertex " + weld + " do not form a single fan, so the vertex is not manifold");
                    }
                    visited[triangle] = weld + 1;
                    ringScratch[length++] = triangle;
                    // The next fan member shares the edge arriving at the vertex. The neighbour
                    // traverses that edge in the opposite direction, so it is the corner keyed by the
                    // reversed edge; its corner at this vertex is the one that edge ends at.
                    int previous = weldOfCorner[triangle * 3 + (corner + 2) % 3];
                    Integer partner = edgeCorners.get(new EdgeKey(weld, previous));
                    if (partner == null) {
                        break;
                    }
                    int partnerTriangle = partner / 3;
                    if (partnerTriangle == start) {
                        break;
                    }
                    triangle = partnerTriangle;
                    corner = partner % 3;
                }
                rings[weld] = Arrays.copyOf(ringScratch, length);
            }
            for (int triangle = 0; triangle < triangleCount; triangle++) {
                for (int corner = 0; corner < 3; corner++) {
                    int weld = weldOfCorner[triangle * 3 + corner];
                    if (rings[weld].length != incidentCount(weld)) {
                        throw new IllegalArgumentException(
                                "Only " + rings[weld].length + " of the " + incidentCount(weld)
                                        + " triangles around vertex " + weld + " form its fan");
                    }
                }
            }
        }

        /**
         * Traces every boundary loop and gives each weld it touches one extra ring slot for that
         * loop's cover face. A boundary edge is a directed edge whose reverse no triangle uses;
         * because {@link #buildRings} already proved each weld's triangles form a single fan, exactly
         * one boundary edge leaves and one arrives at each boundary weld, so the walk below is
         * forced at every step and each loop visits a weld once.
         *
         * <p>The loop is stored in the order the cover vertex will name it, which is the boundary
         * walk reversed: a coder vertex's ring steps forward while the faces it visits step
         * backward through their slots, so consecutive cover ring entries {@code (a, b)} are the
         * pair whose shared boundary edge runs {@code b -> a}.
         */
        private void buildCoverLoops() {
            List<EdgeKey> boundary = new ArrayList<>();
            for (EdgeKey edge : edgeCorners.keySet()) {
                if (!edgeCorners.containsKey(new EdgeKey(edge.to(), edge.from()))) {
                    boundary.add(edge);
                }
            }
            coverLoopOfWeld = new int[weldCount];
            Arrays.fill(coverLoopOfWeld, -1);
            if (boundary.isEmpty()) {
                coverWelds = new int[0][];
                return;
            }
            Map<Integer, EdgeKey> leaving = new HashMap<>();
            for (EdgeKey edge : boundary) {
                if (leaving.put(edge.from(), edge) != null) {
                    throw new IllegalStateException("Two boundary edges leave vertex " + edge.from());
                }
            }

            List<int[]> loops = new ArrayList<>();
            int[] scratch = new int[boundary.size()];
            Set<EdgeKey> traced = new HashSet<>();
            for (EdgeKey start : boundary) {
                if (traced.contains(start)) {
                    continue;
                }
                int length = 0;
                EdgeKey current = start;
                while (traced.add(current)) {
                    int weld = current.from();
                    if (coverLoopOfWeld[weld] >= 0) {
                        throw new IllegalArgumentException("Vertex " + weld
                                + " lies on two boundary loops, which the coder cannot cap with one cover face");
                    }
                    coverLoopOfWeld[weld] = loops.size();
                    scratch[length++] = weld;
                    EdgeKey next = leaving.get(current.to());
                    if (next == null) {
                        throw new IllegalStateException("Boundary edge arriving at vertex " + current.to()
                                + " has no boundary edge leaving it again");
                    }
                    current = next;
                }
                if (!current.equals(start)) {
                    throw new IllegalStateException("Boundary edges around vertex " + start.from()
                            + " did not close into a loop");
                }
                int[] loop = new int[length];
                for (int slot = 0; slot < length; slot++) {
                    loop[slot] = scratch[length - 1 - slot];
                }
                if (length < 3) {
                    throw new IllegalArgumentException("Boundary loop around vertex " + loop[0] + " has only "
                            + length + " edges, which no cover face can close");
                }
                loops.add(loop);
            }
            coverWelds = loops.toArray(new int[0][]);
            coverVertexOfLoop = new int[coverWelds.length];
            Arrays.fill(coverVertexOfLoop, -1);
            for (int weld = 0; weld < weldCount; weld++) {
                if (coverLoopOfWeld[weld] < 0) {
                    continue;
                }
                int[] ring = rings[weld];
                rings[weld] = Arrays.copyOf(ring, ring.length + 1);
                rings[weld][ring.length] = COVER;
            }
        }

        private int incidentCount(int weld) {
            return incidentOfWeld[weld];
        }

        private int firstTriangleOf(int weld) {
            int triangle = firstTriangleOfWeld[weld];
            if (triangle < 0) {
                throw new IllegalStateException("Vertex " + weld + " is used by no triangle");
            }
            return triangle;
        }

        private int cornerIndexOf(int triangle, int weld) {
            for (int corner = 0; corner < 3; corner++) {
                if (weldOfCorner[triangle * 3 + corner] == weld) {
                    return corner;
                }
            }
            throw new IllegalStateException("Vertex " + weld + " is not a corner of triangle " + triangle);
        }

        private int ringIndexOf(int weld, int triangle) {
            int[] ring = rings[weld];
            for (int index = 0; index < ring.length; index++) {
                if (ring[index] == triangle) {
                    return index;
                }
            }
            throw new IllegalStateException("Triangle " + triangle + " is not in the cycle of vertex " + weld);
        }

        // ---- the walk ---------------------------------------------------------------------

        private int newCoderVertex(int triangle, int offset) {
            int vertex = vertexValences.size();
            vertexValences.add(3);
            vertexGroups.add(0);
            vertexFlags.add(0);
            vertexFaces.add(new int[]{-1, -1, -1});
            vertexOffset[vertex] = offset;
            coderVertexOfTriangle[triangle] = vertex;
            triangleOfVertex[vertex] = triangle;
            return vertex;
        }

        /**
         * Opens the coder vertex capping {@code weld}'s boundary loop, reached through the cap slot of
         * {@code faceIndex}. Its valence is the loop's edge count and its face ring is the loop walked
         * in the order {@link #buildCoverLoops} stored it, rotated so the face that created it sits at
         * slot zero — which is the convention the decoder's walk follows for any vertex it creates from
         * a face slot. The group of {@code -1} and flag of {@code 1} are what the reader uses to drop
         * the cap again.
         */
        private int newCoverVertex(int weld, int faceIndex) {
            int loop = coverLoopOfWeld[weld];
            if (coverVertexOfLoop[loop] >= 0) {
                throw new IllegalStateException("The cover face of boundary loop " + loop
                        + " was reached twice while completing face " + faceIndex);
            }
            int[] order = coverWelds[loop];
            int start = 0;
            while (order[start] != weld) {
                start++;
            }
            int[] rotated = new int[order.length];
            for (int slot = 0; slot < rotated.length; slot++) {
                rotated[slot] = order[mod(start + slot, order.length)];
            }
            int vertex = vertexValences.size();
            vertexValences.add(order.length);
            vertexGroups.add(-1);
            vertexFlags.add(1);
            int[] faces = new int[order.length];
            Arrays.fill(faces, -1);
            vertexFaces.add(faces);
            loopOfCoverVertex[vertex] = loop;
            coverVertexOfLoop[loop] = vertex;
            coverWeldOrderOfVertex[vertex] = rotated;
            coverVertexCount++;
            return vertex;
        }

        /**
         * The primal vertex whose face {@code vertexFaceSlot} of {@code vertexIndex} stands for: a
         * triangle vertex names its own corners in order, a cover vertex names its loop.
         */
        private int weldOfSlot(int vertexIndex, int vertexFaceSlot) {
            int[] coverOrder = coverWeldOrderOfVertex[vertexIndex];
            if (coverOrder != null) {
                return coverOrder[mod(vertexFaceSlot, coverOrder.length)];
            }
            int triangle = triangleOf(vertexIndex);
            return weldOfCorner[triangle * 3 + mod(vertexOffset[vertexIndex] + vertexFaceSlot, 3)];
        }

        /** The ring entry of {@code weld} that {@code vertexIndex} represents: a triangle, or the cap. */
        private int ringEntryOf(int vertexIndex) {
            return coverWeldOrderOfVertex[vertexIndex] != null ? COVER : triangleOf(vertexIndex);
        }

        private void activateFace(int vertexIndex, int vertexFaceSlot) {
            int face = readFace(vertexIndex, vertexFaceSlot);
            if (face >= 0) {
                setVertexFace(vertexIndex, vertexFaceSlot, face);
                setFaceVertex(face, 0, vertexIndex);
                active.add(face);
            } else if (face == -1) {
                setVertexFace(vertexIndex, vertexFaceSlot, lastSplitFace);
                addVertexToFace(vertexIndex, vertexFaceSlot, lastSplitFace, lastSplitPosition);
            } else {
                throw new IllegalStateException("Could not resolve a face while activating a vertex");
            }
        }

        /**
         * Mirrors the decoder's {@code readFace}: a face that already exists costs a zero degree
         * plus a split symbol, a new face costs its degree and its attribute mask.
         */
        private int readFace(int vertexIndex, int vertexFaceSlot) {
            int weld = weldOfSlot(vertexIndex, vertexFaceSlot);
            int entry = ringEntryOf(vertexIndex);
            // A cover vertex names its loop's welds, never a triangle, so the ring entry it looks for
            // in that weld's cycle is the cap slot itself.
            int context = faceContext(vertexIndex);
            int existing = faceOfWeld[weld];
            if (existing >= 0) {
                degreeStreams[context].add(0);
                int index = lastIndexOf(active, existing);
                if (index < 0) {
                    throw new IllegalStateException(
                            "Face " + existing + " is not in the active window the decoder scans");
                }
                lastSplitFace = existing;
                lastSplitPosition = slotOfFace(existing, vertexIndex);
                splitSyms.add(active.size() - index);
                splitPositions.add(lastSplitPosition);
                return -1;
            }
            int degree = rings[weld].length;
            degreeStreams[context].add(degree);
            int face = faceVertices.size();
            faceOfWeld[weld] = face;
            weldOfFace.add(weld);
            faceOffset[face] = ringIndexOf(weld, entry);
            int[] vertices = new int[degree];
            Arrays.fill(vertices, -1);
            faceVertices.add(vertices);
            int[] attrSlots = new int[degree];
            Arrays.fill(attrSlots, -1);
            faceAttrSlots.add(attrSlots);
            int[] normalCorner = new int[degree];
            for (int slot = 0; slot < degree; slot++) {
                int source = rings[weld][mod(faceOffset[face] + slot, degree)];
                if (source != COVER) {
                    normalCorner[slot] = source * 3 + cornerIndexOf(source, weld);
                }
            }
            // The cap slots belong to no triangle of their own. Borrowing the normal of the nearest
            // real slot before each of them keeps a cap inside that slot's run, so the mask over the
            // fan is exactly what the closed fan would have produced and a cap costs no attribute.
            // This has to be a second pass: a cap at slot zero would otherwise read a real slot that
            // has not been filled yet.
            for (int slot = 0; slot < degree; slot++) {
                if (rings[weld][mod(faceOffset[face] + slot, degree)] != COVER) {
                    continue;
                }
                int previous = mod(slot - 1, degree);
                while (rings[weld][mod(faceOffset[face] + previous, degree)] == COVER) {
                    previous = mod(previous - 1, degree);
                }
                normalCorner[slot] = normalCorner[previous];
            }
            faceNormalCorner.add(normalCorner);
            int attrCount = emitAttributeMask(Math.min(7, Math.max(0, degree - 2)), degree, normalCorner);
            for (int slot = 0; slot < attrCount; slot++) {
                attrSlots[slot] = attributeCounter++;
            }
            return face;
        }

        /**
         * Mirrors the decoder's attribute-mask read: the mask is stored per face and the number of
         * set bits names how many face attributes the face owns, in slot order. A bit is set only
         * where a run of equal authored normals starts, which is the only partition the decoder's
         * walk can reproduce.
         */
        private int emitAttributeMask(int context, int degree, int[] normalCorner) {
            int attrCount;
            if (degree > INLINE_MASK_BITS) {
                int words = (degree + 31) / 32;
                int[] maskWords = new int[words];
                attrCount = 0;
                for (int slot = 0; slot < degree; slot++) {
                    if (hasNormals && startsRun(normalCorner, slot)) {
                        maskWords[slot >> 5] |= 1 << (slot & 31);
                        attrCount++;
                    }
                }
                if (hasNormals && attrCount == 0) {
                    maskWords[0] = 1;
                    attrCount = 1;
                }
                for (int word = 0; word < words; word++) {
                    attrMaskLarge.add(maskWords[word]);
                }
                faceMaskBits.add(maskWords);
                faceAttrMasks.add(0L);
            } else {
                long mask = 0L;
                if (hasNormals) {
                    for (int slot = 0; slot < degree; slot++) {
                        if (startsRun(normalCorner, slot)) {
                            mask |= 1L << slot;
                        }
                    }
                    // A face whose corners all share one normal has no run start at all. Naming the
                    // normal at slot zero is what lets the decoder's walk hand it to every corner;
                    // naming none would leave the corners with no attribute to read.
                    if (mask == 0L) {
                        mask = 1L;
                    }
                }
                faceAttrMasks.add(mask);
                faceMaskBits.add(new int[0]);
                if (context == 7) {
                    long field = (1L << maskFieldBits) - 1L;
                    maskStreams[7].add((int) (mask & field));
                    maskHighStream.add((int) ((mask >>> maskFieldBits) & field));
                    // A 32-bit split has no third piece, and Java would evaluate mask >>> 64 as
                    // mask >>> 0, so only the 30-bit split writes the auxiliary stream.
                    maskAuxStream.add(maskFieldBits == 30 ? (int) ((mask >>> 60) & field) : 0);
                } else {
                    maskStreams[context].add((int) mask);
                }
                attrCount = Long.bitCount(mask);
            }
            faceAttrCounts.add(attrCount);
            return attrCount;
        }

        /**
         * The lowest slot whose mask bit is set. The decoder starts its attribute walk one slot before
         * the first set bit, so replaying from this slot lines the rotation up with what it will read.
         */
        private int firstAttributeBit(int faceIndex, int degree) {
            for (int slot = 0; slot < degree; slot++) {
                if (hasAttributeBit(faceIndex, slot)) {
                    return slot;
                }
            }
            return 0;
        }

        /** True at the first slot of a cyclic run of corners that share one authored normal. */
        private boolean startsRun(int[] normalCorner, int slot) {
            if (normalCorner.length == 1) {
                return true;
            }
            int previous = slot == 0 ? normalCorner.length - 1 : slot - 1;
            return !sameRawNormal(normalCorner[slot], normalCorner[previous]);
        }

        /**
         * Compares two corners' authored normals bit for bit. Sharing is only allowed when the bits
         * are identical, so the one value stored for a run reads back exactly where each of them was
         * authored.
         */
        private boolean sameRawNormal(int cornerA, int cornerB) {
            int corners = triangles.length;
            return Float.floatToRawIntBits(cornerNormals[cornerA])
                        == Float.floatToRawIntBits(cornerNormals[cornerB])
                    && Float.floatToRawIntBits(cornerNormals[corners + cornerA])
                        == Float.floatToRawIntBits(cornerNormals[corners + cornerB])
                    && Float.floatToRawIntBits(cornerNormals[2 * corners + cornerA])
                        == Float.floatToRawIntBits(cornerNormals[2 * corners + cornerB]);
        }

        private int faceContext(int vertexIndex) {
            int[] faces = vertexFaces.get(vertexIndex);
            int knownFaces = 0;
            int knownDegree = 0;
            for (int face : faces) {
                if (face >= 0) {
                    knownFaces++;
                    knownDegree += faceVertices.get(face).length;
                }
            }
            return switch (faces.length) {
                case 3 -> knownDegree < knownFaces * 6 ? 0 : knownDegree == knownFaces * 6 ? 1 : 2;
                case 4 -> knownDegree < knownFaces * 4 ? 3 : knownDegree == knownFaces * 4 ? 4 : 5;
                case 5 -> 6;
                default -> 7;
            };
        }

        /**
         * The slot of {@code vertexIndex} within {@code faceIndex}. A face's slot {@code s} names the
         * ring entry {@code mod(faceOffset + s, degree)} — the layout {@link #readFace} commits to when
         * it writes the face's attribute mask — so the ring entry at index {@code r} sits at slot
         * {@code mod(r - faceOffset, degree)}. This is that inverse, and it has to stay the exact
         * inverse of the mapping {@link #completeFace} fills slots with.
         */
        private int slotOfFace(int faceIndex, int vertexIndex) {
            int weld = weldOfFace.get(faceIndex);
            int degree = faceVertices.get(faceIndex).length;
            return mod(ringIndexOf(weld, ringEntryOf(vertexIndex)) - faceOffset[faceIndex], degree);
        }

        private void completeFace(int faceIndex) {
            int faceSlot;
            while ((faceSlot = findVertexSlot(faceIndex, -1)) != -1) {
                int weld = weldOfFace.get(faceIndex);
                int degree = faceVertices.get(faceIndex).length;
                int entry = rings[weld][mod(faceOffset[faceIndex] + faceSlot, degree)];
                int vertex;
                if (entry == COVER) {
                    vertex = newCoverVertex(weld, faceIndex);
                } else {
                    if (coderVertexOfTriangle[entry] >= 0) {
                        throw new IllegalStateException(
                                "Triangle " + entry + " was reached twice while completing face " + faceIndex);
                    }
                    vertex = newCoderVertex(entry, cornerIndexOf(entry, weld));
                }
                setVertexFace(vertex, 0, faceIndex);
                addVertexToFace(vertex, 0, faceIndex, faceSlot);
                completeVertex(vertex, faceSlot);
            }
        }

        private void completeVertex(int vertexIndex, int faceSlot) {
            int[] faces = vertexFaces.get(vertexIndex);
            int previousFace = faces[0];
            int previousSlot = faceSlot;
            int slot = 1;
            while (slot < faces.length && faces[slot] != -1) {
                previousSlot = decrement(previousSlot, faceVertices.get(previousFace).length);
                int neighbouringVertex = faceVertices.get(previousFace)[previousSlot];
                if (neighbouringVertex == -1) {
                    break;
                }
                int nextFace = faces[slot];
                int nextSlot = findVertexSlot(nextFace, neighbouringVertex);
                if (nextSlot < 0) {
                    throw new IllegalStateException(brokenRing(vertexIndex, previousFace, previousSlot,
                            nextFace, neighbouringVertex, "clockwise"));
                }
                previousFace = nextFace;
                previousSlot = decrement(nextSlot, faceVertices.get(nextFace).length);
                addVertexToFace(vertexIndex, slot, nextFace, previousSlot);
                slot++;
            }

            int firstUnresolvedSlot = slot;
            previousFace = faces[0];
            previousSlot = faceSlot;
            slot = faces.length - 1;
            while (slot >= firstUnresolvedSlot && faces[slot] != -1) {
                previousSlot = increment(previousSlot, faceVertices.get(previousFace).length);
                int neighbouringVertex = faceVertices.get(previousFace)[previousSlot];
                if (neighbouringVertex == -1) {
                    break;
                }
                int nextFace = faces[slot];
                int nextSlot = findVertexSlot(nextFace, neighbouringVertex);
                if (nextSlot < 0) {
                    throw new IllegalStateException(brokenRing(vertexIndex, previousFace, previousSlot,
                            nextFace, neighbouringVertex, "counter-clockwise"));
                }
                previousFace = nextFace;
                previousSlot = increment(nextSlot, faceVertices.get(nextFace).length);
                addVertexToFace(vertexIndex, slot, nextFace, previousSlot);
                slot--;
            }

            for (; firstUnresolvedSlot <= slot; firstUnresolvedSlot++) {
                activateFace(vertexIndex, firstUnresolvedSlot);
            }
        }

        /** Explains which link of a vertex's face ring the walk could not follow. */
        private String brokenRing(int vertexIndex, int previousFace, int previousSlot, int nextFace,
                int neighbouringVertex, String direction) {
            int previousWeld = weldOfFace.get(previousFace);
            int nextWeld = weldOfFace.get(nextFace);
            return "Broken dual VFMesh face ring: vertex " + vertexIndex + " (" + describeVertex(vertexIndex)
                    + ") steps " + direction + " from face " + previousFace
                    + " (weld " + previousWeld + ", ring " + java.util.Arrays.toString(rings[previousWeld])
                    + ", offset " + faceOffset[previousFace] + ") at slot " + previousSlot
                    + " to face " + nextFace + " (weld " + nextWeld
                    + ", ring " + java.util.Arrays.toString(rings[nextWeld]) + ", offset "
                    + faceOffset[nextFace] + ") looking for its vertex, slots "
                    + java.util.Arrays.toString(faceVertices.get(nextFace))
                    + "; neighbour vertex " + neighbouringVertex + " (" + describeVertex(neighbouringVertex)
                    + ") is not there";
        }

        /** Names a coder vertex by the triangle it stands for, or by the boundary loop it caps. */
        private String describeVertex(int vertexIndex) {
            int loop = loopOfCoverVertex[vertexIndex];
            return loop >= 0 ? "cover of boundary loop " + loop
                    : "triangle " + triangleOf(vertexIndex);
        }

        private void addVertexToFace(int vertexIndex, int vertexFaceSlot, int faceIndex, int faceVertexSlot) {
            setFaceVertex(faceIndex, faceVertexSlot, vertexIndex);
            int[] face = faceVertices.get(faceIndex);

            int clockwiseFaceSlot = decrement(faceVertexSlot, face.length);
            int clockwiseVertex = face[clockwiseFaceSlot];
            if (clockwiseVertex != -1) {
                int clockwiseVertexFaceSlot = findFaceSlot(clockwiseVertex, faceIndex);
                int targetVertexFaceSlot = increment(vertexFaceSlot, vertexFaces.get(vertexIndex).length);
                if (vertexFaces.get(vertexIndex)[targetVertexFaceSlot] == -1) {
                    int targetFaceSlot = decrement(clockwiseVertexFaceSlot, vertexFaces.get(clockwiseVertex).length);
                    setVertexFace(vertexIndex, targetVertexFaceSlot, vertexFaces.get(clockwiseVertex)[targetFaceSlot]);
                }
            }

            int counterClockwiseFaceSlot = increment(faceVertexSlot, face.length);
            int counterClockwiseVertex = face[counterClockwiseFaceSlot];
            if (counterClockwiseVertex != -1) {
                int counterClockwiseVertexFaceSlot = findFaceSlot(counterClockwiseVertex, faceIndex);
                int targetVertexFaceSlot = decrement(vertexFaceSlot, vertexFaces.get(vertexIndex).length);
                if (vertexFaces.get(vertexIndex)[targetVertexFaceSlot] == -1) {
                    int targetFaceSlot = increment(counterClockwiseVertexFaceSlot, vertexFaces.get(counterClockwiseVertex).length);
                    setVertexFace(vertexIndex, targetVertexFaceSlot, vertexFaces.get(counterClockwiseVertex)[targetFaceSlot]);
                }
            }
        }

        private int nextActiveFace() {
            while (!active.isEmpty() && removed[active.get(active.size() - 1)]) {
                active.remove(active.size() - 1);
            }
            if (active.isEmpty()) {
                return -1;
            }
            int lowest = Integer.MAX_VALUE;
            int chosen = -1;
            // The reader re-evaluates the scan floor on every iteration, so each removal below widens its
            // window. Freezing the floor here would let the two sides scan different faces and pick
            // different candidates.
            for (int index = active.size() - 1; index >= Math.max(0, active.size() - ACTIVE_SCAN_WIDTH); index--) {
                int face = active.get(index);
                if (removed[face]) {
                    active.remove(index);
                    continue;
                }
                int emptyCount = emptyVertexSlots(face);
                if (emptyCount < lowest) {
                    lowest = emptyCount;
                    chosen = face;
                }
            }
            return chosen;
        }

        // ---- finishing ----------------------------------------------------------------------

        private Result finish() {
            int faceCount = faceVertices.size();
            if (faceCount != weldCount) {
                throw new IllegalStateException("Encoded " + faceCount + " faces for " + weldCount + " vertices");
            }
            if (vertexValences.size() != triangleCount + coverWelds.length) {
                throw new IllegalStateException("Encoded " + vertexValences.size() + " coder vertices for "
                        + triangleCount + " triangles and " + coverWelds.length + " boundary loops");
            }
            if (coverVertexCount != coverWelds.length) {
                throw new IllegalStateException("Encoded " + coverVertexCount + " cover faces for "
                        + coverWelds.length + " boundary loops");
            }
            assertRingsMatchCorners();

            float[] positions = new float[3 * faceCount];
            int[] faceToVertex = new int[faceCount];
            for (int face = 0; face < faceCount; face++) {
                int weld = weldOfFace.get(face);
                faceToVertex[face] = weldToSource[weld];
                positions[face] = Float.intBitsToFloat(weldBits[weld * 3]);
                positions[faceCount + face] = Float.intBitsToFloat(weldBits[weld * 3 + 1]);
                positions[2 * faceCount + face] = Float.intBitsToFloat(weldBits[weld * 3 + 2]);
            }

            float[] normals = null;
            int[] cornerOfAttribute = new int[0];
            if (hasNormals) {
                int cornerCount = triangles.length;
                if (cornerNormals.length < cornerCount * 3) {
                    throw new IllegalArgumentException(
                            "Normal array holds " + cornerNormals.length + " values for " + cornerCount + " corners");
                }
                normals = new float[3 * attributeCounter];
                cornerOfAttribute = new int[attributeCounter];
                Arrays.fill(cornerOfAttribute, -1);
                int[] filled = new int[attributeCounter];
                for (int face = 0; face < faceVertices.size(); face++) {
                    int[] attrSlots = faceAttrSlots.get(face);
                    int[] normalCorner = faceNormalCorner.get(face);
                    int attrSlot = -1;
                    // The mask names a normal at the slot where its run starts, so that corner is the
                    // one whose authored value the attribute must carry.
                    for (int slot = 0; slot < normalCorner.length; slot++) {
                        if (!hasAttributeBit(face, slot)) {
                            continue;
                        }
                        int attribute = attrSlots[++attrSlot];
                        int cornerIndex = normalCorner[slot];
                        cornerOfAttribute[attribute] = cornerIndex;
                        normals[attribute] = cornerNormals[cornerIndex];
                        normals[attributeCounter + attribute] = cornerNormals[cornerCount + cornerIndex];
                        normals[2 * attributeCounter + attribute] = cornerNormals[2 * cornerCount + cornerIndex];
                        filled[attribute]++;
                    }
                    // Then walk every slot the way the decoder does, from the first run start so the
                    // rotation lines up, and insist each one lands on an attribute holding the very
                    // normal its corner was authored with. A run that spans two different normals
                    // cannot be expressed by any mask, so the mesh is refused rather than rewritten.
                    int first = firstAttributeBit(face, normalCorner.length);
                    attrSlot = -1;
                    for (int step = 0; step < normalCorner.length; step++) {
                        int slot = first + step;
                        if (slot >= normalCorner.length) {
                            slot -= normalCorner.length;
                        }
                        if (hasAttributeBit(face, slot)) {
                            attrSlot++;
                        }
                        int attribute = attrSlots[attrSlot];
                        if (!sameRawNormal(normalCorner[slot], cornerOfAttribute[attribute])) {
                            throw new IllegalStateException("Face " + face + " would share normal " + attribute
                                    + " between corners " + cornerOfAttribute[attribute] + " and " + normalCorner[slot]
                                    + ", which were authored with different normals");
                        }
                    }
                }
                for (int attribute = 0; attribute < attributeCounter; attribute++) {
                    if (filled[attribute] != 1) {
                        throw new IllegalStateException(
                                "Face attribute " + attribute + " was written " + filled[attribute] + " times");
                    }
                }
            }

            Streams streams = new Streams(
                    toStreamArray(degreeStreams),
                    toArray(vertexValences),
                    toArray(vertexGroups),
                    toArray(vertexFlags),
                    toStreamArray(maskStreams),
                    toArray(maskHighStream),
                    toArray(maskAuxStream),
                    toArray(attrMaskLarge),
                    toArray(splitSyms),
                    toArray(splitPositions));
            return new Result(streams, positions, normals, faceToVertex, cornerOfAttribute);
        }

        /**
         * The decoder reads a coder vertex's face ring as the corners of one primal triangle: slot
         * {@code k} must hold the face of the weld at corner {@code (off_v + k) % 3} of that
         * triangle. Checking that here turns a wrong fan into a precise message instead of a
         * silently different triangle set.
         */
        private void assertRingsMatchCorners() {
            for (int vertex = 0; vertex < vertexValences.size(); vertex++) {
                int[] coverOrder = coverWeldOrderOfVertex[vertex];
                if (coverOrder != null) {
                    // A cover vertex names its loop, not a triangle's corners.
                    int[] coverFaces = vertexFaces.get(vertex);
                    for (int slot = 0; slot < coverFaces.length; slot++) {
                        int face = coverFaces[slot];
                        if (face < 0) {
                            throw new IllegalStateException(
                                    "Cover vertex " + vertex + " left face slot " + slot + " unresolved");
                        }
                        if (weldOfFace.get(face) != coverOrder[slot]) {
                            throw new IllegalStateException("Cover vertex " + vertex + " holds face " + face
                                    + " of vertex " + weldOfFace.get(face) + " in slot " + slot
                                    + ", but its loop names vertex " + coverOrder[slot] + " there");
                        }
                    }
                    continue;
                }
                int triangle = triangleOf(vertex);
                int[] faces = vertexFaces.get(vertex);
                for (int slot = 0; slot < faces.length; slot++) {
                    int face = faces[slot];
                    if (face < 0) {
                        throw new IllegalStateException(
                                "Coder vertex " + vertex + " left face slot " + slot + " unresolved");
                    }
                    int corner = mod(vertexOffset[vertex] + slot, 3);
                    int weld = weldOfCorner[triangle * 3 + corner];
                    if (weldOfFace.get(face) != weld) {
                        throw new IllegalStateException(
                                "Coder vertex " + vertex + " (triangle " + triangle + ", offset "
                                        + vertexOffset[vertex] + ") holds face " + face + " of vertex "
                                        + weldOfFace.get(face) + " in slot " + slot + ", but corner "
                                        + corner + " of that triangle is vertex " + weld);
                    }
                }
            }
        }

        /** Mirrors the decoder's {@code vertexFaceAttr}, which is how it names the face attributes. */
        private int vertexFaceAttribute(int vertexIndex, int faceIndex) {
            int attrCount = faceAttrCounts.get(faceIndex);
            if (faceIndex < 0 || attrCount <= 0) {
                return -1;
            }
            int[] attrSlots = faceAttrSlots.get(faceIndex);
            int[] face = faceVertices.get(faceIndex);
            int attrSlot = attrCount - 1;
            for (int slot = 0; slot < face.length; slot++) {
                if (hasAttributeBit(faceIndex, slot)) {
                    attrSlot++;
                }
                if (attrSlot >= attrCount) {
                    attrSlot -= attrCount;
                }
                if (face[slot] == vertexIndex) {
                    return attrSlots[attrSlot];
                }
            }
            return -1;
        }

        private boolean hasAttributeBit(int faceIndex, int bit) {
            int[] words = faceMaskBits.get(faceIndex);
            if (words.length > 0) {
                return (bit >> 5) < words.length && (words[bit >> 5] & (1 << (bit & 31))) != 0;
            }
            return (faceAttrMasks.get(faceIndex) & (1L << bit)) != 0;
        }

        // ---- graph helpers --------------------------------------------------------------------

        private int triangleOf(int vertexIndex) {
            int triangle = triangleOfVertex[vertexIndex];
            if (triangle < 0) {
                throw new IllegalStateException("Coder vertex " + vertexIndex + " has no triangle");
            }
            return triangle;
        }

        /** Finds the slot of {@code vertexIndex} in the face's ring of primal vertices. */
        private int findVertexSlot(int faceIndex, int vertexIndex) {
            int[] face = faceVertices.get(faceIndex);
            for (int slot = 0; slot < face.length; slot++) {
                if (face[slot] == vertexIndex) {
                    return slot;
                }
            }
            return -1;
        }

        /** Finds the slot of {@code faceIndex} in the coder vertex's ring of faces. */
        private int findFaceSlot(int vertexIndex, int faceIndex) {
            int[] faces = vertexFaces.get(vertexIndex);
            for (int slot = 0; slot < faces.length; slot++) {
                if (faces[slot] == faceIndex) {
                    return slot;
                }
            }
            return -1;
        }

        private int emptyVertexSlots(int faceIndex) {
            int count = 0;
            for (int vertex : faceVertices.get(faceIndex)) {
                if (vertex == -1) {
                    count++;
                }
            }
            return count;
        }

        private void setVertexFace(int vertexIndex, int slot, int faceIndex) {
            vertexFaces.get(vertexIndex)[slot] = faceIndex;
        }

        private void setFaceVertex(int faceIndex, int slot, int vertexIndex) {
            faceVertices.get(faceIndex)[slot] = vertexIndex;
        }

        private static int lastIndexOf(List<Integer> values, int value) {
            for (int index = values.size() - 1; index >= 0; index--) {
                if (values.get(index) == value) {
                    return index;
                }
            }
            return -1;
        }

        private static int increment(int value, int modulus) {
            return (value + 1) % modulus;
        }

        private static int decrement(int value, int modulus) {
            return (value + modulus - 1) % modulus;
        }

        private static int mod(int value, int modulus) {
            return ((value % modulus) + modulus) % modulus;
        }
    }

    private record WeldKey(int x, int y, int z) {
    }

    private record EdgeKey(int from, int to) {
    }

    @SuppressWarnings("unchecked")
    private static List<Integer>[] newListArray(int size) {
        List<Integer>[] lists = new List[size];
        for (int index = 0; index < size; index++) {
            lists[index] = new ArrayList<>();
        }
        return lists;
    }

    private static int[] toArray(List<Integer> values) {
        int[] array = new int[values.size()];
        for (int index = 0; index < array.length; index++) {
            array[index] = values.get(index);
        }
        return array;
    }

    private static int[][] toStreamArray(List<Integer>[] streams) {
        int[][] arrays = new int[streams.length][];
        for (int index = 0; index < streams.length; index++) {
            arrays[index] = toArray(streams[index]);
        }
        return arrays;
    }
}
