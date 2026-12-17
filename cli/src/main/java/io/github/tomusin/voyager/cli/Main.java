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
import io.github.tomusin.voyager.core.BoundingBox;
import io.github.tomusin.voyager.core.Diagnostic;
import io.github.tomusin.voyager.core.GltfFile;
import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtParseException;
import io.github.tomusin.voyager.core.JtSceneWriter;
import io.github.tomusin.voyager.core.JtWriter;
import io.github.tomusin.voyager.core.JtReadOptions;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.PlmxmlFile;
import io.github.tomusin.voyager.core.RendererService;
import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.hub.SceneSession.SceneNode;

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

		// Both doors lead to the same scene: a .jt file is read by JtFile, a .glb/.gltf file by
		// GltfFile, and each hands back a JtSnapshot. Everything below this point is therefore
		// identical for the two formats, which is what lets an imported model be rendered, edited
		// and written back out without a second code path.
		//
		// One pool for the whole run. Every file's decode phases submit their tasks here, so the
		// per-file barriers share a single queue of work and work-stealing can cross file
		// boundaries. Minting a pool per file and phase cost more than the work it scheduled. A
		// glTF file has no decode phases, so it simply never submits anything.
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
								snapshots.add(openFile(filePath, options));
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
						snapshots.add(openFile(filePath, options));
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
			List<SceneSession> sessions = new ArrayList<>();
			for (JtSnapshot snapshot : snapshots) sessions.add(SceneSession.of(snapshot));

			boolean anyRoot = sessions.stream().anyMatch(session -> !session.roots().isEmpty());
			if (!anyRoot) {
				Logger.warn("No scene graph found.");
				return 1;
			}

			// Collect geometry nodes once
			List<SceneNode> allGeoNodes = new ArrayList<>();
			for (SceneSession session : sessions) allGeoNodes.addAll(session.geometryNodes());

			// Print geometry summary in PARSE mode, or when verbose
			if (cli.mode() == Mode.PARSE || cli.verbose()) {
				for (SceneSession.SceneNode node : allGeoNodes) {
					var view = node.mesh();
					System.out.printf("Node %d (%s): %d vertices%n",
							node.objectId(), node.name(), view != null ? view.vertexCount() : 0);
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
					renderer.get().showScene(sessions);
				}
				case EXPORT -> {
					if (writesJt(cli)) return exportJt(cli, sessions);
					Path outDir = cli.outputFile() != null ? Path.of(cli.outputFile()) : null;
					boolean outIsDir = outDir != null && Files.isDirectory(outDir);
					GltfExporter.NormalMode normalMode = GltfExporter.NormalMode.parse(cli.normals());
					if (outDir != null && !outIsDir && sessions.size() == 1) {
						// -o names the output file itself, so its extension picks the container
						// unless --format says otherwise.
						GltfExporter.Format format = cli.format() != null
								? GltfExporter.Format.parse(cli.format())
								: GltfExporter.Format.fromPath(outDir);
						if (format == null) format = GltfExporter.Format.GLB;
						try {
							GltfExporter.export(sessions.get(0), outDir, cli.lod(), normalMode, format);
						} catch (IOException e) {
							Logger.error(e, "Failed to export glTF: {}", e.getMessage());
							return 1;
						}
					} else {
						GltfExporter.Format format = cli.format() != null
								? GltfExporter.Format.parse(cli.format())
								: GltfExporter.Format.GLB;
						for (SceneSession session : sessions) {
							if (session.roots().isEmpty()) continue;
							Path inputPath = session.snapshot().path();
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
				case IMPORT -> {
					for (SceneSession session : sessions) printSceneSummary(session);
				}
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
	 * Writes each scene back out as a JT file. The output name follows the glTF path: {@code -o} names
	 * the file when exactly one input was read and is a directory otherwise, and with no {@code -o} the
	 * file lands next to its input with a {@code .jt} extension.
	 *
	 * <p>By default the logical scene graph is rebuilt from the scene Voyager holds, so edits made in
	 * this run reach the file. {@code --verbatim} reproduces the source segments byte for byte instead,
	 * which is faster but ignores any edits.
	 */
	private static int exportJt(CliArgs cli, List<SceneSession> sessions) {
		Path outPath = cli.outputFile() != null ? Path.of(cli.outputFile()) : null;
		boolean outIsDir = outPath != null && Files.isDirectory(outPath);
		if (outPath != null && !outIsDir && sessions.size() > 1) {
			Logger.error("--output naming a single .jt file needs exactly one input file, got {}", sessions.size());
			return 1;
		}
		int failed = 0;
		for (SceneSession session : sessions) {
			JtSnapshot snapshot = session.snapshot();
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
			if (!snapshot.isJtBacked()) {
				// There are no source segments to reproduce, so the file is authored from the scene:
				// header, table of contents, and a logical scene graph whose elements are all new.
				if (cli.verbatim()) {
					Logger.error("Cannot write {} verbatim: {} was imported, not read as a JT file, "
							+ "so there are no source segments to reproduce. Drop --verbatim.", target, input);
					failed++;
					continue;
				}
				try {
					JtSceneWriter.Result written = JtSceneWriter.writeSnapshot(session, target);
					for (String refusal : written.skipped()) {
						Logger.warn("Left out of {}: {}", target, refusal);
					}
					if (!written.complete()) {
						Logger.warn("Wrote {} of the {} shapes in {}: {}", written.shapes(),
								written.shapes() + written.skipped().size(), target, input);
					}
					Logger.info("Wrote: {}", target);
				} catch (IOException e) {
					Logger.error(e, "Failed to write {}: {}", target, e.getMessage());
					failed++;
				}
				continue;
			}
			try {
				if (cli.verbatim()) {
					JtWriter.write(snapshot, target);
				} else {
					JtWriter.writeHub(session, target);
				}
				Logger.info("Wrote: {}", target);
			} catch (JtParseException e) {
				Logger.error(e, "Failed to write {}: {}", target, e.getMessage());
				failed++;
			}
		}
		return failed == 0 ? 0 : 1;
	}

	/**
	 * Picks the reader by extension. All of them return the same snapshot type, so nothing
	 * downstream has to know which door a scene came through.
	 */
	private static JtSnapshot openFile(String filePath, JtReadOptions options) throws IOException {
		return GltfFile.isGltf(filePath)
				? GltfFile.open(Path.of(filePath), options)
				: PlmxmlFile.isPlmxml(filePath)
						? PlmxmlFile.open(Path.of(filePath), options)
						: JtFile.open(Path.of(filePath), options);
	}

	/**
	 * Prints the scene as the hub sees it: the same counts a JT file yields, which is the point of
	 * importing into the hub rather than into a copy of the glTF document.
	 */
	private static void printSceneSummary(SceneSession session) {
		JtSnapshot snapshot = session.snapshot();
		long vertices = 0;
		long triangles = 0;
		int hidden = 0;
		int transformed = 0;
		BoundingBox box = BoundingBox.EMPTY;
		for (SceneNode node : session.nodes()) {
			if (!node.visible()) hidden++;
			if (!node.worldTransform().isIdentity()) transformed++;
			MeshView view = node.mesh();
			if (view == null || !view.hasPositions()) continue;
			vertices += view.vertexCount();
			triangles += view.triangleCount() / 3;
			if (node.bounds().isValid()) box = box.merge(node.bounds());
		}
		System.out.printf("%s%n", snapshot.path().getFileName());
		System.out.printf("  nodes %d (%d roots, %d hidden)  geometry %d%n",
				snapshot.nodeCount(), session.roots().size(), hidden, snapshot.geometryCount());
		System.out.printf("  vertices %d  triangles %d  transformed %d%n", vertices, triangles, transformed);
		System.out.printf("  bounds %s%n", box.isValid() ? box : "unknown");
		for (Diagnostic diagnostic : snapshot.diagnostics()) {
			if (diagnostic.severity() == Diagnostic.Severity.ERROR) Logger.error("[{}] {}", diagnostic.code(), diagnostic.message());
			else if (diagnostic.severity() == Diagnostic.Severity.WARNING) Logger.warn("[{}] {}", diagnostic.code(), diagnostic.message());
			else Logger.info("[{}] {}", diagnostic.code(), diagnostic.message());
		}
	}
}
