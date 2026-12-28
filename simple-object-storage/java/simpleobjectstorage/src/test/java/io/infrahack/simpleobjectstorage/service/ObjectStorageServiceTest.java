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
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class ObjectStorageServiceTest {
    public static void main(String[] args) throws Exception {
        immutableVersionHistory();
        authorizationAndRevocation();
        rolesAllowExactlyTheirOperations();
        accessibleObjectsAcrossPages();
        accessGrantsAndEffectiveUsersAcrossPages();
        duplicateCandidatesRespectAccess();
        invalidWritesLeaveStateUnchanged();
        concurrentAppendsPublishEveryVersion();
        System.out.println("8 object storage scenarios passed");
    }

    private static void immutableVersionHistory() {
        ObjectStorageService storage = storageWithUsers("owner");
        byte[] input = bytes("abc");
        UUID id = storage.createObject("owner", "report", input).id();
        input[0] = 0;
        var original = storage.readLatest("owner", id);
        original.content().bytes()[1] = 0;
        equal("abc", text(storage.readVersion("owner", id, 1)));
        equal(new Checksum(Checksum.Algorithm.SHA_256,
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"), original.checksum());
        // Content is a value object: equal bytes make equal content, whichever instance holds them.
        equal(new ObjectContent(bytes("abc")), original.content());
        equal(new ObjectContent(bytes("abc")).hashCode(), original.content().hashCode());

        byte[] edit = {(byte) 0xff, 0};
        var second = storage.appendVersion("owner", id, edit);
        edit[0] = 3;
        var third = storage.appendVersion("owner", id, new byte[0]);
        equal((byte) 0xff, second.content().bytes()[0]);
        equal(3, storage.readLatest("owner", id).versionNumber());
        equal(0, third.content().bytes().length);
        equal(false, original.content().equals(third.content()));
        equal(List.of(original, second, third), collect((Integer after) ->
                storage.listVersions("owner", id, after == null ? 0 : after, 1)));
        equal(List.of(), storage.listVersions("owner", id, 100, 1).items());
        fails(NotFoundException.class, () -> storage.readVersion("owner", id, 0));
        fails(NotFoundException.class, () -> storage.readVersion("owner", id, 4));
        fails(NotFoundException.class, () -> storage.getObject("owner", UUID.randomUUID()));
    }

    private static void authorizationAndRevocation() {
        ObjectStorageService storage = storageWithUsers("owner", "bob", "delegate");
        var id = storage.createObject("owner", "private", bytes("first")).id();
        var other = storage.createObject("owner", "other", bytes("first")).id();
        Principal bob = Principal.user("bob");
        Principal team = Principal.group("bob");
        storage.registerGroup(team.id());
        storage.addGroupMember(team.id(), "bob");

        fails(AccessDeniedException.class, () -> storage.getObject("bob", id));
        fails(AccessDeniedException.class, () -> storage.readVersion("bob", id, 1));
        storage.grantAccess("owner", id, bob, Role.VIEWER);
        equal("first", text(storage.readLatest("bob", id)));
        fails(AccessDeniedException.class, () -> storage.appendVersion("bob", id, bytes("second")));
        fails(AccessDeniedException.class, () -> storage.listGrants("bob", id, null, 1));
        storage.grantAccess("owner", id, team, Role.EDITOR);
        equal("bob", storage.appendVersion("bob", id, bytes("second")).createdBy());
        fails(AccessDeniedException.class, () -> storage.grantAccess("bob", id, bob, Role.ADMIN));
        storage.revokeAccess("owner", id, bob);
        equal("second", text(storage.readLatest("bob", id)));
        fails(AccessDeniedException.class, () -> storage.getObject("bob", other));

        storage.grantAccess("owner", id, Principal.user("delegate"), Role.ADMIN);
        storage.grantAccess("delegate", id, bob, Role.EDITOR);
        storage.grantAccess("delegate", id, bob, Role.VIEWER);
        storage.removeGroupMember(team.id(), "bob");
        equal("second", text(storage.readLatest("bob", id)));
        fails(AccessDeniedException.class, () -> storage.appendVersion("bob", id, bytes("third")));
        storage.revokeAccess("delegate", id, bob);
        fails(AccessDeniedException.class, () -> storage.readLatest("bob", id));
        fails(IllegalArgumentException.class,
                () -> storage.revokeAccess("delegate", id, Principal.user("owner")));
        fails(IllegalArgumentException.class,
                () -> storage.grantAccess("delegate", id, Principal.user("owner"), Role.EDITOR));
        equal("owner", storage.getObject("owner", id).ownerId());
    }

    // The authorization policy as two tables: the permission each object operation
    // requires (objectOperations) and the permissions each role grants (below). One
    // user per role calls every operation, and a call must succeed exactly when the
    // role grants what the operation requires.
    private static void rolesAllowExactlyTheirOperations() {
        Map<Role, Set<Permission>> permissionsByRole = Map.of(
                Role.VIEWER, EnumSet.of(Permission.READ),
                Role.EDITOR, EnumSet.of(Permission.READ, Permission.APPEND_VERSION),
                Role.ADMIN, EnumSet.allOf(Permission.class));
        ObjectStorageService storage = storageWithUsers("owner", "bystander", "outsider");
        UUID id = storage.createObject("owner", "report", bytes("first")).id();
        List<Operation> operations = objectOperations(storage, id);

        for (Role role : Role.values()) {
            Set<Permission> permitted = permissionsByRole.get(role);
            if (permitted == null) {
                throw new AssertionError("Add " + role + " to the policy table");
            }
            // The listing queries treat any grant as visible, so every role must read.
            if (!permitted.contains(Permission.READ)) {
                throw new AssertionError(role + " must include READ");
            }
            String grantee = role.name().toLowerCase(Locale.ROOT);
            storage.registerUser(grantee);
            storage.grantAccess("owner", id, Principal.user(grantee), role);
            for (Operation operation : operations) {
                expectDecision(grantee, operation, permitted.contains(operation.required()));
            }
        }

        // Without a grant every call is denied. An unregistered caller is rejected before
        // any permission check, including when it lists its own objects.
        for (Operation operation : operations) {
            expectDecision("outsider", operation, false);
            fails(UnknownPrincipalException.class, () -> operation.call().accept("ghost"));
        }
        fails(UnknownPrincipalException.class, () -> storage.listAccessibleObjects("ghost", null, 1));
    }

    private static void accessibleObjectsAcrossPages() {
        ObjectStorageService storage = storageWithUsers("owner", "reader", "empty");
        storage.registerGroup("one");
        storage.registerGroup("two");
        storage.addGroupMember("one", "reader");
        storage.addGroupMember("two", "reader");
        List<UUID> visible = new ArrayList<>();
        visible.add(storage.createObject("reader", "owned", bytes("one")).id());
        for (int i = 0; i < 20; i++) {
            UUID id = storage.createObject("owner", "object " + i, bytes("one")).id();
            if (i % 2 == 0) {
                storage.grantAccess("owner", id, Principal.group("one"), Role.VIEWER);
            }
            if (i % 3 == 0) {
                storage.grantAccess("owner", id, Principal.group("two"), Role.VIEWER);
                storage.grantAccess("owner", id, Principal.user("reader"), Role.EDITOR);
            }
            if (i % 2 == 0 || i % 3 == 0) {
                visible.add(id);
            }
        }
        equal(visible.stream().sorted().toList(), collect((UUID after) ->
                storage.listAccessibleObjects("reader", after, 3)).stream().map(StoredObject::id).toList());
        equal(new Page<>(List.of(), null), storage.listAccessibleObjects("empty", null, 2));
    }

    private static void accessGrantsAndEffectiveUsersAcrossPages() {
        ObjectStorageService storage = storageWithUsers("owner", "amy", "bea", "cam", "dan", "eve");
        UUID id = storage.createObject("owner", "report", bytes("first")).id();
        storage.registerGroup("west");
        storage.registerGroup("east");
        storage.addGroupMember("west", "amy");
        storage.addGroupMember("west", "cam");
        storage.addGroupMember("west", "dan");
        storage.addGroupMember("east", "amy");
        storage.addGroupMember("east", "bea");
        storage.addGroupMember("east", "cam");
        storage.grantAccess("owner", id, Principal.group("west"), Role.EDITOR);
        storage.grantAccess("owner", id, Principal.group("east"), Role.VIEWER);
        storage.grantAccess("owner", id, Principal.user("amy"), Role.VIEWER);
        storage.grantAccess("owner", id, Principal.user("eve"), Role.VIEWER);

        equal(List.of(Principal.user("amy"), Principal.user("eve"), Principal.user("owner"),
                Principal.group("east"), Principal.group("west")), collect((Principal after) ->
                storage.listGrants("owner", id, after, 2)).stream().map(AccessGrant::principal).toList());
        equal(List.of("amy", "bea", "cam", "dan", "eve", "owner"), collect((String after) ->
                storage.listUsersWithAccess("owner", id, after, 2)));

        storage.revokeAccess("owner", id, Principal.group("east"));
        storage.removeGroupMember("west", "dan");
        equal(List.of("amy", "cam", "eve", "owner"),
                storage.listUsersWithAccess("owner", id, null, 100).items());
        equal(List.of(), storage.listAccessibleObjects("bea", null, 100).items());
        equal(List.of(), storage.listAccessibleObjects("dan", null, 100).items());
    }

    private static void duplicateCandidatesRespectAccess() {
        ObjectStorageService storage = storageWithUsers("owner", "other");
        byte[] same = bytes("same");
        UUID source = storage.createObject("owner", "source", same).id();
        UUID historical = storage.createObject("owner", "history", same).id();
        storage.appendVersion("owner", historical, same);
        storage.appendVersion("owner", historical, bytes("different"));
        UUID visible = storage.createObject("other", "visible", same).id();
        storage.createObject("other", "hidden", same);
        storage.createObject("owner", "unrelated", bytes("else"));
        storage.grantAccess("other", visible, Principal.user("owner"), Role.VIEWER);
        storage.grantAccess("owner", source, Principal.user("other"), Role.EDITOR);

        equal(Stream.of(historical, visible).sorted().toList(), collect((UUID after) ->
                storage.findDuplicateCandidates("owner", source, after, 1)).stream().map(StoredObject::id).toList());
        fails(AccessDeniedException.class, () -> storage.findDuplicateCandidates("other", source, null, 1));
        storage.appendVersion("owner", source, bytes("unique"));
        equal(new Page<>(List.of(), null), storage.findDuplicateCandidates("owner", source, null, 1));
    }

    private static void invalidWritesLeaveStateUnchanged() {
        ObjectStorageService storage = storageWithUsers("owner");
        fails(IllegalArgumentException.class, () -> storage.createObject("owner", " ", bytes("one")));
        fails(NullPointerException.class, () -> storage.createObject("owner", "one", null));
        fails(UnknownPrincipalException.class, () -> storage.createObject("unknown", "one", bytes("one")));
        equal(List.of(), storage.listAccessibleObjects("owner", null, 100).items());

        UUID id = storage.createObject("owner", "one", bytes("one")).id();
        fails(NullPointerException.class, () -> storage.appendVersion("owner", id, null));
        fails(UnknownPrincipalException.class,
                () -> storage.grantAccess("owner", id, Principal.group("missing"), Role.VIEWER));
        fails(IllegalArgumentException.class, () -> storage.listVersions("owner", id, 0, 0));
        fails(IllegalArgumentException.class, () -> storage.listVersions("owner", id, 0, 101));
        equal(1, storage.readLatest("owner", id).versionNumber());
        equal(List.of(new AccessGrant(Principal.user("owner"), Role.ADMIN)),
                storage.listGrants("owner", id, null, 100).items());
    }

    private static void concurrentAppendsPublishEveryVersion() throws Exception {
        int writers = 6;
        int editsPerWriter = 100;
        ObjectStorageService storage = storageWithUsers("owner", "editor");
        UUID id = storage.createObject("owner", "shared", bytes("initial")).id();
        storage.grantAccess("owner", id, Principal.user("editor"), Role.EDITOR);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(writers + 1);
        List<Future<List<Integer>>> writes = new ArrayList<>();
        try {
            for (int writer = 0; writer < writers; writer++) {
                int writerId = writer;
                writes.add(pool.submit(() -> {
                    start.await();
                    List<Integer> assigned = new ArrayList<>();
                    for (int i = 0; i < editsPerWriter; i++) {
                        assigned.add(storage.appendVersion("editor", id, bytes(writerId + ":" + i)).versionNumber());
                    }
                    return assigned;
                }));
            }
            Future<?> reader = pool.submit(() -> {
                start.await();
                int previous = 0;
                for (int i = 0; i < writers * editsPerWriter; i++) {
                    var latest = storage.readLatest("owner", id);
                    if (latest.versionNumber() < previous) {
                        throw new AssertionError("Latest version moved backwards");
                    }
                    equal(latest, storage.readVersion("owner", id, latest.versionNumber()));
                    previous = latest.versionNumber();
                }
                return null;
            });
            start.countDown();
            List<Integer> assigned = new ArrayList<>();
            for (Future<List<Integer>> write : writes) {
                assigned.addAll(write.get(10, TimeUnit.SECONDS));
            }
            reader.get(10, TimeUnit.SECONDS);
            int totalVersions = 1 + writers * editsPerWriter;
            equal(IntStream.rangeClosed(2, totalVersions).boxed().toList(), assigned.stream().sorted().toList());
            equal(totalVersions, storage.readLatest("owner", id).versionNumber());
            List<ObjectVersion> history = collect((Integer after) ->
                    storage.listVersions("owner", id, after == null ? 0 : after, 41));
            equal(IntStream.rangeClosed(1, totalVersions).boxed().toList(),
                    history.stream().map(ObjectVersion::versionNumber).toList());
            equal((long) totalVersions, history.stream().map(ObjectVersion::checksum).distinct().count());
        } finally {
            pool.shutdownNow();
        }
    }

    // An object operation, the permission it requires, and how to call it as a user.
    private record Operation(String name, Permission required, Consumer<String> call) {}

    private static List<Operation> objectOperations(ObjectStorageService storage, UUID id) {
        Principal bystander = Principal.user("bystander");
        return List.of(
                new Operation("getObject", Permission.READ, user -> storage.getObject(user, id)),
                new Operation("readLatest", Permission.READ, user -> storage.readLatest(user, id)),
                new Operation("readVersion", Permission.READ, user -> storage.readVersion(user, id, 1)),
                new Operation("listVersions", Permission.READ, user -> storage.listVersions(user, id, 0, 1)),
                new Operation("appendVersion", Permission.APPEND_VERSION,
                        user -> storage.appendVersion(user, id, bytes("next"))),
                new Operation("listGrants", Permission.VIEW_ACCESS,
                        user -> storage.listGrants(user, id, null, 1)),
                new Operation("listUsersWithAccess", Permission.VIEW_ACCESS,
                        user -> storage.listUsersWithAccess(user, id, null, 1)),
                new Operation("grantAccess", Permission.MANAGE_ACCESS,
                        user -> storage.grantAccess(user, id, bystander, Role.VIEWER)),
                new Operation("revokeAccess", Permission.MANAGE_ACCESS,
                        user -> storage.revokeAccess(user, id, bystander)),
                new Operation("findDuplicateCandidates", Permission.FIND_DUPLICATES,
                        user -> storage.findDuplicateCandidates(user, id, null, 1)));
    }

    // Calls the operation as the user. It must succeed when allowed and fail with
    // AccessDeniedException otherwise; the message names the user and the operation.
    private static void expectDecision(String userId, Operation operation, boolean allowed) {
        String attempt = userId + " calls " + operation.name();
        try {
            operation.call().accept(userId);
        } catch (AccessDeniedException e) {
            if (allowed) {
                throw new AssertionError(attempt + ": denied, expected allowed", e);
            }
            return;
        }
        if (!allowed) {
            throw new AssertionError(attempt + ": allowed, expected denied");
        }
    }

    private static ObjectStorageService storageWithUsers(String... users) {
        ObjectStorageService storage = new ObjectStorageService();
        for (String user : users) {
            storage.registerUser(user);
        }
        return storage;
    }

    private static <T, C> List<T> collect(Function<C, Page<T, C>> fetchPage) {
        List<T> all = new ArrayList<>();
        C after = null;
        do {
            Page<T, C> page = fetchPage.apply(after);
            if (after != null && (after.equals(page.nextCursor()) || page.items().isEmpty())) {
                throw new AssertionError("Cursor did not lead to a new page: " + after);
            }
            all.addAll(page.items());
            after = page.nextCursor();
        } while (after != null);
        return all;
    }

    private static byte[] bytes(String value) {
        return value.getBytes(UTF_8);
    }

    private static String text(ObjectVersion version) {
        return new String(version.content().bytes(), UTF_8);
    }

    private static void equal(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }

    private static void fails(Class<? extends Throwable> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException e) {
            if (type.isInstance(e)) {
                return;
            }
            throw e;
        }
        throw new AssertionError("Expected " + type.getSimpleName());
    }
}
