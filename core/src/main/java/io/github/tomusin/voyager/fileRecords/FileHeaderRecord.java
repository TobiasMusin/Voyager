package io.github.tomusin.voyager.fileRecords;

import java.nio.ByteOrder;

public record FileHeaderRecord(
	    String version,
	    ByteOrder fileByteOrder,
	    boolean fileByteOrderIsSystemByteOrder,
	    int emptyField,
	    boolean version10OrUp,
	    int tocOffset,
	    String guid,
	    int tocEntryCount
	) {
    /**
     * Major version of the JT file (e.g. 9 for "Version 9.5 JT", 10 for "Version 10.3 JT").
     * Element version numbers are I16 for major &lt;= 9 and U8 for major &gt;= 10.
     * Falls back to 10 when the version string cannot be parsed, matching the pre-existing
     * (1-byte) behaviour of the readers.
     */
    public int majorVersion() {
        if (version != null) {
            String trimmed = version.replace("\n\r\n", "").trim();
            String[] parts = trimmed.split("\\s+");
            for (int i = 0; i < parts.length; i++) {
                if (parts[i].equalsIgnoreCase("Version") && i + 1 < parts.length) {
                    String num = parts[i + 1];
                    int dot = num.indexOf('.');
                    String major = dot >= 0 ? num.substring(0, dot) : num;
                    try {
                        return Integer.parseInt(major);
                    } catch (NumberFormatException ignored) {
                        // fall through to default
                    }
                }
            }
        }
        return 10;
    }

    @Override
    public String toString() {
        return String.format(
            "FileHeaderRecord[version=%s, fileByteOrder=%s, fileByteOrderIsSystemByteOrder=%s, emptyField=%d, version10OrUp=%s, tocOffset=%d, guid=%s, tocEntryCount=%d]",
            version.replace("\n\r\n", "").trim(), fileByteOrder, fileByteOrderIsSystemByteOrder, emptyField, version10OrUp, tocOffset, guid, tocEntryCount
        );
    }
}
