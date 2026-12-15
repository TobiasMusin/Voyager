package io.github.tomusin.voyager.core.hub;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

import io.github.tomusin.voyager.core.JtSceneWriter;
import io.github.tomusin.voyager.core.JtWriter;
import io.github.tomusin.voyager.core.export.GltfExporter;

/**
 * Reads and writes a {@link SceneSession} as a file, without any UI in the way.
 *
 * <p>Every viewer decides for itself where a file goes — Swing, SWT and an RCP application each have
 * their own notion of a dialog — but none of them should have to re-decide <i>how</i> a scene is
 * written once a path is known. The format follows the extension, and a save is aimed away from the
 * file that is open so that editing never destroys its source.
 */
public final class SceneFiles {

    private SceneFiles() {
    }

    /**
     * Writes the session to {@code target}, choosing the format from the extension: a {@code .jt} name
     * goes out as a JT, anything else as glTF. A scene read as a JT has source segments to rebuild
     * from; an imported one has none, so its file is authored from scratch.
     */
    public static void write(SceneSession session, Path target) throws IOException {
        if (!isJt(target)) {
            GltfExporter.export(session, target);
        } else if (session.snapshot().isJtBacked()) {
            JtWriter.writeHub(session, target);
        } else {
            JtSceneWriter.writeSnapshot(session, target);
        }
    }

    /**
     * Where a save would go by default: next to the source file with an {@code -edited} suffix, so a
     * save never overwrites the file that is open. A glTF import is offered as glTF, since that is
     * the format it arrived in.
     *
     * @return the suggested path, or null when the session came from nowhere and has no source
     */
    public static Path suggestedTarget(SceneSession session) {
        Path source = session.snapshot().path();
        if (source == null) {
            return null;
        }
        String name = source.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String base = dot < 0 ? name : name.substring(0, dot);
        String extension = session.snapshot().isJtBacked() ? (dot < 0 ? ".jt" : name.substring(dot)) : ".glb";
        Path parent = source.toAbsolutePath().getParent();
        return parent == null ? Path.of(base + "-edited" + extension) : parent.resolve(base + "-edited" + extension);
    }

    /** Whether {@code target} names a JT by its extension. */
    public static boolean isJt(Path target) {
        String name = target.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".jt");
    }
}
