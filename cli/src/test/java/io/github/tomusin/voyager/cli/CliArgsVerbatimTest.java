package io.github.tomusin.voyager.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code --verbatim} only decides how a .jt export is written, so it has to survive parsing wherever
 * it appears in the command line and stay off by default.
 */
class CliArgsVerbatimTest {

	private static void touch(Path p) throws IOException {
		Files.createDirectories(p.getParent());
		Files.createFile(p);
	}

	@Test
	void verbatimIsOffUnlessAskedFor(@TempDir Path root) throws IOException {
		Path file = root.resolve("model.jt");
		touch(file);
		CliArgs cli = CliArgs.parse(new String[] { "--export", file.toString(), "-o",
				root.resolve("out.jt").toString() });
		assertFalse(cli.verbatim());
	}

	@Test
	void verbatimIsReadWhereverItAppears(@TempDir Path root) throws IOException {
		Path file = root.resolve("model.jt");
		touch(file);
		assertTrue(CliArgs.parse(new String[] { "--verbatim", "--export", file.toString() }).verbatim());
		assertTrue(CliArgs.parse(new String[] { "--export", file.toString(), "--verbatim" }).verbatim());
	}

	@Test
	void verbatimDoesNotChangeTheModeOrTheInputs(@TempDir Path root) throws IOException {
		Path file = root.resolve("model.jt");
		touch(file);
		CliArgs cli = CliArgs.parse(new String[] { file.toString(), "--verbatim" });
		assertEquals(CliArgs.Mode.PARSE, cli.mode());
		assertEquals(1, cli.filePaths().size());
	}
}
