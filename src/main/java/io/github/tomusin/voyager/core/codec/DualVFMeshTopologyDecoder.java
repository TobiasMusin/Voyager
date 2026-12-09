package io.github.tomusin.voyager.core.codec;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.tinylog.Logger;

import io.github.tomusin.voyager.datastructures.VecI32;
import io.github.tomusin.voyager.datastructures.VecU32;

/** Reconstructs primal mesh faces from the Annex D encoded dual VFMesh. */
public final class DualVFMeshTopologyDecoder {

    /** Largest degree whose attribute mask fits in one 64-bit word (FerroJT INLINE_MASK_BITS). */
    private static final int INLINE_MASK_BITS = 64;
    /** Largest valence or degree a single element may declare (FerroJT MAX_RING). */
    private static final int MAX_RING = 1 << 20;

    /** Per-corner indices of the decoded mesh: the primal vertex and the face attribute of each corner. */
    public record CornerIndices(int[] vertexIndices, int[] normalIndices) {}

    private final VecI32[] faceDegrees;
    private final VecI32 vertexValences;
    private final VecI32 vertexGroups;
    private final VecI32 vertexFlags;
    private final VecI32[] faceAttributeMasks;
    private final VecI32 faceAttributeMask8;
    private final VecI32 masksExtra;
    private final VecU32 highDegreeFaceAttributeMasks;
    private final int[] degreeReadPositions = new int[8];
    private final int[] attrMaskReadPositions = new int[8];
    private int valenceReadPosition;
    private int groupReadPosition;
    private int flagReadPosition;
    private int attrMaskLargeReadPosition;
    private int splitFaceReadPosition;
    private int splitPositionReadPosition;
    /** Bit where the context-7 mask is cut between the base word and its auxiliary stream. */
    private final int maskShift;
    private int attributeCounter;
    private final List<Vertex> vertices = new ArrayList<>();
    private final List<Face> faces = new ArrayList<>();
    private final List<Integer> activeFaces = new ArrayList<>();
    private final boolean[] removedFaces;
    private final VecI32 splitFaceSyms;
    private final VecI32 splitFacePositions;

    private DualVFMeshTopologyDecoder(TopologicallyCompressedRepDataRecord data) {
        faceDegrees = data.faceDegrees();
        vertexValences = data.vertexValences();
        vertexGroups = data.vertexGroups();
        vertexFlags = data.vertexFlags();
        faceAttributeMasks = data.faceAttributeMasks();
        faceAttributeMask8 = data.faceAttributeMask8();
        masksExtra = data.masksExtra();
        highDegreeFaceAttributeMasks = data.highDegreeFaceAttributeMasks();
        splitFaceSyms = data.splitFaceSyms();
        splitFacePositions = data.splitFacePositions();
        // JT 8.x/9.x stores the context-7 mask as a pair of thirty-bit fields plus a
        // four-bit tail; JT 10.x stores two thirty-two-bit fields and no tail. The
        // presence of the auxiliary stream is what marks the pair layout.
        maskShift = masksExtra != null ? 30 : 32;
        removedFaces = new boolean[Math.max(1, vertexValences.count() * 8)];
    }

    public static int[] decodeTriangleIndices(TopologicallyCompressedRepDataRecord data, int vertexCount) {
        return decodeTopology(data).toPrimalTriangleIndices(vertexCount);
    }

    /**
     * Decodes the dual VFMesh and flattens it into the per-corner index streams of
     * the primal mesh: the unique vertex and the face attribute (the normal index)
     * of every corner. Mirrors FerroJT's {@code decode_dual_mesh}.
     */
    public static CornerIndices decodeCornerIndices(TopologicallyCompressedRepDataRecord data) {
        return decodeTopology(data).toCornerIndices();
    }

    private static DualVFMeshTopologyDecoder decodeTopology(TopologicallyCompressedRepDataRecord data) {
        if (data == null || data.faceDegrees() == null || data.vertexValences() == null
                || data.vertexGroups() == null || data.vertexFlags() == null) {
            throw new IllegalArgumentException("Topology streams are incomplete");
        }
        DualVFMeshTopologyDecoder decoder = new DualVFMeshTopologyDecoder(data);
        decoder.decode();
        return decoder;
    }

    private void decode() {
        while (valenceReadPosition < vertexValences.count()) {
            int seedVertex = newVertex();
            for (int faceSlot = 0; faceSlot < vertices.get(seedVertex).faces.length; faceSlot++) {
                activateFace(seedVertex, faceSlot);
            }
            int activeFace;
            while ((activeFace = nextActiveFace()) != -1) {
                completeFace(activeFace);
                removedFaces[activeFace] = true;
            }
        }
        assertStreamsConsumed();
    }

    private int newVertex() {
        if (valenceReadPosition >= vertexValences.count()) {
            throw new IllegalArgumentException("Topology requested more vertex valences than were encoded");
        }
        int valence = vertexValences.valueArray()[valenceReadPosition++];
        if (valence <= 0) {
            throw new IllegalArgumentException("Invalid decoded vertex valence: " + valence);
        }
        if (valence > MAX_RING) {
            throw new IllegalArgumentException("Invalid decoded vertex valence: " + valence);
        }
        int group = nextValue(vertexGroups, groupReadPosition++, "vertex group");
        int flags = nextValue(vertexFlags, flagReadPosition++, "vertex flag");
        vertices.add(new Vertex(valence, flags, group));
        return vertices.size() - 1;
    }

    private void activateFace(int vertexIndex, int faceSlot) {
        int faceIndex = readFace(vertexIndex);
        if (faceIndex >= 0) {
            setVertexFace(vertexIndex, faceSlot, faceIndex);
            setFaceVertex(faceIndex, 0, vertexIndex);
            activeFaces.add(faceIndex);
            return;
        }
        if (faceIndex == -2) {
            throw new IllegalArgumentException("Topology exhausted face-degree symbols while activating a face");
        }
        int splitFace = nextSplitFace();
        int splitPosition = nextSplitPosition();
        setVertexFace(vertexIndex, faceSlot, splitFace);
        addVertexToFace(vertexIndex, faceSlot, splitFace, splitPosition);
    }

    /**
     * Reads the degree and attribute-mask symbols that create the next face of
     * {@code vertexIndex}. Returns the new face index, {@code -1} when the slot
     * points back at an already active face (a split) and {@code -2} when the
     * degree stream ended.
     */
    private int readFace(int vertexIndex) {
        int context = faceContext(vertexIndex);
        int symbol = nextDegree(context);
        if (symbol == 0) return -1;
        if (symbol < 0) return -2;
        int degree = symbol;
        if (degree > MAX_RING) throw new IllegalArgumentException("Invalid decoded face degree: " + degree);

        int faceIndex = faces.size();
        // The attribute-mask context is driven by the face's own degree, not by
        // the degree-context used for the degree symbol itself.
        int attrContext = Math.min(7, Math.max(0, degree - 2));
        int attrCount;
        long attrMask = 0;
        int[] attrMaskBits = new int[0];
        if (degree <= INLINE_MASK_BITS) {
            attrMask = nextAttrMask(attrContext);
            attrCount = Long.bitCount(attrMask);
            Face face = new Face(degree, attrCount, attrMask, attrMaskBits);
            faces.add(face);
            if (attrCount > degree) {
                // The reference treats a face naming more attributes than it has
                // corners as a split; the face still occupies its index with all
                // attributes left unset, and the attribute counter does not move.
                return -1;
            }
        } else {
            attrMaskBits = nextAttrMaskBits(degree);
            attrCount = 0;
            for (int slot = 0; slot < degree; slot++) if (bitTest(attrMaskBits, slot)) attrCount++;
            Face face = new Face(degree, attrCount, attrMask, attrMaskBits);
            faces.add(face);
            if (attrCount > degree) return -1;
        }
        for (int slot = 0; slot < attrCount; slot++) {
            faces.get(faceIndex).attrSlots[slot] = attributeCounter++;
        }
        return faceIndex;
    }

    /**
     * Reads the attribute mask of one face from the per-context mask stream. The
     * context-7 stream is split across up to three packages: the base word, an
     * auxiliary high stream and (below JT 10.x) a third tail stream. Both
     * auxiliary packages are indexed by the context-7 cursor, not their own.
     */
    private long nextAttrMask(int context) {
        int position = attrMaskReadPositions[context]++;
        long mask = Integer.toUnsignedLong(valueOrZero(faceAttributeMasks[context], position));
        if (context == 7) {
            int shift = maskShift;
            long field = (1L << shift) - 1;
            long aux = Integer.toUnsignedLong(valueOrZero(faceAttributeMask8, position));
            mask = (mask & field) | ((aux & field) << shift);
            if (shift < 32) {
                // The third field only exists below JT 10.x, where a 64-bit mask
                // leaves room for its lowest 64 - 2 * shift bits.
                long extra = Integer.toUnsignedLong(valueOrZero(masksExtra, position));
                long top = (1L << (64 - 2L * shift)) - 1;
                mask |= (extra & top) << (2L * shift);
            }
        }
        return mask;
    }

    /** Reads the wide attribute mask of a face with more than {@code degree} bits. */
    private int[] nextAttrMaskBits(int degree) {
        int[] words = new int[degree / 32 + 1];
        long[] values = highDegreeFaceAttributeMasks == null ? null : highDegreeFaceAttributeMasks.valueArray();
        int available = values == null ? 0 : values.length - attrMaskLargeReadPosition;
        if (available <= 0) return words;
        int needed = (degree + 31) / 32;
        int copied = Math.min(needed, available);
        for (int i = 0; i < copied; i++) {
            words[i] = (int) values[attrMaskLargeReadPosition + i];
        }
        // The cursor always advances by the requested word count, even when the
        // stream ran short, exactly as the reference does.
        attrMaskLargeReadPosition += needed;
        return words;
    }

    /** Attribute id bound to the corner where {@code faceIndex} meets {@code vertexIndex}. */
    private int vertexFaceAttr(int vertexIndex, int faceIndex) {
        if (faceIndex < 0 || faceIndex >= faces.size()) return -1;
        Face face = faces.get(faceIndex);
        if (face.attrCount <= 0) return -1;
        int attrSlot = face.attrCount - 1;
        for (int vertexSlot = 0; vertexSlot < face.vertices.length; vertexSlot++) {
            boolean set = face.vertices.length <= INLINE_MASK_BITS
                    ? ((face.attrMask >>> (vertexSlot & 63)) & 1L) != 0
                    : bitTest(face.attrMaskBits, vertexSlot);
            if (set) attrSlot++;
            if (attrSlot >= face.attrCount) attrSlot -= face.attrCount;
            if (face.vertices[vertexSlot] == vertexIndex) {
                return attrSlot < 0 || attrSlot >= face.attrSlots.length ? -1 : face.attrSlots[attrSlot];
            }
        }
        return -1;
    }

    /**
     * Flattens the decoded dual VFMesh into the per-corner index streams of the
     * primal mesh. Vertices without a group contribute no corners, matching the
     * reference, and the dual face index of a corner is the primal vertex index.
     */
    private CornerIndices toCornerIndices() {
        int vertexCount = vertices.size();
        int[] starts = new int[vertexCount];
        Arrays.fill(starts, -1);
        int total = 0;
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            if (vertices.get(vertex).group >= 0) {
                starts[vertex] = total;
                total += vertices.get(vertex).faces.length;
            }
        }
        int[] vertexIndices = new int[total];
        int[] normalIndices = new int[total];
        for (int vertex = 0; vertex < vertexCount; vertex++) {
            int start = starts[vertex];
            if (start < 0) continue;
            Vertex vertexData = vertices.get(vertex);
            for (int slot = 0; slot < vertexData.faces.length; slot++) {
                int face = vertexData.faces[slot];
                vertexIndices[start + slot] = face;
                normalIndices[start + slot] = vertexFaceAttr(vertex, face);
            }
        }
        return new CornerIndices(vertexIndices, normalIndices);
    }

    private static boolean bitTest(int[] words, int bit) {
        if (bit < 0) return false;
        int word = bit >> 5;
        return word < words.length && (words[word] & (1 << (bit & 31))) != 0;
    }

    private static int valueOrZero(VecI32 values, int position) {
        return values == null || position >= values.count() ? 0 : values.valueArray()[position];
    }

    private void completeFace(int faceIndex) {
        Face face = faces.get(faceIndex);
        int faceSlot;
        while ((faceSlot = findVertexSlot(face, -1)) != -1) {
            int vertexIndex = newVertex();
            setVertexFace(vertexIndex, 0, faceIndex);
            addVertexToFace(vertexIndex, 0, faceIndex, faceSlot);
            completeVertex(vertexIndex, faceSlot);
        }
    }

    private void completeVertex(int vertexIndex, int faceSlot) {
        Vertex vertex = vertices.get(vertexIndex);
        int previousFace = vertex.faces[0];
        int previousSlot = faceSlot;
        int slot = 1;
        while (slot < vertex.faces.length && vertex.faces[slot] != -1) {
            previousSlot = decrement(previousSlot, faces.get(previousFace).vertices.length);
            int neighbouringVertex = faces.get(previousFace).vertices[previousSlot];
            if (neighbouringVertex == -1) break;
            int nextFace = vertex.faces[slot];
            int nextSlot = findVertexSlot(faces.get(nextFace), neighbouringVertex);
            if (nextSlot < 0) throw new IllegalArgumentException("Broken dual VFMesh face ring");
            previousFace = nextFace;
            previousSlot = decrement(nextSlot, faces.get(nextFace).vertices.length);
            addVertexToFace(vertexIndex, slot, nextFace, previousSlot);
            slot++;
        }

        int firstUnresolvedSlot = slot;
        previousFace = vertex.faces[0];
        previousSlot = faceSlot;
        slot = vertex.faces.length - 1;
        while (slot >= firstUnresolvedSlot && vertex.faces[slot] != -1) {
            previousSlot = increment(previousSlot, faces.get(previousFace).vertices.length);
            int neighbouringVertex = faces.get(previousFace).vertices[previousSlot];
            if (neighbouringVertex == -1) break;
            int nextFace = vertex.faces[slot];
            int nextSlot = findVertexSlot(faces.get(nextFace), neighbouringVertex);
            if (nextSlot < 0) throw new IllegalArgumentException("Broken dual VFMesh face ring");
            previousFace = nextFace;
            previousSlot = increment(nextSlot, faces.get(nextFace).vertices.length);
            addVertexToFace(vertexIndex, slot, nextFace, previousSlot);
            slot--;
        }

        for (; firstUnresolvedSlot <= slot; firstUnresolvedSlot++) {
            activateFace(vertexIndex, firstUnresolvedSlot);
        }
    }

    private void addVertexToFace(int vertexIndex, int vertexFaceSlot, int faceIndex, int faceVertexSlot) {
        setFaceVertex(faceIndex, faceVertexSlot, vertexIndex);
        Face face = faces.get(faceIndex);

        int clockwiseFaceSlot = decrement(faceVertexSlot, face.vertices.length);
        int clockwiseVertex = face.vertices[clockwiseFaceSlot];
        if (clockwiseVertex != -1) {
            int clockwiseVertexFaceSlot = findFaceSlot(vertices.get(clockwiseVertex), faceIndex);
            int targetVertexFaceSlot = increment(vertexFaceSlot, vertices.get(vertexIndex).faces.length);
            if (vertices.get(vertexIndex).faces[targetVertexFaceSlot] == -1) {
                int targetFaceSlot = decrement(clockwiseVertexFaceSlot, vertices.get(clockwiseVertex).faces.length);
                setVertexFace(vertexIndex, targetVertexFaceSlot, vertices.get(clockwiseVertex).faces[targetFaceSlot]);
            }
        }

        int counterClockwiseFaceSlot = increment(faceVertexSlot, face.vertices.length);
        int counterClockwiseVertex = face.vertices[counterClockwiseFaceSlot];
        if (counterClockwiseVertex != -1) {
            int counterClockwiseVertexFaceSlot = findFaceSlot(vertices.get(counterClockwiseVertex), faceIndex);
            int targetVertexFaceSlot = decrement(vertexFaceSlot, vertices.get(vertexIndex).faces.length);
            if (vertices.get(vertexIndex).faces[targetVertexFaceSlot] == -1) {
                int targetFaceSlot = increment(counterClockwiseVertexFaceSlot, vertices.get(counterClockwiseVertex).faces.length);
                setVertexFace(vertexIndex, targetVertexFaceSlot, vertices.get(counterClockwiseVertex).faces[targetFaceSlot]);
            }
        }
    }

    private int[] toPrimalTriangleIndices(int vertexCount) {
        List<Integer> indices = new ArrayList<>();
        for (Vertex vertex : vertices) {
            if (vertex.flags != 0) continue;
            if (vertex.faces.length < 3) throw new IllegalArgumentException("Primal face has fewer than three vertices");
            for (int vertexIndex : vertex.faces) {
                if (vertexIndex < 0 || vertexIndex >= vertexCount) {
                    throw new IllegalArgumentException("Topology index outside coordinate range: " + vertexIndex);
                }
            }
            for (int index = 1; index < vertex.faces.length - 1; index++) {
                indices.add(vertex.faces[0]);
                indices.add(vertex.faces[index]);
                indices.add(vertex.faces[index + 1]);
            }
        }
        return indices.stream().mapToInt(Integer::intValue).toArray();
    }

    private int nextDegree(int context) {
        if (context < 0 || context >= faceDegrees.length || degreeReadPositions[context] >= faceDegrees[context].count()) {
            throw new IllegalArgumentException("Topology exhausted face-degree context " + context
                    + " after " + Arrays.toString(degreeReadPositions)
                    + "; stream counts=" + Arrays.toString(Arrays.stream(faceDegrees).mapToInt(VecI32::count).toArray())
                    + "; valences=" + Arrays.toString(vertexValences.valueArray()));
        }
        return faceDegrees[context].valueArray()[degreeReadPositions[context]++];
    }

    private int nextSplitFace() {
        int offset = nextValue(splitFaceSyms, splitFaceReadPosition++, "split face");
        if (offset <= 0 || offset > activeFaces.size()) throw new IllegalArgumentException("Invalid split face offset: " + offset);
        return activeFaces.get(activeFaces.size() - offset);
    }

    private int nextSplitPosition() {
        return nextValue(splitFacePositions, splitPositionReadPosition++, "split position");
    }

    private int faceContext(int vertexIndex) {
        Vertex vertex = vertices.get(vertexIndex);
        int knownFaces = 0;
        int knownDegree = 0;
        for (int faceIndex : vertex.faces) {
            if (faceIndex >= 0) {
                knownFaces++;
                knownDegree += faces.get(faceIndex).vertices.length;
            }
        }
        if (vertex.faces.length == 3) return knownDegree < knownFaces * 6 ? 0 : knownDegree == knownFaces * 6 ? 1 : 2;
        if (vertex.faces.length == 4) return knownDegree < knownFaces * 4 ? 3 : knownDegree == knownFaces * 4 ? 4 : 5;
        return vertex.faces.length == 5 ? 6 : 7;
    }

    private int nextActiveFace() {
        while (!activeFaces.isEmpty() && removedFaces[activeFaces.get(activeFaces.size() - 1)]) {
            activeFaces.remove(activeFaces.size() - 1);
        }

        int candidate = -1;
        int lowestEmptyCount = Integer.MAX_VALUE;
        for (int index = activeFaces.size() - 1; index >= Math.max(0, activeFaces.size() - 16); index--) {
            int faceIndex = activeFaces.get(index);
            if (removedFaces[faceIndex]) {
                activeFaces.remove(index);
                continue;
            }
            int emptyCount = emptyVertexSlots(faces.get(faceIndex));
            if (emptyCount < lowestEmptyCount) {
                candidate = faceIndex;
                lowestEmptyCount = emptyCount;
            }
        }
        return candidate;
    }

    private void assertStreamsConsumed() {
        if (groupReadPosition != vertexGroups.count() || flagReadPosition != vertexFlags.count()
                || splitFaceReadPosition != count(splitFaceSyms) || splitPositionReadPosition != count(splitFacePositions)
                || attrMaskLargeReadPosition != (highDegreeFaceAttributeMasks == null ? 0 : highDegreeFaceAttributeMasks.count())
                || !Arrays.equals(degreeReadPositions, Arrays.stream(faceDegrees).mapToInt(VecI32::count).toArray())
                || !Arrays.equals(attrMaskReadPositions, Arrays.stream(faceAttributeMasks).mapToInt(DualVFMeshTopologyDecoder::count).toArray())) {
            throw new IllegalArgumentException("Topology decoder did not consume every encoded symbol");
        }
    }

    private static int count(VecI32 values) { return values == null ? 0 : values.count(); }
    private static int nextValue(VecI32 values, int position, String name) {
        if (values == null || position >= values.count()) throw new IllegalArgumentException("Topology exhausted " + name + " symbols");
        return values.valueArray()[position];
    }
    private static int findVertexSlot(Face face, int vertexIndex) { for (int index = 0; index < face.vertices.length; index++) if (face.vertices[index] == vertexIndex) return index; return -1; }
    private static int findFaceSlot(Vertex vertex, int faceIndex) { for (int index = 0; index < vertex.faces.length; index++) if (vertex.faces[index] == faceIndex) return index; return -1; }
    private static int emptyVertexSlots(Face face) { int count = 0; for (int vertex : face.vertices) if (vertex == -1) count++; return count; }
    private static int increment(int value, int modulus) { return (value + 1) % modulus; }
    private static int decrement(int value, int modulus) { return (value + modulus - 1) % modulus; }
    private void setVertexFace(int vertexIndex, int faceSlot, int faceIndex) { vertices.get(vertexIndex).faces[faceSlot] = faceIndex; }
    private void setFaceVertex(int faceIndex, int vertexSlot, int vertexIndex) { faces.get(faceIndex).vertices[vertexSlot] = vertexIndex; }

    private static final class Vertex {
        private final int[] faces;
        private final int flags;
        private final int group;
        private Vertex(int valence, int flags, int group) { this.faces = new int[valence]; Arrays.fill(faces, -1); this.flags = flags; this.group = group; }
    }

    private static final class Face {
        private final int[] vertices;
        // Attribute ring of the face: how many of its corners carry a face
        // attribute (the normal index), which corners they are, and the running
        // attribute ids. Faces with at most INLINE_MASK_BITS corners keep the
        // selector in one 64-bit word; wider faces get a vector of 32-bit words.
        private final int attrCount;
        private final long attrMask;
        private final int[] attrMaskBits;
        private final int[] attrSlots;
        // The DUAL graph may legitimately contain degree-1 and degree-2 faces
        // (degenerate in the primal but valid in the Annex D encoding). FerroJT
        // accepts any degree from 1 up to MAX_RING; only the PRIMAL triangulation
        // step requires >= 3 corners. Rejecting degree < 3 here dropped whole
        // shapes whose dual walk legitimately passes through a 2-gon.
        private Face(int degree, int attrCount, long attrMask, int[] attrMaskBits) {
            if (degree < 1) throw new IllegalArgumentException("Invalid decoded face degree: " + degree);
            this.vertices = new int[degree];
            Arrays.fill(vertices, -1);
            this.attrCount = attrCount;
            this.attrMask = attrMask;
            this.attrMaskBits = attrMaskBits;
            this.attrSlots = new int[Math.max(0, attrCount)];
            Arrays.fill(attrSlots, -1);
        }
    }
}