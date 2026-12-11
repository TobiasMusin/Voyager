package io.github.tomusin.voyager.viewer;

import java.util.List;

import io.github.tomusin.voyager.core.RendererService;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * Service-provider implementation that contributes the interactive viewer to a build
 * which places this module on the runtime classpath.
 */
public final class ViewerRendererService implements RendererService {

    public ViewerRendererService() {
        // required no-argument constructor for ServiceLoader
    }

    @Override
    public void showScene(List<SceneSession> sessions) {
        JTGeometryViewer.showScene(sessions);
    }
}
