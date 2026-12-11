package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.geometry.GeometryCodec;
import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.segments.LsgNode;

import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.TestFactory;

import java.lang.foreign.MemorySegment;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.DynamicContainer.dynamicContainer;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Freezes what the reader currently produces, so the Voyager Core refactor (decode-once
 * geometry, {@code JtSnapshot}, parallel parse) can be checked for behavioural parity instead
 * of eyeballed render comparisons.
 *
 * <p>Per fixture it records structural counts plus an order-independent checksum of the
 * dequantized position and normal buffers. Expected values live in
 * {@code src/test/resources/golden/geometry-golden.txt} and are committed; the fixtures
 * themselves are not all committed, so the external corpus is only checked when
 * {@code -Dvoyager.fixtures=<dir>} points at it.</p>
 *
 * <p>Run {@code -Dvoyager.golden.update=true} to rewrite the golden file after an intentional
 * change, then review the diff.</p>
 */
class GoldenSnapshotTest {

	/** System property naming the directory holding the uncommitted JT corpus. */
	static final String FIXTURES_PROP = "voyager.fixtures";
	/** Set to {@code true} to regenerate the golden file instead of verifying it. */
	static final String UPDATE_PROP = "voyager.golden.update";

	private static final Path GOLDEN_FILE =
			Path.of("src", "test", "resources", "golden", "geometry-golden.txt");

	/**
	 * Fixtures that ship with the repository, so the test always has something real to check
	 * without the external corpus. Listed explicitly rather than globbed: the ten
	 * {@code example_block_jt10.3 - Kopie (N).jt} files are byte-identical duplicates and
	 * scoring the same bytes ten times only inflates the signal.
	 */
	private static final List<String> COMMITTED_FIXTURES = List.of(
			"src/main/resources/9.5/CoffeeMaker.jt",
			"src/main/resources/example_block_jt10.3.jt");

	/**
	 * Subtrees of the external corpus that mirror others byte-for-byte, skipped so the same
	 * bytes are not measured twice. Mirrors the dedup the render-parity harness does.
	 */
	private static final List<String> EXCLUDED_CORPUS_DIRS = List.of("CAD-Files");

	@TestFactory
	Stream<DynamicNode> goldenSnapshots() throws IOException {
		List<Path> fixtures = resolveFixtures();
		assumeTrue(!fixtures.isEmpty(),
				"No JT fixtures found; set -D" + FIXTURES_PROP + "=<dir> to include the external corpus.");

		// Snapshots are taken up front so that rewriting the golden file cannot race the
		// dynamic tests that assert against it.
		Map<String, Snapshot> actual = new LinkedHashMap<>();
		for (Path fixture : fixtures) {
			actual.put(fixtureKey(fixture), takeSnapshot(fixture));
		}

		if (Boolean.getBoolean(UPDATE_PROP)) {
			writeGoldenFile(actual);
			List<DynamicNode> done = List.of(
					dynamicTest("captured " + actual.size() + " fixtures", () -> { }));
			return Stream.of(dynamicContainer("golden snapshots (golden file rewritten)",
					done.stream()));
		}

		Map<String, Snapshot> expected = readGoldenFile();
		List<DynamicNode> tests = new ArrayList<>();
		for (Map.Entry<String, Snapshot> entry : actual.entrySet()) {
			String key = entry.getKey();
			Snapshot shot = entry.getValue();
			Snapshot want = expected.get(key);
			tests.add(dynamicTest(key, () -> {
				assumeTrue(want != null, () -> "No golden entry for " + key + " yet; run with -D"
						+ UPDATE_PROP + "=true to capture it.");
				assertEquals(want, shot, () -> "Geometry drift for fixture " + key);
			}));
		}
		return Stream.of(dynamicContainer("golden snapshots", tests.stream()));
	}

	// ---- fixture discovery ----------------------------------------------------------------

	/** Package visible so the round-trip test can walk the same fixture set. */
	static List<Path> resolveFixtures() {
		List<Path> fixtures = new ArrayList<>();
		for (String relative : COMMITTED_FIXTURES) {
			Path p = Path.of(relative);
			if (Files.isRegularFile(p)) fixtures.add(p);
		}

		String dir = System.getProperty(FIXTURES_PROP);
		if (dir != null && !dir.isBlank()) {
			Path root = Path.of(dir);
			assumeTrue(Files.isDirectory(root), "Corpus directory " + root + " does not exist.");
			try (Stream<Path> walk = Files.walk(root)) {
				walk.filter(Files::isRegularFile)
						.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jt"))
						.filter(p -> containsNoExcludedDir(root.relativize(p)))
						.sorted(Comparator.comparing(GoldenSnapshotTest::fixtureKey))
						.forEach(fixtures::add);
			} catch (IOException e) {
				throw new UncheckedIOException("Failed to walk corpus " + root, e);
			}
		}
		return fixtures;
	}

	private static boolean containsNoExcludedDir(Path relative) {
		for (Path part : relative) {
			if (EXCLUDED_CORPUS_DIRS.contains(part.toString())) return false;
		}
		return true;
	}

	/**
	 * Stable identity for a fixture. Corpus files are keyed by file name only, so moving a file
	 * inside the corpus does not orphan its golden entry; committed fixtures keep their path
	 * because their names are generic.
	 */
	/** Package visible so the round-trip test reports the same identity. */
	static String fixtureKey(Path fixture) {
		boolean committed = COMMITTED_FIXTURES.stream()
				.anyMatch(c -> Path.of(c).normalize().toString()
						.equalsIgnoreCase(fixture.normalize().toString()));
		return committed
				? fixture.normalize().toString().replace('\\', '/')
				: fixture.getFileName().toString();
	}

	// ---- snapshot --------------------------------------------------------------------------

	/** Package visible so the round-trip test can score a written file with the same yardstick. */
	record Snapshot(int nodes,
	                        String nodeTypes,
	                        int geometryNodes,
	                        int vertices,
	                        int triangles,
	                        int corners,
	                        int normalVertices,
	                        long positionHash,
	                        long normalHash,
	                        int boundsNodes,
	                        long boundsHash,
	                        int localXformNodes,
	                        int worldXformNodes,
	                        long worldXformHash,
	                        int hiddenNodes,
	                        long visibilityHash,
	                        int metadataNodes,
	                        long metadataHash,
	                        int pmiNodes,
	                        int pmiSegments,
	                        long pmiHash) {

		String toLine() {
			return String.join("\t",
					"nodes=" + nodes,
					"types=" + nodeTypes,
					"geom=" + geometryNodes,
					"verts=" + vertices,
					"tris=" + triangles,
					"corners=" + corners,
					"normals=" + normalVertices,
					"pos=" + Long.toHexString(positionHash),
					"norm=" + Long.toHexString(normalHash),
					"bnodes=" + boundsNodes,
					"bbox=" + Long.toHexString(boundsHash),
					"xnodes=" + localXformNodes,
					"xwnodes=" + worldXformNodes,
					"xform=" + Long.toHexString(worldXformHash),
					"hidden=" + hiddenNodes,
					"vis=" + Long.toHexString(visibilityHash),
					"meta=" + metadataNodes,
					"metastr=" + Long.toHexString(metadataHash),
					"pmi=" + pmiNodes,
					"pmiseg=" + pmiSegments,
					"pmistr=" + Long.toHexString(pmiHash));
		}

		static Snapshot fromLine(String line) {
			Map<String, String> f = new TreeMap<>();
			for (String token : line.split("\t")) {
				int eq = token.indexOf('=');
				if (eq > 0) f.put(token.substring(0, eq), token.substring(eq + 1));
			}
			return new Snapshot(
					Integer.parseInt(f.get("nodes")),
					f.get("types"),
					Integer.parseInt(f.get("geom")),
					Integer.parseInt(f.get("verts")),
					Integer.parseInt(f.get("tris")),
					Integer.parseInt(f.getOrDefault("corners", "0")),
					Integer.parseInt(f.get("normals")),
					Long.parseUnsignedLong(f.get("pos"), 16),
					Long.parseUnsignedLong(f.get("norm"), 16),
					Integer.parseInt(f.getOrDefault("bnodes", "0")),
					Long.parseUnsignedLong(f.getOrDefault("bbox", "0"), 16),
					Integer.parseInt(f.getOrDefault("xnodes", "0")),
					Integer.parseInt(f.getOrDefault("xwnodes", "0")),
					Long.parseUnsignedLong(f.getOrDefault("xform", "0"), 16),
					Integer.parseInt(f.getOrDefault("hidden", "0")),
					Long.parseUnsignedLong(f.getOrDefault("vis", "0"), 16),
					Integer.parseInt(f.getOrDefault("meta", "0")),
					Long.parseUnsignedLong(f.getOrDefault("metastr", "0"), 16),
					Integer.parseInt(f.getOrDefault("pmi", "0")),
					Integer.parseInt(f.getOrDefault("pmiseg", "0")),
					Long.parseUnsignedLong(f.getOrDefault("pmistr", "0"), 16));
		}
	}

	/** Package visible so the round-trip test can compare before and after. */
	static Snapshot takeSnapshot(Path fixture) throws IOException {
		JtReader reader = new JtReader();
		reader.startReading(fixture);

		Map<String, Integer> typeCounts = new TreeMap<>();
		for (LsgNode node : reader.getNodeMap().values()) {
			typeCounts.merge(node.nodeType, 1, Integer::sum);
		}

		int allNodes = reader.getNodeMap().size();

		String types = typeCounts.entrySet().stream()
				.map(e -> e.getKey() + ":" + e.getValue())
				.reduce((a, b) -> a + "," + b)
				.orElse("");

		int withGeometry = 0;
		int vertices = 0, triangles = 0, corners = 0, normalVertices = 0;
		long posHash = 0, normHash = 0;
		int boundsNodes = 0;
		long boundsHash = 0;
		int localXformNodes = 0;
		int worldXformNodes = 0;
		long worldXformHash = 0;
		int hiddenNodes = 0;
		long visibilityHash = 0;
		int metadataNodes = 0;
		long metadataHash = 0;
		int pmiNodes = 0;
		int pmiSegments = 0;
		long pmiHash = 0;
		try (JtSnapshot snapshot = JtFile.open(fixture)) {
			// Geometry is read through the handles, walking the tree in the same preorder the
			// legacy node tree produced. The checksums sum per vertex so they do not depend on the
			// order, but the geometry count does: only nodes reachable from a root are counted.
			List<NodeHandle> geometryNodes = new ArrayList<>();
			for (NodeHandle root : snapshot.roots()) {
				collectGeometryNodes(root, geometryNodes);
			}
			withGeometry = geometryNodes.size();
			for (NodeHandle node : geometryNodes) {
				GeometryRef ref = node.geometry();
				if (ref == null) {
					continue;
				}
				if (ref.positionComponentCount() == 3) {
					vertices += ref.vertexCount();
					posHash = mix(posHash, ref.positions(), 3, ref.vertexCount());
				}
				if (ref.representation() != null) {
					triangles += (int) (ref.triangles().byteSize() / Integer.BYTES) / 3;
					corners += (int) (ref.corners().byteSize() / Integer.BYTES);
				}
				if (ref.normalCount() > 0) {
					normalVertices += ref.normalCount();
					normHash = mix(normHash, ref.normals(), 3, ref.normalCount());
				}
			}

			for (NodeHandle node : snapshot.nodes()) {
				BoundingBox box = node.bounds();
				if (box.isValid()) {
					boundsNodes++;
					boundsHash += mixBox(box);
				}
				// A node with a transform of its own is the interesting case; a node that merely
				// inherits one still has to land in the right place, so both counts are recorded.
				if (!node.localTransform().isIdentity()) {
					localXformNodes++;
				}
				Matrix4x4f world = node.worldTransform();
				if (!world.isIdentity()) {
					worldXformNodes++;
					worldXformHash += mixMatrix(world);
				}
				if (!node.visible()) {
					hiddenNodes++;
				}
				// Every node contributes its own visibility, so the checksum catches a flag that
				// is read but not propagated down the tree as well as one that is missed entirely.
				visibilityHash = mixScalar(visibilityHash, node.id().index());
				visibilityHash = mixScalar(visibilityHash, node.visible() ? 1L : 0L);
				// Metadata is the per-node key/value view. Summing a per-node checksum over the
				// properties keeps the column independent of node order while still catching a
				// property that lands on the wrong node or a value that changed.
				List<MetadataStore.Property> props = node.properties();
				if (!props.isEmpty()) {
					metadataNodes++;
					long h = 0xcbf29ce484222325L;
					for (MetadataStore.Property prop : props) {
						h = mixText(h, prop.key());
						h = mixText(h, prop.value());
						h = mixText(h, prop.type());
					}
					metadataHash += h;
				}
				// PMI is recorded as the segments each node owns, keyed by GUID so a segment that
				// moves to a different node changes the checksum. The annotation bodies themselves
				// stay as bytes, so there is nothing per-node to compare beyond the links.
				List<SegmentInfo> pmiLinks = node.pmiSegments();
				if (!pmiLinks.isEmpty()) {
					pmiNodes++;
					long h = 0xcbf29ce484222325L;
					for (SegmentInfo info : pmiLinks) {
						h = mixText(h, info.guid());
					}
					pmiHash += h;
				}
			}
			pmiSegments = snapshot.pmi().pmiSegments().size();
		}

		return new Snapshot(allNodes, types, withGeometry,
				vertices, triangles, corners, normalVertices, posHash, normHash,
				boundsNodes, boundsHash, localXformNodes, worldXformNodes, worldXformHash,
				hiddenNodes, visibilityHash, metadataNodes, metadataHash,
				pmiNodes, pmiSegments, pmiHash);
	}

	/** FNV-1a over the characters of a string, mixed into a running checksum. */
	private static long mixText(long seed, String text) {
		long h = seed;
		for (int i = 0; i < text.length(); i++) {
			h ^= text.charAt(i);
			h *= 0x100000001b3L;
		}
		return h;
	}

	/**
	 * FNV-1a over the raw bits of a matrix, so the checksum changes if any component drifts by a
	 * single bit. Summed per node, therefore independent of traversal order.
	 */
	private static long mixMatrix(Matrix4x4f matrix) {
		long h = 0xcbf29ce484222325L;
		for (float value : matrix.storage()) {
			h ^= (Float.floatToRawIntBits(value) & 0xffffffffL);
			h *= 0x100000001b3L;
		}
		return h;
	}

	/**
	 * FNV-1a over a single scalar, mixed into a running checksum. Used for the visibility column,
	 * where there is no array to hash.
	 */
	private static long mixScalar(long seed, long value) {
		long h = seed;
		h ^= value;
		h *= 0x100000001b3L;
		return h;
	}

	/**
	 * FNV-1a over the raw IEEE-754 bits of a box, component by component. Summed into the bounds
	 * checksum, so the value does not depend on which node the box came from.
	 */
	private static long mixBox(BoundingBox box) {
		long h = 0xcbf29ce484222325L;
		float[] components = {box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ()};
		for (float value : components) {
			h ^= (Float.floatToRawIntBits(value) & 0xffffffffL);
			h *= 0x100000001b3L;
		}
		return h;
	}

	/**
	 * FNV-1a per vertex over the raw IEEE-754 bits of its components, summed into the seed.
	 * Summation is commutative, so the checksum is independent of vertex order: it guards the
	 * decoded values, not the traversal order. A refactor that reorders vertices without
	 * changing their coordinates still matches; one that flips a single bit anywhere does not.
	 *
	 * <p>The buffer is planar: {@code components} planes of {@code count} floats each, so
	 * component {@code c} of vertex {@code i} lives at {@code c * count + i}.</p>
	 */
	private static long mix(long seed, MemorySegment buffer, int components, int count) {
		if (buffer == null || buffer == GeometryCodec.NULL || components <= 0 || count <= 0) {
			return seed;
		}
		long sum = seed;
		for (int i = 0; i < count; i++) {
			long h = 0xcbf29ce484222325L;
			for (int c = 0; c < components; c++) {
				float value = buffer.getAtIndex(GeometryCodec.JAVA_FLOAT, (long) c * count + i);
				h ^= (Float.floatToRawIntBits(value) & 0xffffffffL);
				h *= 0x100000001b3L;
			}
			sum += h;
		}
		return sum;
	}

	/** Preorder walk that keeps every node carrying geometry, mirroring the legacy tree walk. */
	private static void collectGeometryNodes(NodeHandle node, List<NodeHandle> out) {
		if (node.hasGeometry()) {
			out.add(node);
		}
		for (NodeHandle child : node.children()) {
			collectGeometryNodes(child, out);
		}
	}

	// ---- golden file -----------------------------------------------------------------------

	private static Map<String, Snapshot> readGoldenFile() throws IOException {
		Map<String, Snapshot> map = new LinkedHashMap<>();
		if (!Files.isRegularFile(GOLDEN_FILE)) return map;
		for (String line : Files.readAllLines(GOLDEN_FILE, StandardCharsets.UTF_8)) {
			String s = line.trim();
			if (s.isEmpty() || s.startsWith("#")) continue;
			int tab = s.indexOf('\t');
			if (tab < 0) continue;
			map.put(s.substring(0, tab), Snapshot.fromLine(s.substring(tab + 1)));
		}
		return map;
	}

	private static void writeGoldenFile(Map<String, Snapshot> snapshots) {
		try {
			Files.createDirectories(GOLDEN_FILE.getParent());
			StringBuilder sb = new StringBuilder();
			sb.append("# Voyager geometry golden snapshot.\n");
			sb.append("# Fields are tab separated. One line per fixture: <key>\tnodes=..\ttypes=..\tgeom=..\tverts=..\ttris=..\tcorners=..\tnormals=..\tpos=..\tnorm=..\tbnodes=..\tbbox=..\txnodes=..\txwnodes=..\txform=..\thidden=..\tvis=..\n");
			sb.append("# xnodes counts nodes with a non-identity local transform, xwnodes those with a non-identity world transform, xform hashes every world transform.\n");
			sb.append("# hidden counts nodes reporting visible() == false, vis hashes the visibility of every node (so a flag read but not inherited still shows up).\n");
			sb.append("# Regenerate with -D").append(UPDATE_PROP).append("=true and review the diff before committing.\n");
			for (Map.Entry<String, Snapshot> e : snapshots.entrySet()) {
				sb.append(e.getKey()).append('\t').append(e.getValue().toLine()).append('\n');
			}
			Files.writeString(GOLDEN_FILE, sb.toString(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
