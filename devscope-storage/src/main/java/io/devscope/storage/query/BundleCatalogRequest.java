package io.devscope.storage.query;

import java.util.Optional;

public record BundleCatalogRequest(int limit, Optional<String> cursor) {
    public BundleCatalogRequest {
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be between 1 and 100");
        }
        cursor = cursor == null ? Optional.empty() : cursor;
    }

    public static BundleCatalogRequest firstPage(int limit) {
        return new BundleCatalogRequest(limit, Optional.empty());
    }
}
