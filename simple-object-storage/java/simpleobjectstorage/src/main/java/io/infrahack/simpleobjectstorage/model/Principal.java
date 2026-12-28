package io.infrahack.simpleobjectstorage.model;

import java.util.Objects;

public record Principal(Type type, String id) implements Comparable<Principal> {
    public enum Type { USER, GROUP }

    public Principal {
        Objects.requireNonNull(type, "principal type");
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Principal ID must be non-blank");
        }
    }

    public static Principal user(String id) {
        return new Principal(Type.USER, id);
    }

    public static Principal group(String id) {
        return new Principal(Type.GROUP, id);
    }

    @Override
    public int compareTo(Principal other) {
        int byType = type.compareTo(other.type);
        return byType == 0 ? id.compareTo(other.id) : byType;
    }
}
