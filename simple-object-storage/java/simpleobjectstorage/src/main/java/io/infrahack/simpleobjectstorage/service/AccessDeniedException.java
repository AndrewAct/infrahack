package io.infrahack.simpleobjectstorage.service;

// The caller is registered and the object exists, but no grant gives the caller the
// permission the operation requires.
public final class AccessDeniedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public AccessDeniedException(String message) {
        super(message);
    }
}
