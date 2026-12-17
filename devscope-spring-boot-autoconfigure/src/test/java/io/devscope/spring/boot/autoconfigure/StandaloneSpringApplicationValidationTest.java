package io.devscope.spring.boot.autoconfigure;

import io.devscope.api.capture.BundleAdmissionReceipt;
import io.devscope.api.capture.BundleLifecycleEvent;
import io.devscope.api.capture.DevScopeClient;
import io.devscope.api.invariant.ConsistencyModel;
import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.Severity;
import io.devscope.invariants.engine.DefaultInvariantRegistry;
import io.devscope.invariants.families.StateTransitionInvariant;
import io.devscope.invariants.investigation.InvestigationRequest;
import io.devscope.invariants.investigation.InvestigationResult;
import io.devscope.invariants.investigation.InvestigationService;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAopAndAsyncAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeTransactionAutoConfiguration;
import io.devscope.spring.boot.autoconfigure.config.DevScopeWebAutoConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Validates the documented integration from an ordinary, isolated Spring Boot application.
 */
class StandaloneSpringApplicationValidationTest {

    @TempDir
    Path storageDirectory;

    @Test
    void capturesPersistsInvestigatesAndReplaysAcrossApplicationRestart() throws Exception {
        String validBundleId;
        String invalidBundleId;
        try (ConfigurableApplicationContext context = startApplication()) {
            DevScopeClient client = context.getBean(DevScopeClient.class);
            InvestigationService investigations = context.getBean(InvestigationService.class);
            assertThat(client.isEnabled()).isTrue();

            LifecycleProbe lifecycle = new LifecycleProbe();
            client.addBundleLifecycleListener(lifecycle::accept);

            BundleAdmissionReceipt valid = recordTransition(client, "order-valid", "CREATED", "PAID");
            BundleAdmissionReceipt invalid = recordTransition(client, "order-invalid", "CREATED", "SHIPPED");

            assertThat(valid.status()).isEqualTo(BundleAdmissionReceipt.Status.ACCEPTED);
            assertThat(invalid.status()).isEqualTo(BundleAdmissionReceipt.Status.ACCEPTED);
            validBundleId = valid.bundleId().orElseThrow();
            invalidBundleId = invalid.bundleId().orElseThrow();

            // ACCEPTED is an admission receipt only. Investigation is attempted after PERSISTED.
            lifecycle.await(validBundleId, BundleLifecycleEvent.Phase.PERSISTED);
            lifecycle.await(invalidBundleId, BundleLifecycleEvent.Phase.PERSISTED);
            assertThat(lifecycle.phases(validBundleId)).containsExactly(
                BundleLifecycleEvent.Phase.ACCEPTED, BundleLifecycleEvent.Phase.PERSISTED);
            assertThat(lifecycle.phases(invalidBundleId)).containsExactly(
                BundleLifecycleEvent.Phase.ACCEPTED, BundleLifecycleEvent.Phase.PERSISTED);

            InvestigationResult validResult = investigations.investigate(
                InvestigationRequest.byBundleId(validBundleId, EnvironmentScope.PRODUCTION_SAFE));
            assertThat(validResult.outcome()).isEqualTo(InvestigationResult.Outcome.FOUND);
            assertThat(validResult.evaluation().orElseThrow().aggregateStatus())
                .isEqualTo(EvaluationStatus.SATISFIED);
            assertThat(validResult.report()).hasValueSatisfying(report -> assertThat(report)
                .contains("Finding status: OBSERVED_ONLY", "verdict=SATISFIED")
                .doesNotContain("verdict=VIOLATED"));

            InvestigationResult invalidResult = investigations.investigate(
                InvestigationRequest.byBundleId(invalidBundleId, EnvironmentScope.PRODUCTION_SAFE));
            assertThat(invalidResult.outcome()).isEqualTo(InvestigationResult.Outcome.FOUND);
            assertThat(invalidResult.evaluation().orElseThrow().aggregateStatus())
                .isEqualTo(EvaluationStatus.VIOLATED);
            assertThat(invalidResult.report()).hasValueSatisfying(report -> assertThat(report)
                .contains("verdict=VIOLATED", "entity: order/order-invalid", "operation: workflow.advance")
                .contains("Root cause is undetermined"));
        }

        // The same persisted IDs remain usable after the application-managed store is reopened.
        try (ConfigurableApplicationContext restarted = startApplication()) {
            InvestigationService investigations = restarted.getBean(InvestigationService.class);
            InvestigationResult replayed = investigations.investigate(
                InvestigationRequest.byBundleId(invalidBundleId, EnvironmentScope.PRODUCTION_SAFE));
            assertThat(replayed.outcome()).isEqualTo(InvestigationResult.Outcome.FOUND);
            assertThat(replayed.evaluation().orElseThrow().aggregateStatus())
                .isEqualTo(EvaluationStatus.VIOLATED);
            assertThat(replayed.report()).hasValueSatisfying(report -> assertThat(report)
                .contains("verdict=VIOLATED", "entity: order/order-invalid", "operation: workflow.advance"));
        }
    }

    private BundleAdmissionReceipt recordTransition(
        DevScopeClient client,
        String orderId,
        String from,
        String to
    ) throws Exception {
        return client.stateChange()
            .entityType("order")
            .entityId(orderId)
            .previousState(from)
            .newState(to)
            .operation("workflow.advance")
            .recordWithReceipt()
            .toCompletableFuture()
            .get(5, TimeUnit.SECONDS);
    }

    private ConfigurableApplicationContext startApplication() {
        return new SpringApplicationBuilder(StandaloneApplication.class)
            .web(WebApplicationType.NONE)
            .properties(
                "devscope.enabled=true",
                "devscope.mode=DEVELOPMENT",
                "devscope.service.name=standalone-orders",
                "devscope.service.environment=local",
                "devscope.storage.directory=" + storageDirectory,
                "devscope.shutdown.flush-timeout=2s"
            )
            .run();
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({
        DevScopeAutoConfiguration.class,
        DevScopeWebAutoConfiguration.class,
        DevScopeTransactionAutoConfiguration.class,
        DevScopeAopAndAsyncAutoConfiguration.class
    })
    static class StandaloneApplication {
        @Bean
        DefaultInvariantRegistry invariantRegistry() {
            DefaultInvariantRegistry registry = new DefaultInvariantRegistry();
            registry.register(StateTransitionInvariant.builder()
                .id("order.transitions")
                .version("1")
                .description("Orders may transition only through the approved lifecycle")
                .metadata(new InvariantMetadata(
                    "standalone-order",
                    Severity.ERROR,
                    Set.of(EnvironmentScope.PRODUCTION_SAFE),
                    ConsistencyModel.IMMEDIATE,
                    Optional.empty()))
                .entityType("order")
                .allowedTransitions(Set.of(
                    new StateTransitionInvariant.TransitionPair("CREATED", "PAID"),
                    new StateTransitionInvariant.TransitionPair("PAID", "SHIPPED")))
                .boundary(EvaluationBoundary.IMMEDIATE_EVENT)
                .build());
            return registry;
        }
    }

    private static final class LifecycleProbe {
        private final List<BundleLifecycleEvent> events = new ArrayList<>();

        synchronized void accept(BundleLifecycleEvent event) {
            events.add(event);
            notifyAll();
        }

        synchronized void await(String bundleId, BundleLifecycleEvent.Phase phase) throws InterruptedException {
            long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
            while (!phases(bundleId).contains(phase)) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new AssertionError("Timed out waiting for " + phase + " for " + bundleId);
                }
                wait(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(remaining)));
            }
        }

        synchronized List<BundleLifecycleEvent.Phase> phases(String bundleId) {
            return events.stream()
                .filter(event -> event.bundleId().equals(bundleId))
                .map(BundleLifecycleEvent::phase)
                .toList();
        }
    }
}
