package io.infrahack.simpleobjectstorage.model;

import java.util.Arrays;

// Immutable bytes plus their checksum. A class rather than a record: a record would
// expose the array and could be built with a checksum that does not match the bytes.
public final class ObjectContent {
    private final byte[] bytes;
    private final Checksum checksum;

    public ObjectContent(byte[] bytes) {
        this.bytes = bytes.clone();
        this.checksum = Checksum.Algorithm.SHA_256.digest(this.bytes);
    }

    public byte[] bytes() {
        return bytes.clone();
    }

    public Checksum checksum() {
        return checksum;
    }

    // A value object: two contents are equal when their bytes are equal. Matching
    // checksums are not enough, for the same reason a checksum match is only a
    // duplicate candidate.
    @Override
    public boolean equals(Object other) {
        if (!(other instanceof ObjectContent content)) {
            return false;
        }
        return Arrays.equals(bytes, content.bytes);
    }

    // Equal bytes always produce equal checksums, so the checksum is a consistent hash.
    @Override
    public int hashCode() {
        return checksum.hashCode();
    }

    @Override
    public String toString() {
        return "ObjectContent[" + bytes.length + " bytes, " + checksum + "]";
    }
}
