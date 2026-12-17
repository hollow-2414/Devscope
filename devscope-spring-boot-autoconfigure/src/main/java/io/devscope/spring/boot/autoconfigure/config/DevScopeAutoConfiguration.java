package io.devscope.spring.boot.autoconfigure.config;

import io.devscope.api.capture.DevScopeClient;
import io.devscope.core.id.IdGenerator;
import io.devscope.core.id.UuidIdGenerator;
import io.devscope.core.privacy.AttributeAllowlist;
import io.devscope.core.privacy.DefaultRedactionPolicy;
import io.devscope.core.privacy.HmacIdentifierTokenizer;
import io.devscope.core.privacy.IdentifierTokenizer;
import io.devscope.core.privacy.RedactionAction;
import io.devscope.core.privacy.RedactionPolicy;
import io.devscope.core.time.EvidenceClock;
import io.devscope.core.time.SystemEvidenceClock;
import io.devscope.invariants.engine.EvaluationEngineConfig;
import io.devscope.invariants.engine.InvariantEngine;
import io.devscope.api.invariant.InvariantRegistry;
import io.devscope.invariants.investigation.InvestigationEvidenceSource;
import io.devscope.invariants.investigation.InvestigationService;
import io.devscope.spring.boot.autoconfigure.capture.AsyncBatchingEvidenceCollector;
import io.devscope.spring.boot.autoconfigure.capture.CollectorHealthMetrics;
import io.devscope.spring.boot.autoconfigure.capture.DefaultDevScopeClient;
import io.devscope.spring.boot.autoconfigure.capture.AutomaticWorkflowEvaluationHandler;
import io.devscope.spring.boot.autoconfigure.capture.WorkflowEvaluationHandler;
import io.devscope.storage.bundle.LocalEvidenceStore;
import io.devscope.storage.query.EvidenceBundleCatalog;
import io.devscope.storage.config.PlatformStoragePathProvider;
import io.devscope.storage.config.StorageConfig;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;
import java.util.Base64;
import java.util.Set;

/**
 * Spring Boot auto-configuration for DevScope local-first runtime capture.
 * Defaults to a zero-overhead no-op {@link DevScopeClient} unless {@code devscope.enabled=true}
 * and {@code devscope.mode != DISABLED}.
 */
@AutoConfiguration
@EnableConfigurationProperties(DevScopeProperties.class)
public class DevScopeAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(DevScopeClient.class)
    public DevScopeClient noOpDevScopeClient() {
        return DevScopeClient.noOp();
    }

    @Configuration(proxyBeanMethods = false)
    @Conditional(DevScopeEnabledCondition.class)
    static class ActiveCaptureConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public EvidenceClock devScopeEvidenceClock() {
            return new SystemEvidenceClock();
        }

        @Bean
        @ConditionalOnMissingBean
        public IdGenerator devScopeIdGenerator() {
            return new UuidIdGenerator();
        }

        @Bean
        @ConditionalOnMissingBean
        public CollectorHealthMetrics devScopeCollectorHealthMetrics() {
            return new CollectorHealthMetrics();
        }

        @Bean
        @ConditionalOnMissingBean
        public IdentifierTokenizer devScopeIdentifierTokenizer(DevScopeProperties properties) {
            String keyB64 = properties.getPrivacy().getHmacKeyBase64();
            if (keyB64 == null || keyB64.isBlank()) {
                return null;
            }
            byte[] keyBytes = Base64.getDecoder().decode(keyB64);
            return new HmacIdentifierTokenizer(keyBytes);
        }

        @Bean
        @ConditionalOnMissingBean
        public RedactionPolicy devScopeRedactionPolicy(
            DevScopeProperties properties,
            ObjectProvider<IdentifierTokenizer> tokenizerProvider
        ) {
            AttributeAllowlist allowlist = new AttributeAllowlist(properties.getPrivacy().getAllowlistedAttributes());
            Set<String> tokenizedKeys = properties.getPrivacy().getTokenizedKeys();
            IdentifierTokenizer tokenizer = tokenizerProvider.getIfAvailable();
            int maxLen = properties.getCapture().getMaxAttributeStringLength();

            if (!tokenizedKeys.isEmpty() && tokenizer == null) {
                if (properties.isStrictTestMode()) {
                    throw new IllegalStateException(
                        "Tokenized keys configured without an HMAC IdentifierTokenizer"
                    );
                }
                // Never store raw values when tokenization is configured without a key: omit tokenized keys
                RedactionPolicy base = new DefaultRedactionPolicy(allowlist, Set.of(), null, maxLen);
                return (key, rawValue) -> tokenizedKeys.contains(key)
                    ? new RedactionPolicy.RedactionOutcome(RedactionAction.REDACTED_SENSITIVE_KEY, DefaultRedactionPolicy.REDACTED_MARKER)
                    : base.evaluateAttribute(key, rawValue);
            }

            return new DefaultRedactionPolicy(allowlist, tokenizedKeys, tokenizer, maxLen);
        }

        @Bean(destroyMethod = "close")
        @ConditionalOnMissingBean
        public LocalEvidenceStore devScopeLocalEvidenceStore(
            DevScopeProperties properties,
            EvidenceClock clock
        ) throws Exception {
            Path baseDir = properties.getStorage().getDirectory() != null
                ? properties.getStorage().getDirectory()
                : PlatformStoragePathProvider.defaultBaseDirectory();
            StorageConfig storageConfig = StorageConfig.builder(baseDir)
                .maxSegmentSizeBytes(properties.getStorage().getMaxSegmentSizeBytes())
                .maxTotalBytes(properties.getStorage().getMaxTotalBytes())
                .maxAge(properties.getStorage().getMaxAge())
                .maxWriteQueueCapacity(properties.getStorage().getWriteQueueCapacity())
                .maxWriteQueueEvents(properties.getStorage().getWriteQueueEvents())
                .writeBatchSize(properties.getStorage().getWriteBatchSize())
                .syncMode(properties.getStorage().getSyncMode())
                .shutdownFlushTimeout(properties.getShutdown().getFlushTimeout())
                .build();
            return LocalEvidenceStore.open(storageConfig, clock);
        }

        @Bean
        @ConditionalOnBean(LocalEvidenceStore.class)
        @ConditionalOnMissingBean(EvidenceBundleCatalog.class)
        public EvidenceBundleCatalog devScopeEvidenceBundleCatalog(LocalEvidenceStore store) {
            return store.bundleCatalog();
        }

        @Bean
        @ConditionalOnMissingBean
        public InvariantEngine devScopeInvariantEngine(EvidenceClock clock, IdGenerator idGenerator) {
            return new InvariantEngine(EvaluationEngineConfig.defaults(), clock, idGenerator);
        }

        @Bean
        @ConditionalOnBean({LocalEvidenceStore.class, InvariantRegistry.class, InvariantEngine.class})
        @ConditionalOnMissingBean(InvestigationService.class)
        public InvestigationService devScopeInvestigationService(
            LocalEvidenceStore store,
            InvariantRegistry registry,
            InvariantEngine engine
        ) {
            InvestigationEvidenceSource source = bundleId ->
                new InvestigationEvidenceSource.Replay(
                    store.replayBundle(bundleId),
                    store.recoveryWarnings().stream().map(Object::toString).toList()
                );
            return new InvestigationService(source, registry, engine);
        }

        @Bean(destroyMethod = "")
        @ConditionalOnBean(InvestigationService.class)
        @ConditionalOnMissingBean(WorkflowEvaluationHandler.class)
        public WorkflowEvaluationHandler devScopeAutomaticWorkflowEvaluationHandler(
            InvestigationService investigations
        ) {
            return new AutomaticWorkflowEvaluationHandler(investigations);
        }

        @Bean
        @ConditionalOnMissingBean
        public AsyncBatchingEvidenceCollector devScopeAsyncCollector(
            DevScopeProperties properties,
            LocalEvidenceStore store,
            EvidenceClock clock,
            IdGenerator idGenerator,
            CollectorHealthMetrics metrics
        ) {
            return new AsyncBatchingEvidenceCollector(
                properties.getCapture().getMaxQueueSize(),
                properties.getCapture().getMaxBatchSize(),
                properties.getCapture().getFlushInterval(),
                properties.getShutdown().getFlushTimeout(),
                store,
                clock,
                idGenerator,
                metrics
            );
        }

        @Bean
        @ConditionalOnMissingBean(DevScopeClient.class)
        public DefaultDevScopeClient devScopeClient(
            DevScopeProperties properties,
            AsyncBatchingEvidenceCollector collector,
            RedactionPolicy redactionPolicy,
            ObjectProvider<IdentifierTokenizer> tokenizerProvider,
            EvidenceClock clock,
            IdGenerator idGenerator,
            ObjectProvider<WorkflowEvaluationHandler> workflowEvaluationHandler
        ) {
            return new DefaultDevScopeClient(
                properties,
                collector,
                redactionPolicy,
                tokenizerProvider.getIfAvailable(),
                clock,
                idGenerator,
                idGenerator.newEventId(),
                workflowEvaluationHandler.getIfAvailable()
            );
        }
    }
}
