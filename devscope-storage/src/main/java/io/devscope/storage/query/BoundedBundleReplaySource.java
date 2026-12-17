package io.devscope.storage.query;

import java.io.IOException;

/** Storage-independent boundary for one explicitly requested, bounded bundle replay. */
public interface BoundedBundleReplaySource {
    BoundedBundleReplay replayBundle(String bundleId, ReplayBudget budget) throws IOException;

    default BoundedBundleReplay replay(String bundleId, ReplayBudget budget) throws IOException {
        return replayBundle(bundleId, budget);
    }
}
