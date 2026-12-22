package io.github.tomusin.voyager.core.render;

/**
 * How far up the structure a rubber-band selection reaches.
 *
 * <p>A band answers "what did I ring?", and the same picture can be ringed at two different depths.
 * A part that carries geometry and also heads a group of other parts is both an answer to that
 * question and a way of saying "all of these": choosing it selects its whole subtree, which is what
 * a user who meant the one visible part experiences as the band having selected the entire
 * structure.</p>
 */
public enum MarqueeScope {

    /**
     * Only the deepest parts the band covers: a node is reported when nothing below it carries
     * geometry of its own.
     *
     * <p>This is the default, and the one that matches what the band was drawn around. A band that
     * lands on a group which happens to hold geometry of its own would otherwise light up every part
     * under it, including the ones the band was pointed away from.</p>
     */
    LEAVES,

    /**
     * Any part the band covers, including a group that carries geometry as well as children.
     *
     * <p>The generous answer, for a host whose users think in whole assemblies: ringing a group
     * selects the group, and the scene highlights its subtree with it.</p>
     */
    GROUPS;

    /**
     * Whether {@code node} is inside this scope: a leaf for {@link #LEAVES}, anything for
     * {@link #GROUPS}.
     *
     * <p>A leaf here means a part with no part below it that carries geometry, which is what a
     * structure node with a shape of its own fails, and an ordinary end part passes.</p>
     */
    public boolean includes(io.github.tomusin.voyager.core.hub.RenderSceneNode node) {
        return this == GROUPS || !hasGeometryBelow(node);
    }

    private static boolean hasGeometryBelow(io.github.tomusin.voyager.core.hub.RenderSceneNode node) {
        for (io.github.tomusin.voyager.core.hub.RenderSceneNode child : node.children()) {
            if (child.hasGeometry() || hasGeometryBelow(child)) {
                return true;
            }
        }
        return false;
    }
}
