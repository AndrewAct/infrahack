package io.infrahack.simpleobjectstorage.model;

import java.time.Instant;
import java.util.UUID;

public record StoredObject(UUID id, String name, String ownerId, Instant createdAt) {}
