package io.infrahack.simpleobjectstorage.service;

import io.infrahack.simpleobjectstorage.model.Principal;

// The caller, grantee, or group member is not registered with the directory.
public final class UnknownPrincipalException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public UnknownPrincipalException(Principal principal) {
        super("Unknown principal " + principal);
    }
}
