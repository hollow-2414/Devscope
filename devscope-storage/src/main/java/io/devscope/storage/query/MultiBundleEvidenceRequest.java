package io.devscope.storage.query;

import io.devscope.core.id.IdentifierValidator;

import java.util.List;
import java.util.ArrayList;
import java.util.Objects;

/** Explicit, ordered bundle selection for one bounded assembly. */
public record MultiBundleEvidenceRequest(List<String> bundleIds, AssemblyLimits limits) {
    private static final int MAX_BUNDLE_ID_LENGTH = 128;

    public MultiBundleEvidenceRequest {
        if (bundleIds == null || bundleIds.isEmpty()) {
            throw new AssemblyValidationException("bundleIds must not be null or empty");
        }
        if (limits == null) {
            throw new AssemblyValidationException("limits must not be null");
        }
        List<String> copy = new ArrayList<>(bundleIds);
        for (String bundleId : copy) {
            if (!IdentifierValidator.isValidSafeIdentifier(bundleId, MAX_BUNDLE_ID_LENGTH)) {
                throw new AssemblyValidationException("bundleIds contains an invalid bundle ID");
            }
        }
        if (copy.stream().distinct().count() != copy.size()) {
            throw new AssemblyValidationException("duplicate bundle IDs are not allowed");
        }
        if (copy.size() > limits.maxBundles()) {
            throw new AssemblyValidationException("requested bundle count exceeds maxBundles");
        }
        bundleIds = List.copyOf(copy);
    }
}
