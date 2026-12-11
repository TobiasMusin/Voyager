package io.github.tomusin.voyager.core;

import java.util.List;

import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * Optional rendering capability that a renderer module contributes at runtime.
 *
 * <p>Core never depends on a renderer: it only declares this contract. The CLI looks
 * providers up with {@link java.util.ServiceLoader}, so a build without a renderer on
 * the classpath simply finds none and reports that rendering is unavailable. A missing
 * provider is never an error, and no warning is emitted.
 */
public interface RendererService {

    /** Opens an interactive window showing the scenes of the given sessions. */
    void showScene(List<SceneSession> sessions);
}
