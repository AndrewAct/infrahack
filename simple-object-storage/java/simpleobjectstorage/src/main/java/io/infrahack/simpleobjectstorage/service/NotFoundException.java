package io.infrahack.simpleobjectstorage.service;

// The requested object, or the requested version of an object, does not exist.
public final class NotFoundException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public NotFoundException(String message) {
        super(message);
    }
}
