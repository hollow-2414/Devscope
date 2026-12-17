package io.devscope.samples.orders;

import io.devscope.api.capture.BundleAdmissionReceipt;
import io.devscope.api.capture.BundleLifecycleEvent;
import io.devscope.api.capture.DevScopeClient;
import io.devscope.api.capture.WorkflowScope;
import io.devscope.api.invariant.ConsistencyModel;
import io.devscope.api.invariant.EnvironmentScope;
import io.devscope.api.invariant.EvaluationBoundary;
import io.devscope.api.invariant.EvaluationStatus;
import io.devscope.api.invariant.InvariantMetadata;
import io.devscope.api.invariant.Severity;
import io.devscope.invariants.engine.DefaultInvariantRegistry;
import io.devscope.invariants.families.StateTransitionInvariant;
import io.devscope.invariants.families.CounterReconciliationInvariant;
import io.devscope.invariants.investigation.InvestigationRequest;
import io.devscope.invariants.investigation.InvestigationResult;
import io.devscope.invariants.investigation.InvestigationService;
import io.devscope.storage.query.BundleCatalogPage;
import io.devscope.storage.query.BundleCatalogRequest;
import io.devscope.storage.query.BundleSummary;
import io.devscope.storage.query.EvidenceBundleCatalog;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.TimeUnit;
import java.io.IOException;

@SpringBootApplication
public class StandaloneOrdersApplication {

    public static void main(String[] args) {
        var context = SpringApplication.run(StandaloneOrdersApplication.class, args);
        int exitCode = SpringApplication.exit(context);
        System.exit(exitCode);
    }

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
        registry.register(CounterReconciliationInvariant.builder()
            .id("order.item-count")
            .version("1")
            .description("Stored item count equals the complete item population")
            .metadata(new InvariantMetadata(
                "orders", Severity.ERROR,
                Set.of(EnvironmentScope.PRODUCTION_SAFE),
                ConsistencyModel.IMMEDIATE, Optional.empty()))
            .parentEntityType("order")
            .storedCounterAttribute("item_count")
            .populationKeyAttribute("order_id")
            .expectedChildCountAttribute("expected_items")
            .childEntityType("order_item")
            .aggregation(CounterReconciliationInvariant.Aggregation.COUNT)
            .boundary(EvaluationBoundary.BUNDLE_WINDOW)
            .build());
        return registry;
    }

    @Bean
    LifecycleSignals lifecycleSignals(DevScopeClient client) {
        LifecycleSignals signals = new LifecycleSignals();
        client.addBundleLifecycleListener(signals::accept);
        return signals;
    }

    @Bean
    CommandLineRunner sampleRunner(
        DevScopeClient client,
        EvidenceBundleCatalog catalog,
        InvestigationService investigations,
        LifecycleSignals lifecycleSignals,
        org.springframework.boot.ApplicationArguments arguments
    ) {
        return ignored -> {
            if (arguments.containsOption("devscope.sample.automatic")) {
                CompletionStage<BundleLifecycleEvent> automaticPersisted = lifecycleSignals.nextPersisted();
                runAutomaticMismatch(client);
                BundleLifecycleEvent event = awaitPersisted(automaticPersisted, "automatic workflow");
                InvestigationResult result = investigateOnApplicationExecutor(
                    investigations, event.bundleId());
                BundleSummary summary = catalog.list(BundleCatalogRequest.firstPage(100)).bundles().stream()
                    .filter(candidate -> candidate.bundleId().equals(event.bundleId()))
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("Persisted automatic bundle is not in catalog"));
                printResult("automatic order-count mismatch", summary, result);
                return;
            }
            Map<String, String> labels = new java.util.LinkedHashMap<>();
            if (!arguments.containsOption("devscope.sample.replay-id")) {
                BundleAdmissionReceipt validPaid = recordTransition(client, "order-valid", "CREATED", "PAID");
                BundleAdmissionReceipt validShipped = recordTransition(client, "order-valid", "PAID", "SHIPPED");
                BundleAdmissionReceipt invalid = recordTransition(client, "order-invalid", "CREATED", "SHIPPED");
                List<BundleAdmissionReceipt> receipts = List.of(validPaid, validShipped, invalid);
                receipts.forEach(receipt -> {
                    if (receipt.status() != BundleAdmissionReceipt.Status.ACCEPTED) {
                        throw new IllegalStateException("Bundle admission failed: " + receipt.status());
                    }
                    System.out.println("ACCEPTED bundle " + receipt.bundleId().orElseThrow());
                });

                receipts.forEach(receipt -> awaitPersisted(
                    lifecycleSignals.persisted(receipt.bundleId().orElseThrow()),
                    receipt.bundleId().orElseThrow()));
                labels.put(validPaid.bundleId().orElseThrow(),
                    "valid transition CREATED -> PAID (individually valid bundle)");
                labels.put(validShipped.bundleId().orElseThrow(),
                    "valid transition PAID -> SHIPPED (individually valid bundle)");
                labels.put(invalid.bundleId().orElseThrow(), "invalid CREATED -> SHIPPED");
            }

            List<BundleSummary> bundles = listCatalog(catalog);
            printCatalog(bundles);
            List<BundleSummary> selected = selectBundles(arguments, bundles);
            if (selected.isEmpty()) {
                throw new IllegalArgumentException(
                    "Explicit selection required: use --devscope.sample.select-all, "
                        + "--devscope.sample.select-index=N, or --devscope.sample.bundle-id=ID");
            }
            for (BundleSummary summary : selected) {
                String label = labels.getOrDefault(summary.bundleId(), "explicit catalog selection");
                InvestigationResult result = investigateOnApplicationExecutor(
                    investigations, summary.bundleId());
                printResult(label, summary, result);
            }
        };
    }

    private static void runAutomaticMismatch(DevScopeClient client) {
        try (WorkflowScope workflow = client.beginWorkflow("order.finalize")) {
            workflow.stateChange()
                .entityType("order").entityId("order-42").operation("order.finalize")
                .previousState("CREATED").newState("PAID")
                .attribute("item_count", 3L)
                .attribute("order_id", "order-42")
                .attribute("expected_items", 2L)
                .record();
            workflow.stateChange()
                .entityType("order_item").entityId("item-1").operation("order.item.observe")
                .attribute("order_id", "order-42").record();
            workflow.stateChange()
                .entityType("order_item").entityId("item-2").operation("order.item.observe")
                .attribute("order_id", "order-42").record();
            workflow.complete();
            if (!workflow.isComplete()) {
                throw new IllegalStateException("Automatic workflow scope was not admitted");
            }
        }
        System.out.println("Submitted automatic order-count validation workflow; awaiting the bounded evaluator.");
    }

    private static List<BundleSummary> listCatalog(EvidenceBundleCatalog catalog) throws IOException {
        try {
            return listCatalogPages(catalog);
        } catch (IOException ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("Stale bundle catalog cursor")) {
                System.out.println("Catalog cursor became stale; restarting pagination.");
                return listCatalogPages(catalog);
            }
            throw ex;
        }
    }

    private static List<BundleSummary> listCatalogPages(EvidenceBundleCatalog catalog) throws IOException {
        List<BundleSummary> bundles = new ArrayList<>();
        // The sample has fewer than the catalog's bounded page maximum. This avoids forcing a
        // continuation for the demonstration while retaining explicit stale-cursor handling.
        BundleCatalogPage page = catalog.list(BundleCatalogRequest.firstPage(100));
        bundles.addAll(page.bundles());
        while (page.hasMore()) {
            page = catalog.list(new BundleCatalogRequest(100, page.nextCursor()));
            bundles.addAll(page.bundles());
        }
        return List.copyOf(bundles);
    }

    private static List<BundleSummary> selectBundles(
        org.springframework.boot.ApplicationArguments arguments,
        List<BundleSummary> bundles
    ) {
        if (arguments.containsOption("devscope.sample.select-all")) {
            return bundles;
        }
        String id = option(arguments, "devscope.sample.bundle-id");
        String legacyId = option(arguments, "devscope.sample.replay-id");
        if (id != null && legacyId != null) {
            throw new IllegalArgumentException("Choose only one explicit bundle ID option");
        }
        if (id == null) id = legacyId;
        if (id != null) {
            String selectedId = id;
            return bundles.stream().filter(summary -> summary.bundleId().equals(selectedId)).toList();
        }
        String index = option(arguments, "devscope.sample.select-index");
        if (index == null) return List.of();
        try {
            int oneBased = Integer.parseInt(index);
            if (oneBased < 1 || oneBased > bundles.size()) throw new NumberFormatException();
            return List.of(bundles.get(oneBased - 1));
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Catalog selection index must identify a listed bundle", ex);
        }
    }

    private static String option(org.springframework.boot.ApplicationArguments arguments, String name) {
        List<String> values = arguments.getOptionValues(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    private static void printCatalog(List<BundleSummary> bundles) {
        System.out.println("--- persisted bundle catalog ---");
        for (int i = 0; i < bundles.size(); i++) {
            BundleSummary summary = bundles.get(i);
            String count = summary.eventCount().isPresent()
                ? Integer.toString(summary.eventCount().getAsInt()) : "unknown";
            System.out.println((i + 1) + ". bundleId=" + summary.bundleId()
                + ", createdAt=" + summary.createdAt()
                + ", schemaVersion=" + summary.schemaVersion()
                + ", eventCount=" + count
                + ", availability=" + summary.availability()
                + ", completeness=" + summary.persistedCompleteness());
        }
    }

    private static BundleAdmissionReceipt recordTransition(
        DevScopeClient client, String orderId, String from, String to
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

    private static BundleLifecycleEvent awaitPersisted(
        CompletionStage<BundleLifecycleEvent> persisted, String bundleId
    ) {
        try {
            BundleLifecycleEvent event = persisted.toCompletableFuture().get(5, TimeUnit.SECONDS);
            if ((bundleId != null && !"automatic workflow".equals(bundleId)
                    && !event.bundleId().equals(bundleId))
                || event.phase() != BundleLifecycleEvent.Phase.PERSISTED) {
                throw new IllegalStateException("Unexpected lifecycle event for bundle " + bundleId);
            }
            return event;
        } catch (TimeoutException ex) {
            throw new IllegalStateException(
                "Timed out waiting for PERSISTED lifecycle notification for bundle " + bundleId, ex);
        } catch (Exception ex) {
            throw new IllegalStateException("Bundle " + bundleId + " was not persisted", ex);
        }
    }

    private static InvestigationResult investigateOnApplicationExecutor(
        InvestigationService investigations, String bundleId
    ) throws Exception {
        return runOnApplicationExecutor(bundleId, () -> investigations.investigate(
            InvestigationRequest.byBundleId(bundleId, EnvironmentScope.PRODUCTION_SAFE)));
    }

    private static InvestigationResult runOnApplicationExecutor(
        String bundleId, Callable<InvestigationResult> investigation
    ) throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "standalone-orders-investigator");
            thread.setDaemon(true);
            return thread;
        });
        try {
            Future<InvestigationResult> future = executor.submit(investigation);
            try {
                return future.get(10, TimeUnit.SECONDS);
            } catch (TimeoutException ex) {
                throw new IllegalStateException(
                    "Timed out running investigation for bundle " + bundleId, ex);
            } catch (ExecutionException ex) {
                throw new IllegalStateException(
                    "Investigation failed for bundle " + bundleId, ex.getCause());
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static void printResult(String label, BundleSummary bundleSummary, InvestigationResult result) {
        System.out.println("--- " + label + " ---");
        System.out.println("bundleId=" + bundleSummary.bundleId());
        System.out.println("availability=" + bundleSummary.availability());
        System.out.println("outcome=" + result.outcome());
        result.evaluation().ifPresent(summary ->
            System.out.println("evaluation=" + summary.aggregateStatus()));
        result.projection().ifPresent(projection ->
            System.out.println("projectionStatus=" + projection.status()));
        result.completeness().ifPresent(completeness ->
            System.out.println("investigationCompleteness=" + completeness));
        System.out.println(result.report().orElse("No report: " + result.failure().orElse("unknown failure")));
    }

    static final class LifecycleSignals {
        private final ConcurrentHashMap<String, CompletableFuture<BundleLifecycleEvent>> persisted =
            new ConcurrentHashMap<>();
        private final java.util.concurrent.CopyOnWriteArrayList<CompletableFuture<BundleLifecycleEvent>> nextSignals =
            new java.util.concurrent.CopyOnWriteArrayList<>();

        void accept(BundleLifecycleEvent event) {
            if (event.phase() == BundleLifecycleEvent.Phase.PERSISTED) {
                persisted.computeIfAbsent(event.bundleId(), ignored -> new CompletableFuture<>()).complete(event);
                nextSignals.forEach(signal -> signal.complete(event));
                nextSignals.clear();
            } else if (event.phase() == BundleLifecycleEvent.Phase.FAILED
                || event.phase() == BundleLifecycleEvent.Phase.DROPPED) {
                persisted.computeIfAbsent(event.bundleId(), ignored -> new CompletableFuture<>())
                    .completeExceptionally(new IllegalStateException(
                        "Bundle " + event.bundleId() + " is unavailable: " + event.phase()));
            }
        }

        CompletionStage<BundleLifecycleEvent> persisted(String bundleId) {
            return persisted.computeIfAbsent(bundleId, ignored -> new CompletableFuture<>());
        }

        CompletionStage<BundleLifecycleEvent> nextPersisted() {
            CompletableFuture<BundleLifecycleEvent> signal = new CompletableFuture<>();
            nextSignals.add(signal);
            return signal;
        }
    }
}
