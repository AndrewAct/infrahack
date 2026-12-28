package io.infrahack.simpleobjectstorage.service;

import io.infrahack.simpleobjectstorage.model.AccessGrant;
import io.infrahack.simpleobjectstorage.model.Permission;
import io.infrahack.simpleobjectstorage.model.Principal;
import io.infrahack.simpleobjectstorage.model.Role;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

// Both directions of each relation are updated under the service monitor.
final class AccessIndex {
    private final Map<String, Set<String>> groupsByUser = new HashMap<>();
    private final Map<String, NavigableSet<String>> usersByGroup = new HashMap<>();
    private final Map<UUID, NavigableMap<Principal, Role>> grantsByObject = new HashMap<>();
    private final Map<Principal, NavigableSet<UUID>> objectsByPrincipal = new HashMap<>();

    void register(Principal principal) {
        switch (principal.type()) {
            case USER -> groupsByUser.computeIfAbsent(principal.id(), key -> new HashSet<>());
            case GROUP -> usersByGroup.computeIfAbsent(principal.id(), key -> new TreeSet<>());
        }
    }

    void requirePrincipal(Principal principal) {
        boolean exists = switch (principal.type()) {
            case USER -> groupsByUser.containsKey(principal.id());
            case GROUP -> usersByGroup.containsKey(principal.id());
        };
        if (!exists) {
            throw new UnknownPrincipalException(principal);
        }
    }

    void addMember(String groupId, String userId) {
        requirePrincipal(Principal.group(groupId));
        requirePrincipal(Principal.user(userId));
        usersByGroup.get(groupId).add(userId);
        groupsByUser.get(userId).add(groupId);
    }

    void removeMember(String groupId, String userId) {
        requirePrincipal(Principal.group(groupId));
        requirePrincipal(Principal.user(userId));
        usersByGroup.get(groupId).remove(userId);
        groupsByUser.get(userId).remove(groupId);
    }

    void putGrant(UUID objectId, Principal principal, Role role) {
        requirePrincipal(principal);
        grantsByObject.computeIfAbsent(objectId, key -> new TreeMap<>()).put(principal, role);
        objectsByPrincipal.computeIfAbsent(principal, key -> new TreeSet<>()).add(objectId);
    }

    void removeGrant(UUID objectId, Principal principal) {
        requirePrincipal(principal);
        if (grantsByObject.get(objectId).remove(principal) != null) {
            NavigableSet<UUID> objectIds = objectsByPrincipal.get(principal);
            objectIds.remove(objectId);
            if (objectIds.isEmpty()) {
                objectsByPrincipal.remove(principal);
            }
        }
    }

    // Grants add up: the user may proceed when any direct or group grant permits it.
    boolean allows(Principal user, UUID objectId, Permission required) {
        Map<Principal, Role> grants = grantsByObject.get(objectId);
        Role directRole = grants.get(user);
        if (directRole != null && directRole.permits(required)) {
            return true;
        }
        for (String groupId : groupsByUser.get(user.id())) {
            Role groupRole = grants.get(Principal.group(groupId));
            if (groupRole != null && groupRole.permits(required)) {
                return true;
            }
        }
        return false;
    }

    NavigableSet<UUID> accessibleObjects(Principal user, UUID after, int count) {
        NavigableSet<UUID> result = new TreeSet<>();
        addCandidates(result, from(objectIds(user), after).iterator(), count);
        for (String groupId : groupsByUser.get(user.id())) {
            addCandidates(result, from(objectIds(Principal.group(groupId)), after).iterator(), count);
        }
        return result;
    }

    Iterator<AccessGrant> grants(UUID objectId, Principal after) {
        NavigableMap<Principal, Role> grants = grantsByObject.get(objectId);
        if (after != null) {
            grants = grants.tailMap(after, false);
        }
        return grants.entrySet().stream()
                .map(entry -> new AccessGrant(entry.getKey(), entry.getValue())).iterator();
    }

    NavigableSet<String> effectiveUsers(UUID objectId, String after, int count) {
        NavigableSet<String> result = new TreeSet<>();
        NavigableSet<Principal> principals = grantsByObject.get(objectId).navigableKeySet();
        Iterator<String> directUsers = from(principals, after == null ? null : Principal.user(after))
                .stream().takeWhile(principal -> principal.type() == Principal.Type.USER)
                .map(Principal::id).iterator();
        addCandidates(result, directUsers, count);

        for (Principal principal : principals.descendingSet()) {
            if (principal.type() == Principal.Type.USER) {
                break;
            }
            addCandidates(result, from(usersByGroup.get(principal.id()), after).iterator(), count);
        }
        return result;
    }

    private NavigableSet<UUID> objectIds(Principal principal) {
        return objectsByPrincipal.getOrDefault(principal, Collections.emptyNavigableSet());
    }

    static <T> NavigableSet<T> from(NavigableSet<T> sorted, T after) {
        return after == null ? sorted : sorted.tailSet(after, false);
    }

    // Once the page is full, later keys from this sorted source cannot improve it.
    private static <T extends Comparable<T>> void addCandidates(
            NavigableSet<T> result, Iterator<T> source, int count) {
        for (int visited = 0; visited < count && source.hasNext(); visited++) {
            T candidate = source.next();
            if (result.size() == count && candidate.compareTo(result.last()) >= 0) {
                break;
            }
            if (result.add(candidate) && result.size() > count) {
                result.pollLast();
            }
        }
    }
}
