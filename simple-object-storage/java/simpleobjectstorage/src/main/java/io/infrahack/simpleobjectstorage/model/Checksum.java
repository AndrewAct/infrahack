package io.infrahack.simpleobjectstorage.model;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

// A content digest. The algorithm is part of the value, so digests computed with
// different algorithms never compare equal and never share a duplicate-index key.
public record Checksum(Algorithm algorithm, String hex) {
    public enum Algorithm {
        SHA_256("SHA-256");

        private final String messageDigestName;

        Algorithm(String messageDigestName) {
            this.messageDigestName = messageDigestName;
        }

        public Checksum digest(byte[] bytes) {
            try {
                byte[] digest = MessageDigest.getInstance(messageDigestName).digest(bytes);
                return new Checksum(this, HexFormat.of().formatHex(digest));
            } catch (NoSuchAlgorithmException e) {
                // Every Java SE implementation is required to provide SHA-256.
                throw new AssertionError("Missing required JDK " + messageDigestName + " implementation", e);
            }
        }
    }

    public Checksum {
        Objects.requireNonNull(algorithm, "checksum algorithm");
        if (hex == null || hex.isBlank()) {
            throw new IllegalArgumentException("Checksum digest must be non-blank");
        }
    }
}
