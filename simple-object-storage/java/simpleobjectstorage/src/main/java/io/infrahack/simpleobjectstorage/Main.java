package io.infrahack.simpleobjectstorage;

import io.infrahack.simpleobjectstorage.model.Principal;
import io.infrahack.simpleobjectstorage.model.Role;
import io.infrahack.simpleobjectstorage.model.StoredObject;
import io.infrahack.simpleobjectstorage.service.ObjectStorageService;

import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class Main {
    public static void main(String[] args) {
        ObjectStorageService storage = new ObjectStorageService();
        storage.registerUser("alice");
        storage.registerUser("bob");
        storage.registerGroup("editors");
        storage.addGroupMember("editors", "bob");

        UUID id = storage.createObject("alice", "release-notes", "draft".getBytes(UTF_8)).id();
        storage.grantAccess("alice", id, Principal.group("editors"), Role.EDITOR);
        storage.appendVersion("bob", id, "published".getBytes(UTF_8));
        storage.createObject("alice", "release-notes-copy", "published".getBytes(UTF_8));

        var original = storage.readVersion("bob", id, 1);
        var latest = storage.readLatest("bob", id);
        System.out.printf("v%d %s → v%d %s%n", original.versionNumber(),
                new String(original.content().bytes(), UTF_8), latest.versionNumber(),
                new String(latest.content().bytes(), UTF_8));
        System.out.println("Bob can access " + storage.listAccessibleObjects("bob", null, 10)
                .items().stream().map(StoredObject::name).toList());
        System.out.println("Users with access " + storage.listUsersWithAccess("alice", id, null, 10).items());
        System.out.println("Duplicate candidates " + storage.findDuplicateCandidates("alice", id, null, 10)
                .items().stream().map(StoredObject::name).toList());
    }
}
