package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;

/**
 * A scene imported from another format has no GUIDs, so exporting it has to mint them. The minted
 * names have to be in the form {@link JtWriter} can write, and stable, or two exports of one scene
 * would differ in every identifier.
 */
final class JtGuidTest {

    @Test
    void aDerivedGuidHasTheFormTheWriterAccepts() {
        String guid = JtGuid.deterministic("mesh_8", 2);
        assertTrue(JtGuid.isValid(guid), "not a JT GUID: " + guid);
        String body = guid.substring(1, guid.length() - 1);
        assertEquals(11, body.split("-").length, "a JT GUID prints as three groups and eight bytes: " + guid);
        assertEquals(44, guid.length(), guid);
    }

    @Test
    void theSameIdentityAlwaysGivesTheSameGuid() {
        assertEquals(JtGuid.deterministic("mesh_8", 2), JtGuid.deterministic("mesh_8", 2));
        assertNotEquals(JtGuid.deterministic("mesh_9", 2), JtGuid.deterministic("mesh_8", 2));
    }

    /**
     * A node and the segment it points at are named after the same identity, so without a salt they
     * would collide and the reader could not tell the two apart.
     */
    @Test
    void aSaltKeepsTwoNamespacesApart() {
        assertNotEquals(JtGuid.deterministic("mesh_8", JtSceneWriter.SALT_LSG),
                JtGuid.deterministic("mesh_8", JtSceneWriter.SALT_SHAPE));
        assertTrue(JtGuid.isValid(JtGuid.deterministic("mesh_8", JtSceneWriter.SALT_FILE)));
    }

    @Test
    void onlyWellFormedTextIsValid() {
        assertFalse(JtGuid.isValid(null));
        assertFalse(JtGuid.isValid(""));
        assertFalse(JtGuid.isValid("{00000000-0000-0000-00-00-00-00-00-00-00}"), "one byte short");
        assertFalse(JtGuid.isValid("{0000000-0000-0000-00-00-00-00-00-00-00-00}"), "a group of seven digits");
        assertFalse(JtGuid.isValid("{GGGGGGGG-0000-0000-00-00-00-00-00-00-00-00}"));
        assertTrue(JtGuid.isValid("10dd10ab-0000-0000-00-00-00-00-00-00-00-00"), "braces are optional");
    }

    /**
     * The writer stores the three leading groups as numbers in the file's byte order and the eight
     * trailing bytes verbatim, so a big-endian file must hold the same GUID differently.
     */
    @Test
    void theBytesFollowTheFilesByteOrder() {
        String guid = "{10DD10AB-0000-0000-11-22-33-44-55-66-77-88}";
        byte[] little = JtGuid.toByteArray(guid, ByteOrder.LITTLE_ENDIAN);
        byte[] big = JtGuid.toByteArray(guid, ByteOrder.BIG_ENDIAN);
        assertEquals(16, little.length);
        assertEquals(0xAB, little[0] & 0xFF);
        assertEquals(0x10, little[3] & 0xFF);
        assertEquals(0x10, big[0] & 0xFF);
        assertEquals(0xAB, big[3] & 0xFF);
        for (int i = 8; i < 16; i++) {
            assertEquals(little[i], big[i], "byte " + i + " must not be reordered");
        }
    }
}
