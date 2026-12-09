/**
 * The command line front end. Depends only on Core; the renderer is discovered with
 * {@link java.util.ServiceLoader}, so the viewer is an optional runtime dependency.
 */
module io.github.tomusin.voyager.cli {
	requires io.github.tomusin.voyager.core;
	requires org.tinylog.api;

	// The entry point of a launcher / shaded jar.
	exports io.github.tomusin.voyager.cli;
}
