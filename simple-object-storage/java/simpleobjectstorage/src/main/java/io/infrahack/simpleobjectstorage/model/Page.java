package io.infrahack.simpleobjectstorage.model;

import java.util.List;

public record Page<T, C>(List<T> items, C nextCursor) {
    public Page {
        items = List.copyOf(items);
    }
}
