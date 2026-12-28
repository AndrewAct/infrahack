package io.infrahack.simpleobjectstorage.model;

import java.time.Instant;
import java.util.UUID;

public record ObjectVersion(UUID objectId, int versionNumber, String createdBy,
                            Instant createdAt, ObjectContent content) {
    public Checksum checksum() {
        return content.checksum();
    }
}
