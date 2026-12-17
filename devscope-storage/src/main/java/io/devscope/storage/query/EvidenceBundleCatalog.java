package io.devscope.storage.query;

import java.io.IOException;

/** Read-only discovery of bundles that are persisted or safely recoverable. */
public interface EvidenceBundleCatalog {
    BundleCatalogPage list(BundleCatalogRequest request) throws IOException;
}
