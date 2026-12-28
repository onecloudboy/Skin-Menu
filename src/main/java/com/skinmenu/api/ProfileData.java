package com.skinmenu.api;

import java.util.List;

public record ProfileData(
        String id,
        String name,
        SkinInfo activeSkin,
        List<CapeInfo> capes
) {
    public CapeInfo activeCape() {
        for (CapeInfo cape : capes) {
            if (cape.active()) {
                return cape;
            }
        }
        return null;
    }

    public record SkinInfo(
            String id,
            String url,
            String variant,
            boolean active
    ) {
        public boolean isSlim() {
            return "slim".equalsIgnoreCase(variant);
        }
    }

    public record CapeInfo(
            String id,
            String alias,
            String url,
            boolean active
    ) {
        public String displayName() {
            if (alias == null || alias.isBlank()) {
                return "Cape";
            }
            return alias;
        }
    }

    public static final class ApiException extends RuntimeException {
        private final int statusCode;
        private final boolean unauthorized;

        public ApiException(String message, int statusCode, boolean unauthorized) {
            super(message);
            this.statusCode = statusCode;
            this.unauthorized = unauthorized;
        }

        public ApiException(String message, Throwable cause) {
            super(message, cause);
            this.statusCode = -1;
            this.unauthorized = false;
        }

        public int statusCode() {
            return statusCode;
        }

        public boolean isUnauthorized() {
            return unauthorized;
        }
    }
}
