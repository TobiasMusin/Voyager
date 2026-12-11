package io.github.tomusin.voyager.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Semaphore;

import org.tinylog.Logger;
import org.tinylog.configuration.Configuration;

import io.github.tomusin.voyager.cli.CliArgs.Mode;
import io.github.tomusin.voyager.core.Diagnostic;
import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtParseException;
import io.github.tomusin.voyager.core.JtWriter;
import io.github.tomusin.voyager.core.JtReadOptions;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.NodeHandle;
import io.github.tomusin.voyager.core.RendererService;
import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.model.TreeNode;
import io.github.tomusin.voyager.core.Diagnostic;
import io.github.tomusin.voyager.core.scene.GltfImporter;
import io.github.tomusin.voyager.core.scene.GltfParseException;
import io.github.tomusin.voyager.core.scene.Mesh;
import io.github.tomusin.voyager.core.scene.SceneGraph;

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

		// Import reads glTF into Voyager's own scene graph, which is a different object model from
		// the JT snapshot tree below: no JT segments are parsed, no decode pool is needed, and the
		// geometry stays off heap in the graph's arena. Keep it separate so the JT path stays as it is.
		if (cli.mode() == Mode.IMPORT) return runImport(cli);

		// One pool for the whole run. Every file's decode phases submit their tasks here, so the
		// per-file barriers share a single queue of work and work-stealing can cross file
		// boundaries. Minting a pool per file and phase cost more than the work it scheduled.
		ForkJoinPool pool = null;
		final JtReadOptions options;
		List<JtSnapshot> snapshots = Collections.synchronizedList(new ArrayList<>());
		List<Exception> errors = Collections.synchronizedList(new ArrayList<>());

		try {
			if (cli.parallel()) {
				// Same default as Parallel.effectiveWorkers: half the available processors, because
				// the decode phases are CPU-bound and full of short tasks. The utils package is not
				// exported, so the CLI sizes the pool itself.
				int workers = cli.threads() > 0
						? cli.threads()
						: Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
				pool = new ForkJoinPool(workers);
				options = JtReadOptions.defaults().withPool(pool).withParallelism(workers).withLod(cli.lod());
				// Files still get a virtual thread each, because opening one genuinely blocks on
				// I/O and page faults. The semaphore keeps the number of files in flight near the
				// pool size, so their barriers do not pile up behind one another.
				Semaphore permits = new Semaphore(workers);
				List<Thread> threads = new ArrayList<>();
				for (String filePath : cli.filePaths()) {
					Thread t = Thread.ofVirtual().start(() -> {
						try {
							permits.acquire();
							try {
								Logger.info("Reading: {}", filePath);
								snapshots.add(JtFile.open(Path.of(filePath), options));
							} finally {
								permits.release();
							}
						} catch (InterruptedException e) {
							Thread.currentThread().interrupt();
							errors.add(e);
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
				options = JtReadOptions.defaults().withLod(cli.lod());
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
		} finally {
			// The pool is only needed while reading; the reader never closes the pool it was
			// handed, so the run that created it does, as soon as the last file is decoded.
			if (pool != null) pool.close();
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
					if (writesJt(cli)) return exportJt(cli, snapshots);
					Path outDir = cli.outputFile() != null ? Path.of(cli.outputFile()) : null;
					boolean outIsDir = outDir != null && Files.isDirectory(outDir);
					GltfExporter.NormalMode normalMode = GltfExporter.NormalMode.parse(cli.normals());
					if (outDir != null && !outIsDir && snapshots.size() == 1) {
						// -o names the output file itself, so its extension picks the container
						// unless --format says otherwise.
						GltfExporter.Format format = cli.format() != null
								? GltfExporter.Format.parse(cli.format())
								: GltfExporter.Format.fromPath(outDir);
						if (format == null) format = GltfExporter.Format.GLB;
						try {
							GltfExporter.export(SceneSession.of(snapshots.get(0)), outDir, cli.lod(), normalMode, format);
						} catch (IOException e) {
							Logger.error(e, "Failed to export glTF: {}", e.getMessage());
							return 1;
						}
					} else {
						GltfExporter.Format format = cli.format() != null
								? GltfExporter.Format.parse(cli.format())
								: GltfExporter.Format.GLB;
						for (JtSnapshot snapshot : snapshots) {
							SceneSession session = SceneSession.of(snapshot);
							if (session.roots().isEmpty()) continue;
							Path inputPath = snapshot.path();
							String baseName = inputPath.getFileName().toString().replaceFirst("\\.[^.]+$", "");
							Path parent = outDir != null ? outDir : inputPath.getParent();
							Path gltfPath = parent.resolve(baseName + format.extension());
							try {
								GltfExporter.export(session, gltfPath, cli.lod(), normalMode, format);
							} catch (IOException e) {
								Logger.error(e, "Failed to export {}", gltfPath);
								return 1;
							}
						}
					}
				}
				case PARSE -> { /* already printed summary above */ }
				case IMPORT -> { /* handled before the JT read, so it never reaches here */ }
			}
			return errors.isEmpty() ? 0 : 1;
		} finally {
			// The snapshots own the decoded geometry and the arenas backing it.
			for (JtSnapshot snapshot : snapshots) snapshot.close();
			// The reader never closes the pool it was handed; the run that created it does.
			if (pool != null) pool.close();
		}
	}

	/**
	 * Whether this run should write JT files instead of glTF. Only {@code --export} writes anything, and
	 * either {@code --format jt} or a {@code .jt} output file asks for it.
	 */
	private static boolean writesJt(CliArgs cli) {
		if (cli.format() != null) return cli.format().equals("jt");
		return cli.outputFile() != null && cli.outputFile().toLowerCase().endsWith(".jt");
	}

	/**
	 * Writes each snapshot back out as a JT file. The output name follows the glTF path: {@code -o} names
	 * the file when exactly one input was read and is a directory otherwise, and with no {@code -o} the
	 * file lands next to its input with a {@code .jt} extension.
	 */
	private static int exportJt(CliArgs cli, List<JtSnapshot> snapshots) {
		Path outPath = cli.outputFile() != null ? Path.of(cli.outputFile()) : null;
		boolean outIsDir = outPath != null && Files.isDirectory(outPath);
		if (outPath != null && !outIsDir && snapshots.size() > 1) {
			Logger.error("--output naming a single .jt file needs exactly one input file, got {}", snapshots.size());
			return 1;
		}
		int failed = 0;
		for (JtSnapshot snapshot : snapshots) {
			Path input = snapshot.path();
			Path target;
			if (outPath != null && !outIsDir) {
				target = outPath;
			} else {
				// Without -o the file lands next to its input. The name has to differ from the input,
				// which already ends in .jt, so the copy is marked as Voyager's.
				String baseName = input.getFileName().toString().replaceFirst("\\.[^.]+$", "");
				Path parent = outPath != null ? outPath : input.getParent();
				target = parent.resolve(outPath != null ? baseName + ".jt" : baseName + "-voyager.jt");
			}
			if (target.toAbsolutePath().normalize().equals(input.toAbsolutePath().normalize())) {
				Logger.error("Refusing to write {} over the file it was read from", target);
				failed++;
				continue;
			}
			try {
				JtWriter.write(snapshot, target);
				Logger.info("Wrote: {}", target);
			} catch (JtParseException e) {
				Logger.error(e, "Failed to write {}: {}", target, e.getMessage());
				failed++;
			}
		}
		return failed == 0 ? 0 : 1;
	}

	/**
	 * Reads each glTF argument into a {@link SceneGraph} and prints what was found. The graph owns
	 * the arena its geometry lives in, so it is closed as soon as the summary is written.
	 */
	private static int runImport(CliArgs cli) {
		GltfImporter importer = new GltfImporter();
		int failed = 0;
		for (String path : cli.filePaths()) {
			Path file = Path.of(path);
			try (SceneGraph graph = importer.importFile(file)) {
				printSceneSummary(file, graph);
			} catch (GltfParseException ex) {
				Logger.error(ex, "Failed to read {}: {}", file, ex.getMessage());
				failed++;
			}
		}
		if (failed > 0) Logger.warn("{} file(s) failed to read", failed);
		return failed == 0 ? 0 : 1;
	}

	private static void printSceneSummary(Path file, SceneGraph graph) {
		long vertices = 0;
		int primitives = 0;
		for (Mesh mesh : graph.meshes()) {
			primitives += mesh.primitives().size();
			vertices += mesh.vertexCount();
		}
		String generator = graph.assetGenerator();
		System.out.printf("%s  glTF %s%s%n", file.getFileName(),
				graph.assetVersion() == null ? "?" : graph.assetVersion(),
				generator == null ? "" : " (" + generator + ")");
		System.out.printf("  buffers %d (%d bytes)  bufferViews %d  accessors %d%n",
				graph.buffers().size(), graph.totalBufferBytes(), graph.views().size(), graph.accessors().size());
		System.out.printf("  materials %d  meshes %d (%d primitives)  nodes %d (%d roots)%n",
				graph.materials().size(), graph.meshes().size(), primitives,
				graph.nodes().size(), graph.rootNodes().size());
		System.out.printf("  vertices %d%n", vertices);
		for (Diagnostic diagnostic : graph.diagnostics()) {
			if (diagnostic.severity() == Diagnostic.Severity.ERROR) Logger.error("[{}] {}", diagnostic.code(), diagnostic.message());
			else if (diagnostic.severity() == Diagnostic.Severity.WARNING) Logger.warn("[{}] {}", diagnostic.code(), diagnostic.message());
			else Logger.info("[{}] {}", diagnostic.code(), diagnostic.message());
		}
	}

	/**
	 * The scene-graph roots of a snapshot as legacy nodes. Only the viewer still walks
	 * {@link TreeNode}; the exporters read through {@link SceneSession}. These nodes must
	 * not outlive the snapshot.
	 */
	private static List<TreeNode> legacyRoots(JtSnapshot snapshot) {
		List<TreeNode> roots = new ArrayList<>();
		for (NodeHandle root : snapshot.roots()) roots.add(root.legacyNode());
		return roots;
	}
}
