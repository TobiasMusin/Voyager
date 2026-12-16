package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;

/**
 * The pixel buffer an offscreen host reads into. No GL here: everything about a frame's layout can be
 * checked with a hand-filled buffer, which is worth doing because a wrong row order or a wrong channel
 * order is invisible until someone opens a PNG.
 */
class RenderFrameTest {

    @Test
    void flippingTurnsTheBufferOverExactlyOnce() {
        try (RenderFrame frame = new RenderFrame(1, 3)) {
            // Three rows of one pixel each, with a recognisable byte per channel.
            byte[] rows = {
                    10, 11, 12, 13, // row 0
                    20, 21, 22, 23, // row 1
                    30, 31, 32, 33, // row 2
            };
            frame.pixels().put(rows);
            frame.flipRows();

            byte[] expected = {
                    30, 31, 32, 33,
                    20, 21, 22, 23,
                    10, 11, 12, 13,
            };
            byte[] actual = new byte[rows.length];
            frame.pixels().get(actual);
            assertArrayEquals(expected, actual);
        }
    }

    /**
     * A flip must not depend on where the previous reader left the buffer's position, and flipping
     * twice must be the identity - which is what makes it safe to call after every read-back.
     */
    @Test
    void flippingTwiceIsTheIdentityHoweverTheBufferWasLastRead() {
        try (RenderFrame frame = new RenderFrame(4, 5)) {
            byte[] original = new byte[4 * 5 * 4];
            for (int i = 0; i < original.length; i++) {
                original[i] = (byte) i;
            }
            frame.pixels().put(original);

            frame.pixels().position(7); // a reader that left the position somewhere odd
            frame.flipRows();
            frame.flipRows();

            byte[] actual = new byte[original.length];
            frame.pixels().get(actual);
            assertArrayEquals(original, actual);
        }
    }

    @Test
    void aSingleRowFrameFlipsToDoNothing() {
        try (RenderFrame frame = new RenderFrame(3, 1)) {
            byte[] rows = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
            frame.pixels().put(rows);
            frame.flipRows();
            byte[] actual = new byte[rows.length];
            frame.pixels().get(actual);
            assertArrayEquals(rows, actual);
        }
    }

    /**
     * The whole point of the type: a host rendering a run of frames must not pay for a new buffer each
     * time. Growing reallocates, shrinking does not, and the same size does not.
     */
    @Test
    void theBufferIsReusedUntilItHasToGrow() {
        try (RenderFrame frame = new RenderFrame(64, 64)) {
            ByteBuffer first = frame.pixels();
            frame.requireSize(64, 64);
            assertEquals(first, frame.pixels(), "the same size reallocated the buffer");

            frame.requireSize(32, 32);
            assertEquals(first, frame.pixels(), "shrinking reallocated the buffer");
            assertEquals(32, frame.width());
            assertEquals(32, frame.height());

            frame.requireSize(64, 32);
            assertEquals(first, frame.pixels(), "a size that still fits reallocated the buffer");

            frame.requireSize(128, 128);
            assertTrue(frame.pixels().capacity() >= 128 * 128 * 4);
            assertEquals(128, frame.width());
            assertEquals(128, frame.height());
        }
    }

    @Test
    void aFrameCanStartWithoutASize() {
        try (RenderFrame frame = new RenderFrame()) {
            assertEquals(0, frame.width());
            frame.requireSize(3, 2);
            assertEquals(3, frame.width());
            assertEquals(2, frame.height());
        }
    }

    @Test
    void aNegativeSizeIsRefused() {
        try (RenderFrame frame = new RenderFrame(2, 2)) {
            assertThrows(IllegalArgumentException.class, () -> frame.requireSize(-1, 2));
            assertThrows(IllegalArgumentException.class, () -> frame.requireSize(2, -1));
        }
    }

    /** RGBA in memory has to land as ARGB in the image; a swap of two channels is easy to get wrong. */
    @Test
    void rgbaBecomesArgb() {
        try (RenderFrame frame = new RenderFrame(1, 2)) {
            frame.pixels().put(new byte[] {
                    (byte) 0x11, (byte) 0x22, (byte) 0x33, (byte) 0x44, // top pixel
                    (byte) 0xEE, (byte) 0xDD, (byte) 0xCC, (byte) 0x00, // bottom, fully transparent
            });
            BufferedImage image = frame.toImage();
            assertEquals(0x44112233, image.getRGB(0, 0));
            assertEquals(0x00EEDDCC, image.getRGB(0, 1));
        }
    }

    /**
     * The packing has to match the byte order in memory - red in the top byte, alpha in the bottom -
     * and a pixel outside the frame has to be refused rather than read out of whatever the buffer
     * happened to hold before.
     */
    @Test
    void aPixelIsReadInByteOrderAndOutsideTheFrameIsRefused() {
        try (RenderFrame frame = new RenderFrame(2, 2)) {
            frame.pixels().put(new byte[] {
                    (byte) 0x11, (byte) 0x22, (byte) 0x33, (byte) 0x44,
                    (byte) 0x55, (byte) 0x66, (byte) 0x77, (byte) 0x88,
                    (byte) 0x99, (byte) 0xAA, (byte) 0xBB, (byte) 0xCC,
                    (byte) 0xDD, (byte) 0xEE, (byte) 0xFF, (byte) 0x00,
            });
            assertEquals(0x11223344, frame.rgbaAt(0, 0));
            assertEquals(0x99AABBCC, frame.rgbaAt(0, 1));
            assertEquals(0xDDEEFF00, frame.rgbaAt(1, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> frame.rgbaAt(2, 0));
            assertThrows(IndexOutOfBoundsException.class, () -> frame.rgbaAt(0, 2));
            assertThrows(IndexOutOfBoundsException.class, () -> frame.rgbaAt(-1, 0));
        }
    }
}
