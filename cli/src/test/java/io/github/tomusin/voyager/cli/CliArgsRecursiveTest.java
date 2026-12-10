package io.github.tomusin.voyager.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A directory argument only picks up the .jt files directly inside it unless --recursive is given,
 * because a folder of subfolders is usually a collection of per-assembly directories rather than
 * one flat batch.
 */
public class CliArgsRecursiveTest {

	private static void touch(Path p) throws IOException {
		Files.createDirectories(p.getParent());
		Files.createFile(p);
	}

	@Test
	void directoryArgumentIsNotRecursiveByDefault(@TempDir Path root) throws IOException {
		touch(root.resolve("top.jt"));
		touch(root.resolve("nested/inner.jt"));
		touch(root.resolve("nested/deeper/deepest.jt"));
		touch(root.resolve("notes.txt"));

		Set<String> files = CliArgs.parse(new String[] { "--parse", root.toString() }).filePaths();

		assertEquals(1, files.size());
		assertTrue(files.contains(root.resolve("top.jt").toAbsolutePath().toString()));
	}

	@Test
	void recursiveCollectsEverySubdirectory(@TempDir Path root) throws IOException {
		touch(root.resolve("top.jt"));
		touch(root.resolve("nested/inner.jt"));
		touch(root.resolve("nested/deeper/deepest.jt"));
		touch(root.resolve("notes.txt"));

		Set<String> names = CliArgs.parse(new String[] { "--parse", "--recursive", root.toString() }).filePaths()
			.stream()
			.map(p -> Path.of(p).getFileName().toString())
			.collect(Collectors.toSet());

		assertEquals(Set.of("top.jt", "inner.jt", "deepest.jt"), names);
	}

	@Test
	void recursiveWorksWhenTheFlagComesAfterTheDirectory(@TempDir Path root) throws IOException {
		touch(root.resolve("nested/inner.jt"));

		assertEquals(1, CliArgs.parse(new String[] { "--parse", root.toString(), "--recursive" }).filePaths().size());
	}
}