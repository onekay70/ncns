package io.nocode.framework.security;

/** The four CRUD actions checked against {@code _sys_module_permissions}. */
public enum PermissionAction {
    CREATE("create"),
    READ("read"),
    UPDATE("update"),
    DELETE("delete");

    private final String label;

    PermissionAction(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
