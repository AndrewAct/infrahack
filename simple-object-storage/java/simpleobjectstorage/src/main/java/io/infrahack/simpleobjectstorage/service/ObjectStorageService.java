package io.infrahack.simpleobjectstorage.service;

import io.infrahack.simpleobjectstorage.model.AccessGrant;
import io.infrahack.simpleobjectstorage.model.Checksum;
import io.infrahack.simpleobjectstorage.model.ObjectContent;
import io.infrahack.simpleobjectstorage.model.ObjectVersion;
import io.infrahack.simpleobjectstorage.model.Page;
import io.infrahack.simpleobjectstorage.model.Permission;
import io.infrahack.simpleobjectstorage.model.Principal;
import io.infrahack.simpleobjectstorage.model.Role;
import io.infrahack.simpleobjectstorage.model.StoredObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

public final class ObjectStorageService {
    public static final int MAX_PAGE_SIZE = 100;

    private final ObjectCatalog catalog = new ObjectCatalog();
    private final AccessIndex access = new AccessIndex();

    // Account and membership changes are called by the trusted user directory.
    public synchronized void registerUser(String userId) {
        access.register(Principal.user(userId));
    }

    public synchronized void registerGroup(String groupId) {
        access.register(Principal.group(groupId));
    }

    public synchronized void addGroupMember(String groupId, String userId) {
        access.addMember(groupId, userId);
    }

    public synchronized void removeGroupMember(String groupId, String userId) {
        access.removeMember(groupId, userId);
    }

    public StoredObject createObject(String ownerId, String name, byte[] bytes) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Object name must be non-blank");
        }
        Principal owner = Principal.user(ownerId);
        ObjectContent content = new ObjectContent(bytes);
        synchronized (this) {
            access.requirePrincipal(owner);
            StoredObject object = catalog.create(ownerId, name, content);
            access.putGrant(object.id(), owner, Role.ADMIN);
            return object;
        }
    }

    public synchronized StoredObject getObject(String userId, UUID id) {
        return requirePermission(userId, id, Permission.READ);
    }

    public synchronized ObjectVersion readLatest(String userId, UUID id) {
        requirePermission(userId, id, Permission.READ);
        return catalog.latest(id);
    }

    public synchronized ObjectVersion readVersion(String userId, UUID id, int number) {
        requirePermission(userId, id, Permission.READ);
        List<ObjectVersion> versions = catalog.versions(id);
        if (number < 1 || number > versions.size()) {
            throw new NotFoundException("Object " + id + " has no version " + number);
        }
        return versions.get(number - 1);
    }

    public ObjectVersion appendVersion(String userId, UUID id, byte[] bytes) {
        ObjectContent content = new ObjectContent(bytes);
        synchronized (this) {
            requirePermission(userId, id, Permission.APPEND_VERSION);
            return catalog.append(id, userId, content);
        }
    }

    public synchronized Page<ObjectVersion, Integer> listVersions(
            String userId, UUID id, int after, int limit) {
        checkLimit(limit);
        if (after < 0) {
            throw new IllegalArgumentException("Version cursor must be non-negative");
        }
        requirePermission(userId, id, Permission.READ);
        List<ObjectVersion> versions = catalog.versions(id);
        return page(versions.listIterator(Math.min(after, versions.size())), limit,
                ObjectVersion::versionNumber);
    }

    public synchronized void grantAccess(String actorId, UUID id, Principal principal, Role role) {
        checkGrantChange(actorId, id, principal);
        access.putGrant(id, principal, Objects.requireNonNull(role, "role"));
    }

    public synchronized void revokeAccess(String actorId, UUID id, Principal principal) {
        checkGrantChange(actorId, id, principal);
        access.removeGrant(id, principal);
    }

    public synchronized Page<StoredObject, UUID> listAccessibleObjects(String userId, UUID after, int limit) {
        checkLimit(limit);
        Principal user = Principal.user(userId);
        access.requirePrincipal(user);
        return page(access.accessibleObjects(user, after, limit + 1).stream()
                .map(catalog::requireObject).iterator(), limit, StoredObject::id);
    }

    public synchronized Page<AccessGrant, Principal> listGrants(String actorId, UUID id, Principal after, int limit) {
        checkLimit(limit);
        requirePermission(actorId, id, Permission.VIEW_ACCESS);
        return page(access.grants(id, after), limit, AccessGrant::principal);
    }

    public synchronized Page<String, String> listUsersWithAccess(String actorId, UUID id, String after, int limit) {
        checkLimit(limit);
        requirePermission(actorId, id, Permission.VIEW_ACCESS);
        return page(access.effectiveUsers(id, after, limit + 1).iterator(), limit, Function.identity());
    }

    public synchronized Page<StoredObject, UUID> findDuplicateCandidates(
            String actorId, UUID sourceId, UUID after, int limit) {
        checkLimit(limit);
        requirePermission(actorId, sourceId, Permission.FIND_DUPLICATES);
        Principal actor = Principal.user(actorId);
        Checksum checksum = catalog.latest(sourceId).checksum();
        return page(AccessIndex.from(catalog.matches(checksum), after).stream()
                .filter(id -> !id.equals(sourceId) && access.allows(actor, id, Permission.READ))
                .map(catalog::requireObject).iterator(), limit, StoredObject::id);
    }

    // Every object operation authorizes here. An unknown caller, a missing object, and a
    // missing permission each fail with their own exception, checked in that order.
    private StoredObject requirePermission(String userId, UUID id, Permission required) {
        Principal user = Principal.user(userId);
        access.requirePrincipal(user);
        StoredObject object = catalog.requireObject(id);
        if (!access.allows(user, id, required)) {
            throw new AccessDeniedException(required + " permission required for object " + id);
        }
        return object;
    }

    private void checkGrantChange(String actorId, UUID id, Principal principal) {
        StoredObject object = requirePermission(actorId, id, Permission.MANAGE_ACCESS);
        if (Principal.user(object.ownerId()).equals(principal)) {
            throw new IllegalArgumentException("The owner's grant is permanent");
        }
    }

    private static void checkLimit(int limit) {
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("Page size must be between 1 and " + MAX_PAGE_SIZE);
        }
    }

    private static <T, C> Page<T, C> page(Iterator<T> source, int limit, Function<T, C> key) {
        List<T> items = new ArrayList<>(limit);
        while (items.size() < limit && source.hasNext()) {
            items.add(source.next());
        }
        C nextCursor = source.hasNext() ? key.apply(items.get(items.size() - 1)) : null;
        return new Page<>(items, nextCursor);
    }
}
