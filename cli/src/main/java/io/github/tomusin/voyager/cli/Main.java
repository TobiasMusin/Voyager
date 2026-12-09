package io.github.tomusin.voyager.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;

import org.tinylog.Logger;
import org.tinylog.configuration.Configuration;

import io.github.tomusin.voyager.cli.CliArgs.Mode;
import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtReadOptions;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.NodeHandle;
import io.github.tomusin.voyager.core.RendererService;
import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.model.TreeNode;

public class Main {

	public static void main(String[] args) {

		CliArgs cli = CliArgs.parse(args);

		// Configure logging early so subsequent messages use Logger
		Configuration.set("level", cli.logLevel());

		if (cli.outputFile() != null) {
			Path outPath = Path.of(cli.outputFile());
			boolean treatAsDir = cli.filePaths().size() > 1 || cli.outputFile().endsWith("/") || cli.outputFile().endsWith("\\") || Files.isDirectory(outPath);
			if (treatAsDir && !Files.isDirectory(outPath)) {
				Path parent = outPath.getParent();
				if (parent != null && Files.isDirectory(parent)) {
					try { Files.createDirectory(outPath); }
					catch (IOException e) { Logger.error("Failed to create output directory: {}", e.getMessage()); System.exit(1); }
				} else {
					Logger.error("--output parent directory does not exist: {}", outPath);
					System.exit(1);
				}
			}
		}

		System.exit(run(cli));
	}

	public static int run(CliArgs cli) {
		// When running as a native image, set LWJGL library path to the directory
		// containing the executable so it can find the shipped DLLs.
		if (System.getProperty("org.graalvm.nativeimage.imagecode") != null
				&& System.getProperty("org.lwjgl.librarypath") == null) {
			try {
				Path exeDir = Path.of(ProcessHandle.current().info().command().orElse(".")).getParent();
				if (exeDir != null) {
					System.setProperty("org.lwjgl.librarypath", exeDir.toAbsolutePath().toString());
				}
			} catch (Exception ignored) { /* best-effort */ }
		}

		final JtReadOptions options = JtReadOptions.defaults();
		List<JtSnapshot> snapshots = Collections.synchronizedList(new ArrayList<>());
		List<Exception> errors = Collections.synchronizedList(new ArrayList<>());

		if (cli.parallel()) {
			List<Thread> threads = new ArrayList<>();
			for (String filePath : cli.filePaths()) {
				Thread t = Thread.ofVirtual().start(() -> {
					try {
						Logger.info("Reading: {}", filePath);
						snapshots.add(JtFile.open(Path.of(filePath), options));
					} catch (Exception e) {
						Logger.error(e, "Failed to read: {}", filePath);
						errors.add(e);
					}
				});
				threads.add(t);
			}
			for (Thread t : threads) {
				try { t.join(); } catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
		} else {
			for (String filePath : cli.filePaths()) {
				Logger.info("Reading: {}", filePath);
				try {
					snapshots.add(JtFile.open(Path.of(filePath), options));
				} catch (Exception e) {
					Logger.error(e, "Failed to read: {}", filePath);
					errors.add(e);
				}
			}
		}

		if (!errors.isEmpty())
			Logger.warn("{} file(s) failed to read", errors.size());

		try {
			List<TreeNode> allRoots = new ArrayList<>();
			for (JtSnapshot snapshot : snapshots) allRoots.addAll(legacyRoots(snapshot));

			if (allRoots.isEmpty()) {
				Logger.warn("No scene graph found.");
				return 1;
			}

			// Collect geometry nodes once
			List<TreeNode> allGeoNodes = new ArrayList<>();
			for (TreeNode root : allRoots) allGeoNodes.addAll(root.findNodesWithGeometry());

			// Print geometry summary in PARSE mode, or when verbose
			if (cli.mode() == Mode.PARSE || cli.verbose()) {
				for (TreeNode node : allGeoNodes) {
					var view = node.mesh();
					System.out.printf("Node %d (%s): %d vertices%n",
							node.objectID, node.nodeName, view != null ? view.vertexCount() : 0);
				}
			}

			switch (cli.mode()) {
				case RENDER -> {
					if (allGeoNodes.isEmpty()) {
						Logger.warn("No renderable geometry found.");
						return 1;
					}
					Optional<RendererService> renderer = ServiceLoader.load(RendererService.class).findFirst();
					if (renderer.isEmpty()) {
						Logger.error("No renderer on the classpath/module path. Run the viewer module, or use --export.");
						return 1;
					}
					renderer.get().showScene(allRoots);
				}
				case EXPORT -> {
					Path outDir = cli.outputFile() != null ? Path.of(cli.outputFile()) : null;
					boolean outIsDir = outDir != null && Files.isDirectory(outDir);
					if (outDir != null && !outIsDir && snapshots.size() == 1) {
						try {
							GltfExporter.export(legacyRoots(snapshots.get(0)), outDir, cli.lod(),
									GltfExporter.NormalMode.parse(cli.normals()));
						} catch (IOException e) {
							Logger.error(e, "Failed to export glTF: {}", e.getMessage());
							return 1;
						}
					} else {
						for (JtSnapshot snapshot : snapshots) {
							List<TreeNode> roots = legacyRoots(snapshot);
							if (roots.isEmpty()) continue;
							Path inputPath = snapshot.path();
							String baseName = inputPath.getFileName().toString().replaceFirst("\\.[^.]+$", "");
							Path parent = outDir != null ? outDir : inputPath.getParent();
							Path gltfPath = parent.resolve(baseName + ".gltf");
							try {
								GltfExporter.export(roots, gltfPath, cli.lod(), GltfExporter.NormalMode.parse(cli.normals()));
							} catch (IOException e) {
								Logger.error(e, "Failed to export {}", gltfPath);
								return 1;
							}
						}
					}
				}
				case PARSE -> { /* already printed summary above */ }
			}
			return errors.isEmpty() ? 0 : 1;
		} finally {
			// The snapshots own the decoded geometry and the arenas backing it.
			for (JtSnapshot snapshot : snapshots) snapshot.close();
		}
	}

	/**
	 * The scene-graph roots of a snapshot as legacy nodes. The viewer and the glTF writer
	 * still walk {@link TreeNode}, so they are handed the nodes the snapshot was built from;
	 * they must not outlive the snapshot.
	 */
	private static List<TreeNode> legacyRoots(JtSnapshot snapshot) {
		List<TreeNode> roots = new ArrayList<>();
		for (NodeHandle root : snapshot.roots()) roots.add(root.legacyNode());
		return roots;
	}
}
