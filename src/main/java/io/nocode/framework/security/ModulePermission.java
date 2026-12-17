package io.nocode.framework.security;

/** Effective CRUD permissions for one module, combined across a user's roles. */
public record ModulePermission(
        boolean canCreate,
        boolean canRead,
        boolean canUpdate,
        boolean canDelete) {

    public static final ModulePermission NONE = new ModulePermission(false, false, false, false);

    public ModulePermission or(ModulePermission other) {
        if (other == null) {
            return this;
        }
        return new ModulePermission(
                canCreate || other.canCreate,
                canRead || other.canRead,
                canUpdate || other.canUpdate,
                canDelete || other.canDelete);
    }

    public boolean allows(PermissionAction action) {
        return switch (action) {
            case CREATE -> canCreate;
            case READ -> canRead;
            case UPDATE -> canUpdate;
            case DELETE -> canDelete;
        };
    }
}
