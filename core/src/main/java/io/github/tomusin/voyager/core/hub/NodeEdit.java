package io.github.tomusin.voyager.core.hub;

import io.github.tomusin.voyager.core.Matrix4x4f;

/**
 * What the editor has changed about one node.
 *
 * @param hidden    whether the node is hidden on top of the file's own ignore flag
 * @param transform the editor's delta, applied on top of the file's world transform, or
 *                  {@code null} when the node keeps the transform the file gives it
 * @param tags      editor-side annotations, or {@code null} when there are none
 */
record NodeEdit(boolean hidden, Matrix4x4f transform, String[] tags) {
}
