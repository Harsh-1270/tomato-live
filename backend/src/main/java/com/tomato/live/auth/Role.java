package com.tomato.live.auth;

public enum Role {
    CUSTOMER("cus"),
    RESTAURANT("rst"),
    RIDER("rid"),
    ADMIN("adm");

    private final String idPrefix;

    Role(String idPrefix) {
        this.idPrefix = idPrefix;
    }

    public String getIdPrefix() {
        return idPrefix;
    }
}
