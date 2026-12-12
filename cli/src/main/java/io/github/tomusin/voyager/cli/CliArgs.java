package io.github.tomusin.voyager.cli;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

public record CliArgs(Mode mode, String logLevel, boolean parallel, boolean verbose, String outputFile, Set<String> filePaths, String lod, String normals, int threads, String format, boolean recursive, boolean verbatim) {

	public enum Mode { PARSE, RENDER, EXPORT, IMPORT }

	/** Convenience constructor for callers that don't care about normal handling or thread counts. */
	public CliArgs(Mode mode, String logLevel, boolean parallel, boolean verbose, String outputFile,
			Set<String> filePaths, String lod) {
		this(mode, logLevel, parallel, verbose, outputFile, filePaths, lod, "normalized", 0, null, false, false);
	}

	/** Convenience constructor for callers that don't care about how a JT export is written. */
	public CliArgs(Mode mode, String logLevel, boolean parallel, boolean verbose, String outputFile,
			Set<String> filePaths, String lod, String normals, int threads, String format, boolean recursive) {
		this(mode, logLevel, parallel, verbose, outputFile, filePaths, lod, normals, threads, format, recursive,
				false);
	}
	
	static CliArgs parse(String[] args) {
		
		if (args.length == 0) {
			printUsage();
			System.exit(1);
		}
		
		Mode mode = Mode.PARSE;
		String logLevel = "WARN";
		boolean parallel = false;
		boolean verbose = false;
		String outputFile = null;
		Set<String> filePaths = new LinkedHashSet<>();
		// Level-of-detail selection for --export. Default keeps only the finest
		// non-empty tier of each range LOD (what a viewer shows), matching FerroJT's
		// as-shown export. "all" keeps every tier; a comma-separated list of levels
		// (e.g. "0,1") keeps those tiers.
		String lod = "finest";
		// How to treat the magnitude of authored vertex normals on export. "normalized"
		// (default) rescales them to unit length, which the glTF 2.0 spec requires;
		// "raw" writes them exactly as the JT file stores them.
		String normals = "normalized";
		// Worker threads for --parallel. 0 means half the available processors. One pool of this many
		// threads does all the decode work for the whole run, and the same count bounds how many
		// files are in flight at once.
		int threads = 0;
		// glTF container for --export. null means "decide from the output file's extension", which
		// falls back to the binary container. "glb" writes one JSON chunk plus a BIN chunk of raw
		// vertex bytes; "gltf" writes JSON with the vertex data base64-embedded in a data URI.
		String format = null;
		// A directory argument only yields the readable files directly inside it unless --recursive is
		// given. Read both flags in a pre-scan so they work no matter where they appear relative to
		// the directory they are meant to affect: --recursive decides how deep to look, and the mode
		// decides whether a directory holds .jt files or .glb/.gltf files.
		boolean recursive = false;
		// How a .jt export is written. By default the writer rebuilds the logical scene graph from the
		// scene Voyager holds, so anything changed in this run reaches the file. --verbatim keeps the
		// older behaviour of reproducing every source byte, which is faster but ignores any edits.
		boolean verbatim = false;
		Mode requestedMode = null;
		for (String arg : args) {
			if (arg.equalsIgnoreCase("--recursive")) recursive = true;
			if (arg.equalsIgnoreCase("--verbatim")) verbatim = true;
			switch (arg.toLowerCase()) {
				case "--parse", "-p" -> requestedMode = Mode.PARSE;
				case "--render", "-r" -> requestedMode = Mode.RENDER;
				case "--export", "-e" -> requestedMode = Mode.EXPORT;
				case "--import" -> requestedMode = Mode.IMPORT;
				default -> { }
			}
		}
		if (requestedMode != null) mode = requestedMode;
		// Extensions a directory argument offers, and a bare argument has to carry to be accepted.
		// PARSE reports the JT table of contents, so it stays JT-only, and IMPORT was added to read
		// glTF, so it stays glTF-only. RENDER and EXPORT work on the scene graph, which both readers
		// fill, so they accept either container.
		String[] inputExtensions = switch (mode) {
			case IMPORT -> new String[] { ".glb", ".gltf" };
			case PARSE -> new String[] { ".jt" };
			default -> new String[] { ".jt", ".glb", ".gltf" };
		};

		for (int i = 0; i < args.length; i++) {
			String flag = args[i].toLowerCase();
			switch (flag) {
				case "--help", "-h" -> { printUsage(); System.exit(0); }
				case "--render", "-r" -> mode = Mode.RENDER;
				case "--export", "-e" -> mode = Mode.EXPORT;
				case "--parse", "-p" -> mode = Mode.PARSE;
				case "--import" -> mode = Mode.IMPORT;
				case "--parallel" -> parallel = true;
				case "--recursive" -> { /* picked up by the pre-scan above */ }
				case "--verbatim" -> { /* picked up by the pre-scan above */ }
				case "--threads" -> {
					if (i + 1 < args.length) {
						try {
							threads = Integer.parseInt(args[++i]);
						} catch (NumberFormatException ex) {
							System.err.println("--threads requires a whole number (e.g. 8), got: " + args[i]);
							System.exit(1);
						}
					} else {
						System.err.println("--threads requires a value (e.g. 8, or 0 for all processors)");
						System.exit(1);
					}
				}
				case "--verbose", "-v" -> { logLevel = "INFO"; verbose = true; }
				case "--lod" -> {
					if (i + 1 < args.length) lod = args[++i].toLowerCase();
					else { System.err.println("--lod requires a value (finest, all, or levels like 0,1)"); System.exit(1); }
				}
				case "--normals" -> {
					if (i + 1 < args.length) normals = args[++i].toLowerCase();
					else { System.err.println("--normals requires a value (normalized or raw)"); System.exit(1); }
				}
				case "--format" -> {
					if (i + 1 < args.length) format = args[++i].toLowerCase();
					else { System.err.println("--format requires a value (glb or gltf)"); System.exit(1); }
				}
				case "--log-level" -> {
					if (i + 1 < args.length) { logLevel = args[++i].toUpperCase(); verbose = !"WARN".equals(logLevel) && !"ERROR".equals(logLevel); }
					else { System.err.println("--log-level requires a level (e.g., INFO, DEBUG, WARN)"); System.exit(1); }
				}
				case "--output", "-o" -> {
					if (i + 1 < args.length) outputFile = args[++i];
					else { System.err.println("--output requires a file path"); System.exit(1); }
				}
				default -> {
					if (args[i].startsWith("-")) {
						System.err.println("Unknown option: " + args[i]);
						printUsage();
						System.exit(1);
					}
					Path path = Path.of(args[i]);
					if (Files.isDirectory(path)) {
						if (recursive) {
							try (var walk = Files.walk(path)) {
								walk.filter(Files::isRegularFile)
									.filter(p -> hasExtension(p.toString(), inputExtensions))
									.sorted()
									.forEach(p -> filePaths.add(p.toAbsolutePath().toString()));
							} catch (IOException ex) {
								System.err.println("Error reading directory: " + path + " (" + ex.getMessage() + ")");
							}
						} else {
							for (String extension : inputExtensions) {
								try (DirectoryStream<Path> stream = Files.newDirectoryStream(path, "*" + extension)) {
									for (Path file : stream) filePaths.add(file.toAbsolutePath().toString());
								} catch (IOException ex) {
									System.err.println("Error reading directory: " + path + " (" + ex.getMessage() + ")");
								}
							}
						}
					} else if (Files.isRegularFile(path) && hasExtension(path.toString(), inputExtensions)) {
						filePaths.add(path.toAbsolutePath().toString());
					} else {
						System.err.println("Skipping: " + args[i] + " (not " + String.join(" or ", described(inputExtensions))
								+ " file or directory)");
					}
				}
			}
		}

		if (filePaths.isEmpty()) {
			System.err.println("No " + String.join(", ", inputExtensions) + " files specified.");
			printUsage();
			System.exit(1);
		}

		if (!lod.equals("all") && !lod.equals("finest") && !lod.matches("\\d+(,\\d+)*")) {
			System.err.println("Invalid --lod value: " + lod + " (use finest, all, or levels like 0,1)");
			System.exit(1);
		}

		if (!normals.equals("normalized") && !normals.equals("unit")
				&& !normals.equals("raw") && !normals.equals("as-stored") && !normals.equals("verbatim")) {
			System.err.println("Invalid --normals value: " + normals + " (use normalized or raw)");
			System.exit(1);
		}

		if (threads < 0) {
			System.err.println("Invalid --threads value: " + threads + " (use 0 for all processors, or a positive count)");
			System.exit(1);
		}

		if (format != null && !format.equals("glb") && !format.equals("gltf") && !format.equals("jt")) {
			System.err.println("Invalid --format value: " + format + " (use glb, gltf or jt)");
			System.exit(1);
		}

		return new CliArgs(mode, logLevel, parallel, verbose, outputFile, filePaths, lod, normals, threads, format,
				recursive, verbatim);
	}

	private static boolean hasExtension(String path, String[] extensions) {
		String lower = path.toLowerCase();
		for (String extension : extensions) {
			if (lower.endsWith(extension)) return true;
		}
		return false;
	}

	/** The extensions this mode reads, as they read in a message. */
	private static String[] described(String[] extensions) {
		String[] described = new String[extensions.length];
		for (int i = 0; i < extensions.length; i++) described[i] = "a " + extensions[i];
		return described;
	}
	
	private static void printUsage() {
		System.out.println("""
			Usage: voyager [options] <file.jt | file.glb | file.gltf | directory> [...]
			          voyager --import [options] <file.glb | file.gltf | directory> [...]

			Modes (default: --parse):
			  -p, --parse           Read .jt files and print their geometry summary
			  -r, --render          Read .jt or .glb/.gltf files and open the 3D viewer
			  -e, --export          Read .jt or .glb/.gltf files and export the geometry to a .glb
			                        or .gltf file, or to a .jt file with --format jt (see --format)
			  --import              Read .glb or .gltf files and print a summary of the scene graph
			                        Voyager built from them. --render, --export and --output work in
			                        this mode too; they simply name the glTF input.

			Options:
			  -h, --help            Show this help message
			  -v, --verbose         Enable INFO-level logging
			  --log-level LEVEL     Set log level (e.g., DEBUG, INFO, WARN, ERROR)
			  -o, --output PATH     Output file or directory for --export (default: derived from input)
			  --lod SPEC            Level of detail for --export: "finest" (default, only the
			                        finest non-empty tier of each range LOD), "all" (every tier),
			                        or comma-separated levels (e.g. "0,1"). Only JT files carry
			                        level-of-detail nodes, so this has nothing to choose for glTF.
			  --normals MODE        Vertex normal magnitude for --export: "normalized" (default,
			                        rescale authored normals to unit length as glTF 2.0 requires)
			                        or "raw" (write them exactly as the source file stores them)
			  --parallel            Read multiple files in parallel
			  --recursive           Also pick up input files in subdirectories of a directory
			                        argument (by default only those directly inside it are used).
			                        A directory offers .jt files for --parse, .glb and .gltf files
			                        for --import, and all three for --render and --export.
			  --threads N           Worker threads used for decoding when combined with --parallel
			                        (0 or omitted = half the available processors). Also bounds how
			                        many files are decoded at once.
			  --format FMT          Export container for --export: "glb" (default, binary container
			                        with raw vertex bytes), "gltf" (JSON container with the vertex
			                        data base64-embedded) or "jt" (write a JT file, see --verbatim).
			                        For glb and gltf, if --format is omitted the output file's
			                        extension decides (.glb or .gltf), falling back to glb. A .jt
			                        output extension selects "jt".
			  --verbatim            Write a .jt file by reproducing every header, table of contents
			                        and segment byte of the source, so the result reads back as the
			                        identical file. Without this flag the logical scene graph is
			                        rebuilt from the scene Voyager holds, which is what carries any
			                        edits made in this run. Only affects .jt output. A .jt export
			                        needs a JT source: a scene imported from glTF has no JT segments
			                        to write, so export it as glb or gltf.
			""");
	}
}
