package io.github.tomusin.voyager.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.hub.SceneSession;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * The --import mode is the reader side of the same scene model the exporter writes, so the
 * round trip through a committed fixture is the cheapest way to prove the two agree without
 * reaching for any external corpus.
 */
class MainImportTest {

	private static final Path EXAMPLE_FILE = Path.of("src", "test", "resources", "example_block_jt10.3.jt").toAbsolutePath();

	@Test
	void importsAGlbTheExporterWrote(@TempDir Path root) throws Exception {
		Path glb = root.resolve("example.glb");
		try (JtSnapshot snapshot = JtFile.open(EXAMPLE_FILE)) {
			GltfExporter.export(SceneSession.of(snapshot), glb, "finest",
					GltfExporter.NormalMode.NORMALIZED, GltfExporter.Format.GLB);
		}
		assertEquals(true, Files.isRegularFile(glb));

		Set<String> filePaths = new LinkedHashSet<>();
		filePaths.add(glb.toString());
		CliArgs cli = new CliArgs(CliArgs.Mode.IMPORT, "WARN", false, false, null, filePaths, "finest");

		ByteArrayOutputStream out = new ByteArrayOutputStream();
		int exit;
		try (PrintStream captured = new PrintStream(out, true, StandardCharsets.UTF_8)) {
			PrintStream original = System.out;
			System.setOut(captured);
			try {
				exit = Main.run(cli);
			} finally {
				System.setOut(original);
			}
		}

		assertEquals(0, exit);
		String summary = out.toString(StandardCharsets.UTF_8);
		assertEquals(true, summary.contains("example.glb"), summary);
		// The hub counts, not the glTF document counts: the import has to reach the scene model.
		assertEquals(true, summary.contains("vertices "), summary);
		assertEquals(true, summary.contains("triangles "), summary);
		assertEquals(false, summary.contains("vertices 0"), summary);
	}
}
