package io.infrahack.simpleobjectstorage.model;

// What a caller needs on one object to run an operation. Roles grant sets of these,
// and each operation checks exactly one, so no rule depends on how roles rank.
public enum Permission {
    READ,             // metadata, content, and version history
    APPEND_VERSION,   // add a new version
    VIEW_ACCESS,      // see the object's grants and the users they reach
    MANAGE_ACCESS,    // grant and revoke access
    FIND_DUPLICATES   // search other objects for this object's content
}
