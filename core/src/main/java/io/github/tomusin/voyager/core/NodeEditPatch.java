package io.github.tomusin.voyager.core;

/**
 * One user edit folded into the form an exporter can write: keyed by the JT object id of the node it
 * applies to, with the transform already composed with whatever the file stored.
 *
 * <p>An {@link io.github.tomusin.voyager.core.hub.SceneSession} keeps edits as a delta on top of the
 * file so they stay reversible. Writing a file has no "on top of" — the delta has to be baked into
 * the node's own transform and the hide into its ignore flag. That folding happens once, here.
 *
 * @param hide          raise the node's ignore flag in addition to whatever the file said
 * @param localTransform the node's local transform as it should be written, or null to leave the
 *                       file's transform element alone
 */
public record NodeEditPatch(boolean hide, Matrix4x4f localTransform) {
}
