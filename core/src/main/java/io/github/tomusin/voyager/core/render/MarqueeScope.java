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
    GROUPS,

    /**
     * Only the groups the covered parts sit in: whatever the band touches is answered with the group
     * above it, never with the part itself.
     *
     * <p>The answer for someone who selects in order to work on whole assemblies. It is not the same
     * as {@link #GROUPS}: a group is only reported when it has geometry of its own, so a band drawn
     * over ordinary parts would answer with nothing at all. Instead every covered part names the
     * nearest ancestor that heads geometry below it, which is the assembly the user meant.</p>
     */
    GROUPS_ONLY;

    /**
     * Whether {@code node} is inside this scope: a leaf for {@link #LEAVES}, anything for
     * {@link #GROUPS}, and nothing for {@link #GROUPS_ONLY}, which answers with {@link #groupOf}
     * rather than with what it touched.
     *
     * <p>A leaf here means a part with no part below it that carries geometry, which is what a
     * structure node with a shape of its own fails, and an ordinary end part passes.</p>
     */
    public boolean includes(io.github.tomusin.voyager.core.hub.RenderSceneNode node) {
        return this != GROUPS_ONLY && (this == GROUPS || !hasGeometryBelow(node));
    }

    /**
     * The group {@code node} sits in: itself if it heads geometry below it, otherwise the nearest
     * ancestor that does, or {@code null} when nothing above it does.
     *
     * <p>Asking for the group rather than the part is only useful if the answer is the group a person
     * would name, which is the closest assembly above the part and not the top-level product — so the
     * walk stops at the first ancestor with geometry below it.</p>
     */
    public io.github.tomusin.voyager.core.hub.RenderSceneNode groupOf(
            io.github.tomusin.voyager.core.hub.RenderSceneNode node) {
        for (io.github.tomusin.voyager.core.hub.RenderSceneNode at = node; at != null; at = at.parent()) {
            if (hasGeometryBelow(at)) {
                return at;
            }
        }
        return null;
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
