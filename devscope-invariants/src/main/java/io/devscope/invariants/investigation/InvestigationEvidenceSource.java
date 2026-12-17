package io.devscope.invariants.investigation;

import io.devscope.evidence.model.EvidenceBundle;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * Narrow replay boundary used by the investigation API. Implementations retain ownership of
 * their storage and must not be closed by the investigation service.
 */
@FunctionalInterface
public interface InvestigationEvidenceSource {

    Replay replay(String bundleId) throws IOException;

    record Replay(Optional<EvidenceBundle> bundle, List<String> recoveryWarnings) {
        public Replay {
            bundle = bundle == null ? Optional.empty() : bundle;
            recoveryWarnings = recoveryWarnings == null ? List.of() : List.copyOf(recoveryWarnings);
        }

        public static Replay found(EvidenceBundle bundle, List<String> recoveryWarnings) {
            return new Replay(Optional.of(bundle), recoveryWarnings);
        }

        public static Replay notFound(List<String> recoveryWarnings) {
            return new Replay(Optional.empty(), recoveryWarnings);
        }
    }
}
