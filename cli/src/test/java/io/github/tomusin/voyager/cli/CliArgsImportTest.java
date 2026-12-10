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
 * --import reads glTF instead of JT, so a directory argument has to offer a different set of
 * extensions. The mode is decided in a pre-scan precisely so the flag still counts when it appears
 * after the directory it is meant to affect.
 */
public class CliArgsImportTest {

	private static void touch(Path p) throws IOException {
		Files.createDirectories(p.getParent());
		Files.createFile(p);
	}

	@Test
	void importModeAcceptsBothContainers(@TempDir Path root) throws IOException {
		touch(root.resolve("model.glb"));
		touch(root.resolve("model.gltf"));
		touch(root.resolve("model.jt"));

		CliArgs cli = CliArgs.parse(new String[] { "--import", root.toString() });

		assertEquals(CliArgs.Mode.IMPORT, cli.mode());
		Set<String> names = cli.filePaths().stream()
			.map(p -> Path.of(p).getFileName().toString())
			.collect(Collectors.toSet());
		assertEquals(Set.of("model.glb", "model.gltf"), names);
	}

	@Test
	void importModeWorksWhenTheFlagComesAfterTheDirectory(@TempDir Path root) throws IOException {
		touch(root.resolve("nested/inner.glb"));

		CliArgs cli = CliArgs.parse(new String[] { root.toString(), "--import", "--recursive" });

		assertEquals(CliArgs.Mode.IMPORT, cli.mode());
		assertEquals(1, cli.filePaths().size());
		assertTrue(cli.recursive());
	}

	@Test
	void jtModesStillIgnoreGltfFiles(@TempDir Path root) throws IOException {
		touch(root.resolve("model.glb"));
		touch(root.resolve("model.jt"));

		Set<String> names = CliArgs.parse(new String[] { "--parse", root.toString() }).filePaths().stream()
			.map(p -> Path.of(p).getFileName().toString())
			.collect(Collectors.toSet());

		assertEquals(Set.of("model.jt"), names);
	}
}
