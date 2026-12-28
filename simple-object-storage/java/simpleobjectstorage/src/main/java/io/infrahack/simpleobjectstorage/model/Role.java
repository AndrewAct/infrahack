package io.infrahack.simpleobjectstorage.model;

import java.util.EnumSet;
import java.util.Set;

import static io.infrahack.simpleobjectstorage.model.Permission.APPEND_VERSION;
import static io.infrahack.simpleobjectstorage.model.Permission.READ;

// A role is a named set of permissions. Grants hand out roles and operations check
// permissions, so a role that is not a superset of another, such as an auditor who
// may read and see grants but not edit, needs only a new constant here.
//
// Every role must include READ: the listing queries show every object a user holds
// any grant on, and every user who holds one.
public enum Role {
    VIEWER(EnumSet.of(READ)),
    EDITOR(EnumSet.of(READ, APPEND_VERSION)),
    // The owner holds ADMIN, so ADMIN carries every permission, including ones added later.
    ADMIN(EnumSet.allOf(Permission.class));

    private final Set<Permission> permissions;

    Role(Set<Permission> permissions) {
        this.permissions = permissions;
    }

    public boolean permits(Permission permission) {
        return permissions.contains(permission);
    }
}
