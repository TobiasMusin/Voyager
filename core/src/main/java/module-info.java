/**
 * Voyager Core: JT parsing, the immutable snapshot API and export.
 *
 * <p>Deliberately free of any rendering dependency. The entry points intended for
 * general use are {@code core} (the snapshot API), {@code core.hub} (the editable scene
 * session every exporter and renderer reads through), {@code core.geometry} (the decoded
 * tessellations), {@code core.render} (the seam an application implements to host a renderer),
 * {@code core.render.gizmo} (the move and scale handles that seam draws),
 * {@code core.plmxml} (the structure file read and written without losing anything) and
 * {@code core.export} / {@code core.scene} (glTF in and out).
 * Everything else is an implementation detail of the decoder and stays encapsulated.
 */
module io.github.tomusin.voyager.core {
    exports io.github.tomusin.voyager.core;
    exports io.github.tomusin.voyager.core.hub;
    exports io.github.tomusin.voyager.core.render;
    exports io.github.tomusin.voyager.core.render.gizmo;
    exports io.github.tomusin.voyager.core.geometry;
    exports io.github.tomusin.voyager.core.export;
    exports io.github.tomusin.voyager.core.scene;
    exports io.github.tomusin.voyager.core.plmxml;

    requires java.xml;
    requires org.tukaani.xz;
    requires org.tinylog.api;
    requires dsl.json;
}
