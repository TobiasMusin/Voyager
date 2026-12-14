package io.github.tomusin.voyager.core.codec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.utils.BitByteBuffer;

/**
 * Round trips the dual vertex/facet coder: encode a mesh into the symbol streams, write them as
 * Int32 CDP packets, parse them back with the production reader and decode them with the production
 * decoder. The recovered geometry must match the input. Open sheets are capped with a cover face per
 * boundary loop and read back as the same open sheet. Meshes the format cannot hold — a vertex whose
 * triangles do not form one cycle, or an edge used twice in the same direction — must be refused
 * rather than emitted as a stream the decoder would reject.
 */
class DualVFMeshTopologyCodecTest {

	private static final int NULL = Int32CdpWriter.PREDICTOR_NULL;
	private static final int LAG1 = Int32CdpWriter.PREDICTOR_LAG1;
	/** The codec tests exercise the JT 10.x framing; the synthesizer tests cover both versions. */
	private static final int MAJOR_VERSION = 10;

	@Test
	void cubeSurvivesEncodeDecode() throws IOException {
		float[] coords = {
				-1, -1, -1, 1, -1, -1, 1, 1, -1, -1, 1, -1,
				-1, -1, 1, 1, -1, 1, 1, 1, 1, -1, 1, 1,
		};
		int[] triangles = {
				0, 3, 2, 0, 2, 1, 4, 5, 6, 4, 6, 7, 0, 4, 7, 0, 7, 3,
				1, 2, 6, 1, 6, 5, 0, 1, 5, 0, 5, 4, 3, 7, 6, 3, 6, 2,
		};
		assertRoundTrip(coords, triangles, 8);
	}

	@Test
	void octahedronSurvivesEncodeDecode() throws IOException {
		float[] coords = {
				1, 0, 0, -1, 0, 0, 0, 1, 0, 0, -1, 0, 0, 0, 1, 0, 0, -1,
		};
		int[] triangles = {
				0, 2, 4, 2, 1, 4, 1, 3, 4, 3, 0, 4, 2, 0, 5, 1, 2, 5, 3, 1, 5, 0, 3, 5,
		};
		assertRoundTrip(coords, triangles, 6);
	}

	/**
	 * A decagonal bipyramid puts two coder faces at degree 10, which is past the six inline
	 * attribute-mask contexts and forces the context 7 pair of masks.
	 */
	@Test
	void highValenceApexSurvivesEncodeDecode() throws IOException {
		int ring = 10;
		float[] coords = new float[3 * (ring + 2)];
		coords[0] = 0;
		coords[1] = 0;
		coords[2] = 1;
		coords[3] = 0;
		coords[4] = 0;
		coords[5] = -1;
		for (int i = 0; i < ring; i++) {
			double angle = 2 * Math.PI * i / ring;
			int o = 6 + 3 * i;
			coords[o] = (float) Math.cos(angle);
			coords[o + 1] = (float) Math.sin(angle);
			coords[o + 2] = 0;
		}
		List<Integer> triangles = new ArrayList<>();
		for (int i = 0; i < ring; i++) {
			int next = (i + 1) % ring;
			triangles.add(0);
			triangles.add(2 + i);
			triangles.add(2 + next);
			triangles.add(1);
			triangles.add(2 + next);
			triangles.add(2 + i);
		}
		assertRoundTrip(coords, triangles.stream().mapToInt(Integer::intValue).toArray(), ring + 2);
	}

	/**
	 * A 3x3 torus grid is the smallest closed mesh whose vertex rings are long enough that a face
	 * names a neighbour several steps around its own ring. The slot a face stores a vertex in is
	 * rotated by the ring offset the face was seeded at, so recovering the slot of an already placed
	 * vertex needs the inverse rotation; without it the dual graph is wired to the wrong slot and the
	 * decoder walks off the ring.
	 */
	@Test
	void torusGridSurvivesEncodeDecode() throws IOException {
		int[] mesh = torus(3, 3);
		assertRoundTrip(distinctCoordinates(mesh[0]), Arrays.copyOfRange(mesh, 1, mesh.length), mesh[0]);
	}

	/**
	 * A 16-wide cylinder band keeps more than the 16 faces the reader scans in its active window at
	 * once. The reader re-evaluates that window's floor on every iteration, so each face it prunes
	 * mid-scan lets it look one face further back. An encoder that freezes the floor before scanning
	 * then disagrees with the reader about which face to complete next, and the two diverge into
	 * different topology.
	 */
	@Test
	void activeWindowWiderThanTheScanSurvivesEncodeDecode() throws IOException {
		int[] mesh = cappedCylinder(16, 23);
		assertRoundTrip(distinctCoordinates(mesh[0]), Arrays.copyOfRange(mesh, 1, mesh.length), mesh[0]);
	}

	/**
	 * A bipyramid with a 66-gon ring puts the two apex coder faces at degree 66, past the 64 inline
	 * mask bits, so their attribute masks travel in the byte-aligned high-degree word array.
	 */
	@Test
	void highDegreeFaceUsesWideAttributeMasks() throws IOException {
		int ring = 66;
		float[] coords = new float[3 * (ring + 2)];
		coords[2] = 1;
		coords[5] = -1;
		for (int i = 0; i < ring; i++) {
			double angle = 2 * Math.PI * i / ring;
			int o = 6 + 3 * i;
			coords[o] = (float) Math.cos(angle);
			coords[o + 1] = (float) Math.sin(angle);
		}
		List<Integer> triangles = new ArrayList<>();
		for (int i = 0; i < ring; i++) {
			int next = (i + 1) % ring;
			triangles.add(0);
			triangles.add(2 + i);
			triangles.add(2 + next);
			triangles.add(1);
			triangles.add(2 + next);
			triangles.add(2 + i);
		}
		DualVFMeshTopologyEncoder.Result encoded = DualVFMeshTopologyEncoder.encode(
				ring + 2, coords, triangles.stream().mapToInt(Integer::intValue).toArray(), null);
		int words = 0;
		for (int degree = 0; degree < encoded.streams().faceDegrees().length; degree++) {
			words += encoded.streams().faceDegrees()[degree].length;
		}
		assertEquals(ring + 2, words, "one face-degree symbol per coder face");
		assertTrue(encoded.streams().highDegreeFaceAttributeMasks().length > 0,
				"a degree 66 face must emit wide attribute masks");
		assertRoundTrip(coords, triangles.stream().mapToInt(Integer::intValue).toArray(), ring + 2);
	}

	@Test
	void authoredNormalsSurviveEncodeDecode() throws IOException {
		float[] coords = {
				-1, -1, -1, 1, -1, -1, 1, 1, -1, -1, 1, -1,
				-1, -1, 1, 1, -1, 1, 1, 1, 1, -1, 1, 1,
		};
		int[] triangles = {
				0, 3, 2, 0, 2, 1, 4, 5, 6, 4, 6, 7, 0, 4, 7, 0, 7, 3,
				1, 2, 6, 1, 6, 5, 0, 1, 5, 0, 5, 4, 3, 7, 6, 3, 6, 2,
		};
		// One distinct normal per corner so every face attribute must be named correctly.
		int cornerCount = triangles.length;
		float[] cornerNormals = new float[3 * cornerCount];
		for (int corner = 0; corner < cornerCount; corner++) {
			cornerNormals[corner] = corner + 1;
			cornerNormals[cornerCount + corner] = -(corner + 1);
			cornerNormals[2 * cornerCount + corner] = (corner % 7) - 3;
		}
		DualVFMeshTopologyEncoder.Result encoded =
				DualVFMeshTopologyEncoder.encode(coords.length / 3, planar(coords, coords.length / 3),
						triangles, cornerNormals);
		assertTrue(encoded.normals() != null, "expected an authored normal per face attribute");

		TopologicallyCompressedRepDataRecord rep = parse(encoded.streams());
		DualVFMeshTopologyDecoder.CornerIndices corners = DualVFMeshTopologyDecoder.decodeCornerIndices(rep);
		assertEquals(corners.vertexIndices().length, corners.normalIndices().length,
				"every corner needs a normal slot");

		int attributeCount = encoded.normals().length / 3;
		int[] cornerOfAttribute = encoded.cornerOfAttribute();
		boolean[] seen = new boolean[attributeCount];
		for (int corner = 0; corner < corners.vertexIndices().length; corner++) {
			int attribute = corners.normalIndices()[corner];
			assertTrue(attribute >= 0 && attribute < attributeCount,
					"corner " + corner + " names face attribute " + attribute);
			assertTrue(!seen[attribute], "face attribute " + attribute + " named twice");
			seen[attribute] = true;

			// The attribute must belong to the geometric corner the decoder placed it on: the
			// decoded corner sits on the vertex that its coder face was built from, and the encoder
			// recorded which input corner that face attribute's normal came from.
			int source = cornerOfAttribute[attribute];
			assertTrue(source >= 0, "face attribute " + attribute + " has no source corner");
			int vertex = encoded.faceToVertex()[corners.vertexIndices()[corner]];
			assertEquals(triangles[source], vertex, "face attribute " + attribute + " names the wrong corner");

			for (int component = 0; component < 3; component++) {
				float expected = cornerNormals[component * cornerCount + source];
				float actual = encoded.normals()[attribute + component * attributeCount];
				assertEquals(expected, actual, "normal component " + component + " of corner " + source);
			}
		}
		for (int attribute = 0; attribute < attributeCount; attribute++) {
			assertTrue(seen[attribute], "face attribute " + attribute + " was never named by a corner");
		}
	}

	/**
	 * A lone triangle is the smallest open mesh: all three vertices have valence one, so each
	 * coder face holds a single vertex and every vertex fan is a chain of length one.
	 */
	@Test
	void loneTriangleSurvivesEncodeDecode() throws IOException {
		float[] coords = {0, 0, 0, 1, 0, 0, 0, 1, 0};
		assertRoundTrip(coords, new int[] {0, 1, 2}, 3);
	}

	/**
	 * Two triangles sharing an edge are an open patch: its four vertices sit on one boundary loop,
	 * so the coder caps the loop with a cover face and every boundary vertex's coder face gains a
	 * slot. The cap must be written with the group and flag that mark it as filler, and the reader
	 * must drop it again so the patch comes back unchanged.
	 */
	@Test
	void openQuadSurvivesEncodeDecode() throws IOException {
		float[] coords = {0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, 0};
		int[] triangles = {0, 1, 2, 0, 2, 3};
		assertOpenRoundTrip(coords, triangles, 4, 1);
	}

	/**
	 * An octahedron with one face removed is open even though every vertex still has valence at
	 * least three: the hole's three edges are one boundary loop whose cover face has valence three.
	 */
	@Test
	void openOctahedronSurvivesEncodeDecode() throws IOException {
		float[] corners = {1, 0, 0, -1, 0, 0, 0, 1, 0, 0, -1, 0, 0, 0, 1, 0, 0, -1};
		int[] triangles = {
				0, 2, 4, 2, 1, 4, 1, 3, 4, 2, 0, 5, 1, 2, 5, 3, 1, 5, 0, 3, 5,
		};
		assertOpenRoundTrip(corners, triangles, 6, 1);
	}

	/**
	 * A cover slot borrows the normal of the real corner it sits next to, so capping a sheet must not
	 * cost a single extra stored normal. If a cap borrowed an unfilled slot instead, the attribute run
	 * boundaries shift and the mesh gains a normal no corner ever names.
	 */
	@Test
	void coverSlotsCostNoExtraNormal() throws IOException {
		float[] coords = {0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, 0};
		int[] triangles = {0, 1, 2, 0, 2, 3};
		int cornerCount = triangles.length;
		float[] cornerNormals = new float[3 * cornerCount];
		for (int corner = 0; corner < cornerCount; corner++) {
			cornerNormals[corner] = corner + 1;
			cornerNormals[cornerCount + corner] = -(corner + 1);
			cornerNormals[2 * cornerCount + corner] = (corner % 5) - 2;
		}
		DualVFMeshTopologyEncoder.Result encoded =
				DualVFMeshTopologyEncoder.encode(coords.length / 3, planar(coords, coords.length / 3),
						triangles, cornerNormals);

		assertEquals(cornerCount, encoded.normals().length / 3,
				"a capped sheet stores one normal per corner and no more");

		TopologicallyCompressedRepDataRecord rep = parse(encoded.streams());
		DualVFMeshTopologyDecoder.CornerIndices corners = DualVFMeshTopologyDecoder.decodeCornerIndices(rep);
		int attributeCount = encoded.normals().length / 3;
		int[] cornerOfAttribute = encoded.cornerOfAttribute();
		for (int corner = 0; corner < corners.vertexIndices().length; corner++) {
			int attribute = corners.normalIndices()[corner];
			assertTrue(attribute >= 0 && attribute < attributeCount,
					"corner " + corner + " names face attribute " + attribute);
			int source = cornerOfAttribute[attribute];
			assertTrue(source >= 0, "face attribute " + attribute + " has no source corner");
			for (int component = 0; component < 3; component++) {
				assertEquals(cornerNormals[component * cornerCount + source],
						encoded.normals()[attribute + component * attributeCount],
						"normal component " + component + " of corner " + source);
			}
		}
	}

	/**
	 * A square annulus: an outer loop and an inner loop, so the mesh needs two cover faces and the
	 * coder must emit one per loop rather than one per boundary vertex.
	 */
	@Test
	void annulusSurvivesEncodeDecode() throws IOException {
		float[] coords = {
				0, 0, 0, 4, 0, 0, 4, 4, 0, 0, 4, 0,
				1, 1, 0, 3, 1, 0, 3, 3, 0, 1, 3, 0,
		};
		int[] triangles = {
				0, 4, 7, 0, 7, 3, 0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6,
		};
		assertOpenRoundTrip(coords, triangles, 8, 2);
	}

	@Test
	void nonManifoldVertexIsRefused() {
		// Two triangles that meet only at the origin: the origin's triangles sit in two separate
		// one-triangle fans, which no single face ring can hold.
		float[] coords = {0, 0, 0, 1, 0, 0, 0, 1, 0, -1, 0, 0, 0, -1, 0};
		int[] triangles = {0, 1, 2, 0, 3, 4};
		try {
			DualVFMeshTopologyEncoder.encode(5, planar(coords, 5), triangles, null);
			fail("a vertex with two fans must not be encoded");
		} catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("form its fan"),
					"unexpected message " + expected.getMessage());
		}
	}

	@Test
	void inconsistentlyOrientedMeshIsRefused() {
		float[] coords = {0, 0, 0, 1, 0, 0, 1, 1, 0, 0, 1, 0};
		int[] triangles = {0, 1, 2, 0, 1, 3};
		try {
			DualVFMeshTopologyEncoder.encode(4, planar(coords, 4), triangles, null);
			fail("a mesh that uses an edge twice in the same direction must not be encoded");
		} catch (IllegalArgumentException expected) {
			assertTrue(expected.getMessage().contains("consistently oriented"),
					"unexpected message " + expected.getMessage());
		}
	}

	// ---- helpers --------------------------------------------------------------------------

	/**
	 * A closed u by v torus grid: {@code u*v} vertices, {@code 2*u*v} triangles. Element 0 is the
	 * vertex count and the rest is the triangle list.
	 */
	private static int[] torus(int around, int across) {
		List<Integer> triangles = new ArrayList<>();
		for (int i = 0; i < around; i++) {
			for (int j = 0; j < across; j++) {
				int a = i * across + j;
				int b = i * across + (j + 1) % across;
				int c = ((i + 1) % around) * across + (j + 1) % across;
				int d = ((i + 1) % around) * across + j;
				triangles.add(a);
				triangles.add(b);
				triangles.add(c);
				triangles.add(a);
				triangles.add(c);
				triangles.add(d);
			}
		}
		return pack(around * across, triangles);
	}

	/**
	 * A closed tube of {@code segments} sides and {@code bands + 1} rings, capped at both ends:
	 * {@code 2 + (bands + 1) * segments} vertices and {@code 2 * (bands + 1) * segments} triangles.
	 */
	private static int[] cappedCylinder(int segments, int bands) {
		List<Integer> triangles = new ArrayList<>();
		int top = 0;
		int bottom = 1;
		int band = 2;
		for (int ring = 0; ring < bands; ring++) {
			for (int i = 0; i < segments; i++) {
				int a = band + ring * segments + i;
				int b = band + ring * segments + (i + 1) % segments;
				int c = band + (ring + 1) * segments + (i + 1) % segments;
				int d = band + (ring + 1) * segments + i;
				triangles.add(a);
				triangles.add(b);
				triangles.add(c);
				triangles.add(a);
				triangles.add(c);
				triangles.add(d);
			}
		}
		int lastBand = band + bands * segments;
		for (int i = 0; i < segments; i++) {
			triangles.add(top);
			triangles.add(band + (i + 1) % segments);
			triangles.add(band + i);
			triangles.add(bottom);
			triangles.add(lastBand + i);
			triangles.add(lastBand + (i + 1) % segments);
		}
		return pack(2 + (bands + 1) * segments, triangles);
	}

	private static int[] pack(int vertexCount, List<Integer> triangles) {
		int[] packed = new int[1 + triangles.size()];
		packed[0] = vertexCount;
		for (int i = 0; i < triangles.size(); i++) {
			packed[1 + i] = triangles.get(i);
		}
		return packed;
	}

	/**
	 * Coordinates that are distinct per vertex, for meshes whose geometry does not matter. Welding
	 * happens by exact position, so a coordinate triple unique to each vertex keeps the mesh's own
	 * vertex identity as the coder's.
	 */
	private static float[] distinctCoordinates(int vertexCount) {
		float[] coords = new float[3 * vertexCount];
		for (int vertex = 0; vertex < vertexCount; vertex++) {
			coords[3 * vertex] = vertex;
			coords[3 * vertex + 1] = 2 * vertex;
			coords[3 * vertex + 2] = 3 * vertex;
		}
		return coords;
	}

	/**
	 * The literals in this test are written vertex interleaved because that is how a mesh reads on
	 * the page, while the encoder takes planar axis blocks like the rest of the hub. A cube cannot
	 * simply be re-read as planar — that would collide two of its corners — so this transposes.
	 */
	private static float[] planar(float[] coords, int vertexCount) {
		float[] out = new float[coords.length];
		for (int vertex = 0; vertex < vertexCount; vertex++) {
			for (int component = 0; component < 3; component++) {
				out[component * vertexCount + vertex] = coords[3 * vertex + component];
			}
		}
		return out;
	}

	private static void assertRoundTrip(float[] coords, int[] triangles, int vertexCount) throws IOException {
		// The literals below are written vertex interleaved for readability, while the encoder takes
		// planar axis blocks like the rest of the hub. Convert once here and keep comparing against
		// the readable layout.
		DualVFMeshTopologyEncoder.Result encoded =
				DualVFMeshTopologyEncoder.encode(vertexCount, planar(coords, vertexCount), triangles, null);
		assertEquals(vertexCount, encoded.positions().length / 3, "one position per primal vertex");

		TopologicallyCompressedRepDataRecord rep = parse(encoded.streams());
		int[] decoded = DualVFMeshTopologyDecoder.decodeTriangleIndices(rep, vertexCount);

		assertEquals(triangles.length, decoded.length, "corner count");

		// The decoder names a primal vertex by the coder face that created it, so the decoded index
		// space is the encoder's face order. Map it back to the caller's vertex order before
		// comparing, then compare the triangle sets rather than their order.
		int[] named = new int[decoded.length];
		for (int corner = 0; corner < decoded.length; corner++) {
			named[corner] = encoded.faceToVertex()[decoded[corner]];
		}
		assertEquals(normalize(triangles), normalize(named), "triangle set");

		// The fan triangulation names triangles in its own order, so corners cannot be compared
		// positionally. What the renderer needs is that the position stored at the index a corner
		// names is the coordinate of the vertex that corner denotes.
		float[] recovered = recoveredPositions(encoded);
		for (int corner = 0; corner < decoded.length; corner++) {
			int source = named[corner];
			assertTrue(sameCoordinate(coords, source, recovered, decoded[corner]),
					"corner " + corner + " names vertex " + source + " but its position is "
							+ coordinate(recovered, decoded[corner]) + " instead of "
							+ coordinate(coords, source));
		}

		// Every welded vertex of the input must be stored exactly once, so the mesh loses no vertex.
		int[] hits = new int[vertexCount];
		for (int vertex = 0; vertex < vertexCount; vertex++) {
			for (int stored = 0; stored < vertexCount; stored++) {
				if (sameCoordinate(coords, vertex, recovered, stored)) {
					hits[vertex]++;
				}
			}
			assertEquals(1, hits[vertex], "vertex " + vertex + " (" + coordinate(coords, vertex)
					+ ") appears " + hits[vertex] + " times in the decoded positions");
		}
	}

	/**
	 * Round trips an open mesh and additionally checks that the coder capped every boundary loop with
	 * exactly one cover face: an extra dual vertex carrying the filler group and flag, which the
	 * reader must drop again so the decoded mesh has no cap triangles.
	 */
	private static void assertOpenRoundTrip(float[] coords, int[] triangles, int vertexCount,
			int expectedCovers) throws IOException {
		DualVFMeshTopologyEncoder.Result encoded =
				DualVFMeshTopologyEncoder.encode(vertexCount, planar(coords, vertexCount), triangles, null);
		assertEquals(vertexCount, encoded.positions().length / 3, "one position per primal vertex");

		int[] groups = encoded.streams().vertexGroups();
		int[] flags = encoded.streams().vertexFlags();
		int fillerGroups = 0;
		int fillerFlags = 0;
		for (int vertex = 0; vertex < groups.length; vertex++) {
			if (groups[vertex] == -1) {
				fillerGroups++;
			}
			if (flags[vertex] == 1) {
				fillerFlags++;
			}
		}
		assertEquals(expectedCovers, fillerGroups, "cover faces named by the filler group");
		assertEquals(expectedCovers, fillerFlags, "cover faces named by the filler flag");
		assertEquals(triangles.length / 3 + expectedCovers, encoded.streams().vertexValences().length,
				"one dual vertex per triangle plus one per boundary loop");

		TopologicallyCompressedRepDataRecord rep = parse(encoded.streams());
		int[] decoded = DualVFMeshTopologyDecoder.decodeTriangleIndices(rep, vertexCount);
		assertEquals(triangles.length, decoded.length, "corner count");

		int[] named = new int[decoded.length];
		for (int corner = 0; corner < decoded.length; corner++) {
			named[corner] = encoded.faceToVertex()[decoded[corner]];
		}
		assertEquals(normalize(triangles), normalize(named), "triangle set");

		float[] recovered = recoveredPositions(encoded);
		for (int corner = 0; corner < decoded.length; corner++) {
			assertTrue(sameCoordinate(coords, named[corner], recovered, decoded[corner]),
					"corner " + corner + " names vertex " + named[corner] + " but holds "
							+ coordinate(recovered, decoded[corner]));
		}
	}

	/** True when both index/arrays hold the same three float bits. */
	private static boolean sameCoordinate(float[] expected, int expectedIndex, float[] actual, int actualIndex) {
		return Float.floatToRawIntBits(expected[3 * expectedIndex])
					== Float.floatToRawIntBits(actual[3 * actualIndex])
				&& Float.floatToRawIntBits(expected[3 * expectedIndex + 1])
					== Float.floatToRawIntBits(actual[3 * actualIndex + 1])
				&& Float.floatToRawIntBits(expected[3 * expectedIndex + 2])
					== Float.floatToRawIntBits(actual[3 * actualIndex + 2]);
	}

	private static String coordinate(float[] coords, int index) {
		return "[" + coords[3 * index] + ", " + coords[3 * index + 1] + ", " + coords[3 * index + 2] + "]";
	}

	/** The coordinate array the hub would store: one position per coder face, in creation order. */
	private static float[] recoveredPositions(DualVFMeshTopologyEncoder.Result encoded) {
		float[] planar = encoded.positions();
		int vertexCount = planar.length / 3;
		float[] interleaved = new float[planar.length];
		for (int vertex = 0; vertex < vertexCount; vertex++) {
			interleaved[3 * vertex] = planar[vertex];
			interleaved[3 * vertex + 1] = planar[vertex + vertexCount];
			interleaved[3 * vertex + 2] = planar[vertex + 2 * vertexCount];
		}
		return interleaved;
	}

	private static TopologicallyCompressedRepDataRecord parse(DualVFMeshTopologyEncoder.Streams streams)
			throws IOException {
		byte[] bytes = repData(streams);
		ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
		BitByteBuffer bitBuffer = new BitByteBuffer(buffer);
		bitBuffer.setMajorVersion(10);
		return TopologicallyCompressedRepDataRecord.fromByteBuffer(bitBuffer, 0);
	}

	/** Writes the streams in the order and with the predictors the production reader expects. */
	private static byte[] repData(DualVFMeshTopologyEncoder.Streams streams) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		for (int context = 0; context < 8; context++) {
			Int32CdpWriter.write(out, streams.faceDegrees()[context], NULL, MAJOR_VERSION);
		}
		Int32CdpWriter.write(out, streams.vertexValences(), NULL, MAJOR_VERSION);
		Int32CdpWriter.write(out, streams.vertexGroups(), NULL, MAJOR_VERSION);
		Int32CdpWriter.write(out, streams.vertexFlags(), LAG1, MAJOR_VERSION);
		for (int context = 0; context < 8; context++) {
			Int32CdpWriter.write(out, streams.faceAttributeMasks()[context], NULL, MAJOR_VERSION);
		}
		Int32CdpWriter.write(out, streams.faceAttributeMaskHigh(), NULL, MAJOR_VERSION);
		Int32CdpWriter.writeRawWords(out, streams.highDegreeFaceAttributeMasks());
		Int32CdpWriter.write(out, streams.splitFaceSyms(), LAG1, MAJOR_VERSION);
		Int32CdpWriter.write(out, streams.splitFacePositions(), NULL, MAJOR_VERSION);
		writeUnsignedInt(out, 0x5A5A5A5AL);
		// The reader walks on into the vertex records container. This test only asserts the topology
		// streams, so the zeros keep that incidental walk from reporting a truncated container.
		out.write(new byte[24]);
		return out.toByteArray();
	}

	private static void writeUnsignedInt(ByteArrayOutputStream out, long value) {
		out.write((int) (value & 0xFF));
		out.write((int) ((value >>> 8) & 0xFF));
		out.write((int) ((value >>> 16) & 0xFF));
		out.write((int) ((value >>> 24) & 0xFF));
	}

	/**
	 * Sorts triangles and rotates each to start at its smallest index, so the two sides may name
	 * the same triangle from a different corner. Winding is kept, which is what the coder promises
	 * to preserve.
	 */
	private static String normalize(int[] indices) {
		List<String> triangles = new ArrayList<>();
		for (int i = 0; i + 2 < indices.length; i += 3) {
			int[] rotated = rotate(indices[i], indices[i + 1], indices[i + 2]);
			triangles.add(rotated[0] + "," + rotated[1] + "," + rotated[2]);
		}
		triangles.sort(String::compareTo);
		return triangles.toString();
	}

	private static int[] rotate(int a, int b, int c) {
		int min = Math.min(a, Math.min(b, c));
		if (a == min) {
			return new int[] {a, b, c};
		}
		if (b == min) {
			return new int[] {b, c, a};
		}
		return new int[] {c, a, b};
	}

}
