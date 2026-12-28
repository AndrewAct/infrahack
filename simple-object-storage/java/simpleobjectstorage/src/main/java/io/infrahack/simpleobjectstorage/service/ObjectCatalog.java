package io.infrahack.simpleobjectstorage.service;

import io.infrahack.simpleobjectstorage.model.Checksum;
import io.infrahack.simpleobjectstorage.model.ObjectContent;
import io.infrahack.simpleobjectstorage.model.ObjectVersion;
import io.infrahack.simpleobjectstorage.model.StoredObject;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.TreeSet;
import java.util.UUID;

// Accessed only under the service monitor.
final class ObjectCatalog {
    private final Map<UUID, StoredObject> objects = new HashMap<>();
    private final Map<UUID, List<ObjectVersion>> versionsByObject = new HashMap<>();
    private final Map<Checksum, NavigableSet<UUID>> objectsByChecksum = new HashMap<>();

    StoredObject create(String ownerId, String name, ObjectContent content) {
        Instant now = Instant.now();
        StoredObject object = new StoredObject(UUID.randomUUID(), name, ownerId, now);
        ObjectVersion first = new ObjectVersion(object.id(), 1, ownerId, now, content);
        if (objects.putIfAbsent(object.id(), object) != null) {
            throw new IllegalStateException("Object ID collision");
        }
        versionsByObject.put(object.id(), new ArrayList<>());
        publish(first);
        return object;
    }

    StoredObject requireObject(UUID id) {
        StoredObject object = objects.get(id);
        if (object == null) {
            throw new NotFoundException("Unknown object " + id);
        }
        return object;
    }

    ObjectVersion append(UUID id, String authorId, ObjectContent content) {
        int number = Math.addExact(versions(id).size(), 1);
        ObjectVersion version = new ObjectVersion(id, number, authorId, Instant.now(), content);
        publish(version);
        return version;
    }

    ObjectVersion latest(UUID id) {
        List<ObjectVersion> versions = versions(id);
        return versions.get(versions.size() - 1);
    }

    List<ObjectVersion> versions(UUID id) {
        return versionsByObject.get(id);
    }

    NavigableSet<UUID> matches(Checksum checksum) {
        return objectsByChecksum.getOrDefault(checksum, Collections.emptyNavigableSet());
    }

    private void publish(ObjectVersion version) {
        versions(version.objectId()).add(version);
        objectsByChecksum.computeIfAbsent(version.checksum(), key -> new TreeSet<>())
                .add(version.objectId());
    }
}
