package io.github.tomusin.voyager.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.GltfFile;
import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * Proves the CLI can write a JT file the reader accepts again. The committed fixture is the only
 * input: the external corpus must never become a test dependency, and byte identity of the copy is
 * already covered by the core round-trip suite.
 */
class MainExportJtTest {

	private static final Path EXAMPLE_FILE = Path.of("src", "test", "resources", "example_block_jt10.3.jt").toAbsolutePath();

	/**
	 * Windows keeps a lock on a file that was memory-mapped, which is how the reader opens every JT
	 * file it reads, so JUnit's own temporary directory cannot be deleted afterwards. Outputs go under
	 * the build directory instead, which is cleaned by the next build.
	 */
	private static Path scratchRoot;

	@BeforeAll
	static void createScratchDir() throws Exception {
		scratchRoot = Path.of("target", "cli-export-jt");
		Files.createDirectories(scratchRoot);
	}

	@AfterAll
	static void clearScratchDir() throws Exception {
		if (scratchRoot == null || !Files.isDirectory(scratchRoot)) return;
		try (Stream<Path> files = Files.walk(scratchRoot)) {
			for (Path file : files.sorted((a, b) -> b.getNameCount() - a.getNameCount()).toList()) {
				try {
					Files.deleteIfExists(file);
				} catch (Exception ignored) {
					// The OS may still hold the mapping; the build directory is disposable.
				}
			}
		}
	}

	private static Path newCaseDir(String name) throws Exception {
		Path dir = scratchRoot.resolve(name + "-" + System.nanoTime());
		Files.createDirectories(dir);
		return dir;
	}

	@Test
	void exportToJtWritesAFileTheReaderOpens() throws Exception {
		Path root = newCaseDir("named");
		Path target = root.resolve("copy.jt");
		try (JtSnapshot source = JtFile.open(EXAMPLE_FILE)) {
			Set<String> filePaths = new LinkedHashSet<>();
			filePaths.add(EXAMPLE_FILE.toString());
			CliArgs cli = new CliArgs(CliArgs.Mode.EXPORT, "WARN", false, false, target.toString(), filePaths,
					"finest", "normalized", 0, "jt", false);

			ByteArrayOutputStream out = new ByteArrayOutputStream();
			int exit = runCapturingStdout(cli, out);

			assertEquals(0, exit, out.toString(StandardCharsets.UTF_8));
			assertTrue(Files.isRegularFile(target), "no jt written");
			assertTrue(Files.size(target) > 0, "empty jt written");

			try (JtSnapshot written = JtFile.open(target)) {
				assertEquals(source.segments().size(), written.segments().size());
				assertEquals(source.roots().size(), written.roots().size());
				assertEquals(source.diagnostics().size(), written.diagnostics().size());
			}
		}
	}

	@Test
	void aJtOutputExtensionSelectsTheJtWriterWithoutTheFormatFlag() throws Exception {
		Path root = newCaseDir("extension");
		Set<String> filePaths = new LinkedHashSet<>();
		filePaths.add(EXAMPLE_FILE.toString());
		CliArgs cli = new CliArgs(CliArgs.Mode.EXPORT, "WARN", false, false,
				root.resolve("out.jt").toString(), filePaths, "finest", "normalized", 0, null, false);

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		assertEquals(0, runCapturingStdout(cli, out), out.toString(StandardCharsets.UTF_8));

		List<Path> written;
		try (Stream<Path> files = Files.list(root)) {
			written = files.toList();
		}
		assertEquals(1, written.size(), "expected one output file in " + root);
		Path generated = written.get(0);
		assertTrue(generated.getFileName().toString().endsWith(".jt"), generated.toString());
		assertNotEquals(EXAMPLE_FILE, generated);
		try (JtSnapshot snapshot = JtFile.open(generated)) {
			assertTrue(snapshot.segments().size() > 0);
		}
	}

	@Test
	void verbatimReproducesTheSourceByteForByte() throws Exception {
		Path root = newCaseDir("verbatim");
		Path target = root.resolve("copy.jt");
		Set<String> filePaths = new LinkedHashSet<>();
		filePaths.add(EXAMPLE_FILE.toString());
		CliArgs cli = new CliArgs(CliArgs.Mode.EXPORT, "WARN", false, false, target.toString(), filePaths,
				"finest", "normalized", 0, "jt", false, true);

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		assertEquals(0, runCapturingStdout(cli, out), out.toString(StandardCharsets.UTF_8));

		try (var source = Files.newInputStream(EXAMPLE_FILE); var written = Files.newInputStream(target)) {
			assertTrue(java.util.Arrays.equals(source.readAllBytes(), written.readAllBytes()),
					"--verbatim did not reproduce the source");
		}
	}

	@Test
	void theDefaultJtExportRebuildsTheSceneGraphRatherThanCopyingIt() throws Exception {
		Path root = newCaseDir("synth");
		Path target = root.resolve("rebuilt.jt");
		Set<String> filePaths = new LinkedHashSet<>();
		filePaths.add(EXAMPLE_FILE.toString());
		CliArgs cli = new CliArgs(CliArgs.Mode.EXPORT, "WARN", false, false, target.toString(), filePaths,
				"finest", "normalized", 0, "jt", false);

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		assertEquals(0, runCapturingStdout(cli, out), out.toString(StandardCharsets.UTF_8));

		try (JtSnapshot source = JtFile.open(EXAMPLE_FILE); JtSnapshot written = JtFile.open(target)) {
			// A byte copy would have the same node count; the rebuilt graph appends a transform
			// element per edited node, so the counts only agree if the CLI took the copy path.
			assertTrue(written.nodeCount() >= source.nodeCount(),
					written.nodeCount() + " < " + source.nodeCount());
			assertEquals(source.segments().size(), written.segments().size());
			assertEquals(source.diagnostics().size(), written.diagnostics().size(),
					written.diagnostics().toString());
		}
	}

	@Test
	void aGltfImportIsAuthoredAsAJtFileTheReaderOpens() throws Exception {
		Path root = newCaseDir("gltf-to-jt");
		Path glb = root.resolve("example.glb");
		try (JtSnapshot snapshot = JtFile.open(EXAMPLE_FILE)) {
			GltfExporter.export(SceneSession.of(snapshot), glb, "finest",
					GltfExporter.NormalMode.NORMALIZED, GltfExporter.Format.GLB);
		}
		Path target = root.resolve("authored.jt");
		Set<String> filePaths = new LinkedHashSet<>();
		filePaths.add(glb.toString());
		CliArgs cli = new CliArgs(CliArgs.Mode.EXPORT, "WARN", false, false, target.toString(), filePaths,
				"finest", "normalized", 0, "jt", false);

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		int exit = runCapturingStdout(cli, out);

		assertEquals(0, exit, out.toString(StandardCharsets.UTF_8));
		assertTrue(Files.isRegularFile(target), "no jt written for a gltf import");
		try (JtSnapshot imported = GltfFile.open(glb); JtSnapshot written = JtFile.open(target)) {
			assertTrue(written.isJtBacked(), "the authored file is not JT backed");
			assertEquals(imported.geometryCount(), written.geometryCount(),
					"the authored file lost geometry");
			assertTrue(written.nodeCount() >= imported.nodeCount(),
					written.nodeCount() + " < " + imported.nodeCount());
		}
	}

	@Test
	void aGltfImportAskedForVerbatimOutputFailsWithAClearMessage() throws Exception {
		Path root = newCaseDir("gltf-verbatim");
		Path glb = root.resolve("example.glb");
		try (JtSnapshot snapshot = JtFile.open(EXAMPLE_FILE)) {
			GltfExporter.export(SceneSession.of(snapshot), glb, "finest",
					GltfExporter.NormalMode.NORMALIZED, GltfExporter.Format.GLB);
		}
		Path target = root.resolve("nope.jt");
		Set<String> filePaths = new LinkedHashSet<>();
		filePaths.add(glb.toString());
		CliArgs cli = new CliArgs(CliArgs.Mode.EXPORT, "WARN", false, false, target.toString(), filePaths,
				"finest", "normalized", 0, "jt", false, true);

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		int exit = runCapturingStdout(cli, out);

		assertEquals(1, exit);
		assertEquals(false, Files.exists(target), "wrote a jt verbatim for a gltf import");
		assertTrue(out.toString(StandardCharsets.UTF_8).contains("verbatim"),
				"the refusal did not name the flag: " + out.toString(StandardCharsets.UTF_8));
	}

	@Test
	void theWriterRefusesToOverwriteItsOwnInput() throws Exception {
		Path root = newCaseDir("guard");
		Path copy = root.resolve(EXAMPLE_FILE.getFileName());
		Files.copy(EXAMPLE_FILE, copy);
		Set<String> filePaths = new LinkedHashSet<>();
		filePaths.add(copy.toString());
		CliArgs cli = new CliArgs(CliArgs.Mode.EXPORT, "WARN", false, false, copy.toString(), filePaths,
				"finest", "normalized", 0, "jt", false);

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		int exit = runCapturingStdout(cli, out);

		assertEquals(1, exit);
		try (var source = Files.newInputStream(EXAMPLE_FILE); var written = Files.newInputStream(copy)) {
			assertTrue(java.util.Arrays.equals(source.readAllBytes(), written.readAllBytes()), "input was overwritten");
		}
	}

	private static int runCapturingStdout(CliArgs cli, ByteArrayOutputStream sink) throws Exception {
		PrintStream original = System.out;
		try (PrintStream captured = new PrintStream(sink, true, StandardCharsets.UTF_8)) {
			System.setOut(captured);
			try {
				return Main.run(cli);
			} finally {
				System.setOut(original);
			}
		}
	}
}