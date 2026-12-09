package io.github.tomusin.voyager.cli;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

public record CliArgs(Mode mode, String logLevel, boolean parallel, boolean verbose, String outputFile, Set<String> filePaths, String lod, String normals) {

	public enum Mode { PARSE, RENDER, EXPORT }

	/** Convenience constructor for callers that don't care about normal handling. */
	public CliArgs(Mode mode, String logLevel, boolean parallel, boolean verbose, String outputFile,
			Set<String> filePaths, String lod) {
		this(mode, logLevel, parallel, verbose, outputFile, filePaths, lod, "normalized");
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

		for (int i = 0; i < args.length; i++) {
			String flag = args[i].toLowerCase();
			switch (flag) {
				case "--help", "-h" -> { printUsage(); System.exit(0); }
				case "--render", "-r" -> mode = Mode.RENDER;
				case "--export", "-e" -> mode = Mode.EXPORT;
				case "--parse", "-p" -> mode = Mode.PARSE;
				case "--parallel" -> parallel = true;
				case "--verbose", "-v" -> { logLevel = "INFO"; verbose = true; }
				case "--lod" -> {
					if (i + 1 < args.length) lod = args[++i].toLowerCase();
					else { System.err.println("--lod requires a value (finest, all, or levels like 0,1)"); System.exit(1); }
				}
				case "--normals" -> {
					if (i + 1 < args.length) normals = args[++i].toLowerCase();
					else { System.err.println("--normals requires a value (normalized or raw)"); System.exit(1); }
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
						try (DirectoryStream<Path> stream = Files.newDirectoryStream(path, "*.jt")) {
							for (Path file : stream) filePaths.add(file.toAbsolutePath().toString());
						} catch (IOException ex) {
							System.err.println("Error reading directory: " + path + " (" + ex.getMessage() + ")");
						}
					} else if (Files.isRegularFile(path) && path.toString().toLowerCase().endsWith(".jt")) {
						filePaths.add(path.toAbsolutePath().toString());
					} else {
						System.err.println("Skipping: " + args[i] + " (not a .jt file or directory)");
					}
				}
			}
		}

		if (filePaths.isEmpty()) {
			System.err.println("No .jt files specified.");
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

		return new CliArgs(mode, logLevel, parallel, verbose, outputFile, filePaths, lod, normals);
	}
	
	private static void printUsage() {
		System.out.println("""
			Usage: voyager [options] <file.jt | directory> [...]

			Modes (default: --parse):
			  -p, --parse           Parse and print geometry summary only
			  -r, --render          Parse and open 3D viewer
			  -e, --export          Parse and export to glTF file

			Options:
			  -h, --help            Show this help message
			  -v, --verbose         Enable INFO-level logging
			  --log-level LEVEL     Set log level (e.g., DEBUG, INFO, WARN, ERROR)
			  -o, --output PATH     Output file or directory for --export (default: derived from input)
			  --lod SPEC            Level of detail for --export: "finest" (default, only the
			                        finest non-empty tier of each range LOD), "all" (every tier),
			                        or comma-separated levels (e.g. "0,1")
			  --normals MODE        Vertex normal magnitude for --export: "normalized" (default,
			                        rescale authored normals to unit length as glTF 2.0 requires)
			                        or "raw" (write them exactly as the JT file stores them)
			  --parallel            Read multiple files in parallel
			""");
	}
}
