package io.devscope.spring.boot.autoconfigure.config;

import io.devscope.storage.config.SyncMode;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Configuration properties for DevScope Spring Boot runtime capture.
 * Defaults are conservative and fail-open with raw bodies/bind values disabled.
 */
@ConfigurationProperties(prefix = "devscope")
public class DevScopeProperties {

    private boolean enabled = false;
    private CaptureMode mode = CaptureMode.DEVELOPMENT;
    private boolean strictTestMode = false;

    private final Service service = new Service();
    private final Capture capture = new Capture();
    private final Privacy privacy = new Privacy();
    private final Storage storage = new Storage();
    private final Shutdown shutdown = new Shutdown();

    public boolean isEnabled() {
        return enabled && mode != CaptureMode.DISABLED;
    }

    public boolean getEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public CaptureMode getMode() {
        return mode;
    }

    public void setMode(CaptureMode mode) {
        this.mode = mode;
    }

    public boolean isStrictTestMode() {
        return strictTestMode;
    }

    public void setStrictTestMode(boolean strictTestMode) {
        this.strictTestMode = strictTestMode;
    }

    public Service getService() {
        return service;
    }

    public Capture getCapture() {
        return capture;
    }

    public Privacy getPrivacy() {
        return privacy;
    }

    public Storage getStorage() {
        return storage;
    }

    public Shutdown getShutdown() {
        return shutdown;
    }

    public static class Service {
        private String name = "spring-application";
        private String environment = "local";
        private String version;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getEnvironment() {
            return environment;
        }

        public void setEnvironment(String environment) {
            this.environment = environment;
        }

        public String getVersion() {
            return version;
        }

        public void setVersion(String version) {
            this.version = version;
        }
    }

    public static class Capture {
        private int maxQueueSize = 8192;
        private int maxBatchSize = 256;
        private Duration flushInterval = Duration.ofMillis(200);
        private int maxAttributeStringLength = 512;
        private String correlationHeader = "X-Correlation-Id";
        private boolean includeRequestBodies = false;
        private boolean includeResponseBodies = false;
        private boolean includeSqlBindValues = false;
        private boolean includeMessageBodies = false;
        private final Jdbc jdbc = new Jdbc();
        private final Kafka kafka = new Kafka();

        public int getMaxQueueSize() {
            return maxQueueSize;
        }

        public void setMaxQueueSize(int maxQueueSize) {
            this.maxQueueSize = maxQueueSize;
        }

        public int getMaxBatchSize() {
            return maxBatchSize;
        }

        public void setMaxBatchSize(int maxBatchSize) {
            this.maxBatchSize = maxBatchSize;
        }

        public Duration getFlushInterval() {
            return flushInterval;
        }

        public void setFlushInterval(Duration flushInterval) {
            this.flushInterval = flushInterval;
        }

        public int getMaxAttributeStringLength() {
            return maxAttributeStringLength;
        }

        public void setMaxAttributeStringLength(int maxAttributeStringLength) {
            this.maxAttributeStringLength = maxAttributeStringLength;
        }

        public String getCorrelationHeader() {
            return correlationHeader;
        }

        public void setCorrelationHeader(String correlationHeader) {
            this.correlationHeader = correlationHeader;
        }

        public boolean isIncludeRequestBodies() {
            return includeRequestBodies;
        }

        public void setIncludeRequestBodies(boolean includeRequestBodies) {
            this.includeRequestBodies = includeRequestBodies;
        }

        public boolean isIncludeResponseBodies() {
            return includeResponseBodies;
        }

        public void setIncludeResponseBodies(boolean includeResponseBodies) {
            this.includeResponseBodies = includeResponseBodies;
        }

        public boolean isIncludeSqlBindValues() {
            return includeSqlBindValues;
        }

        public void setIncludeSqlBindValues(boolean includeSqlBindValues) {
            this.includeSqlBindValues = includeSqlBindValues;
        }

        public boolean isIncludeMessageBodies() {
            return includeMessageBodies;
        }

        public void setIncludeMessageBodies(boolean includeMessageBodies) {
            this.includeMessageBodies = includeMessageBodies;
        }

        public Jdbc getJdbc() {
            return jdbc;
        }

        public Kafka getKafka() {
            return kafka;
        }

        public static class Jdbc {
            private boolean enabled = false;
            private int maxSqlTextLength = 4096;
            private boolean captureBatchSummary = true;
            private Set<String> dataSourceBeans = new LinkedHashSet<>();

            public boolean isEnabled() { return enabled; }
            public void setEnabled(boolean enabled) { this.enabled = enabled; }
            public int getMaxSqlTextLength() { return maxSqlTextLength; }
            public void setMaxSqlTextLength(int maxSqlTextLength) {
                if (maxSqlTextLength <= 0) throw new IllegalArgumentException("maxSqlTextLength must be > 0");
                this.maxSqlTextLength = maxSqlTextLength;
            }
            public boolean isCaptureBatchSummary() { return captureBatchSummary; }
            public void setCaptureBatchSummary(boolean captureBatchSummary) { this.captureBatchSummary = captureBatchSummary; }
            public Set<String> getDataSourceBeans() { return dataSourceBeans; }
            public void setDataSourceBeans(Set<String> dataSourceBeans) {
                if (dataSourceBeans != null && dataSourceBeans.stream().anyMatch(name -> name == null || name.isBlank())) {
                    throw new IllegalArgumentException("dataSourceBeans must not contain blank names");
                }
                this.dataSourceBeans = dataSourceBeans == null ? new LinkedHashSet<>() : new LinkedHashSet<>(dataSourceBeans);
            }
        }

        public static class Kafka {
            private boolean enabled = false;
            private int maxMetadataStringLength = 256;
            private String messageIdHeader = "devscope-message-id";
            private Set<String> producerTemplateBeans = new LinkedHashSet<>();
            private Set<String> listenerBeans = new LinkedHashSet<>();

            public boolean isEnabled() { return enabled; }
            public void setEnabled(boolean enabled) { this.enabled = enabled; }
            public int getMaxMetadataStringLength() { return maxMetadataStringLength; }
            public void setMaxMetadataStringLength(int value) {
                if (value <= 0) throw new IllegalArgumentException("maxMetadataStringLength must be > 0");
                this.maxMetadataStringLength = value;
            }
            public String getMessageIdHeader() { return messageIdHeader; }
            public void setMessageIdHeader(String value) {
                if (value == null || value.isBlank()) throw new IllegalArgumentException("messageIdHeader must not be blank");
                this.messageIdHeader = value;
            }
            public Set<String> getProducerTemplateBeans() { return producerTemplateBeans; }
            public void setProducerTemplateBeans(Set<String> values) {
                this.producerTemplateBeans = values == null ? new LinkedHashSet<>() : new LinkedHashSet<>(values);
            }
            public Set<String> getListenerBeans() { return listenerBeans; }
            public void setListenerBeans(Set<String> values) {
                this.listenerBeans = values == null ? new LinkedHashSet<>() : new LinkedHashSet<>(values);
            }
        }
    }

    public static class Privacy {
        private Set<String> allowlistedAttributes = new LinkedHashSet<>(Set.of(
            "http.request.method",
            "http.route",
            "http.response.status_code",
            "previousState",
            "newState",
            "exceptionFlag",
            "exception.type",
            "duration.nanos",
            "async.phase",
            "async.handoff.id",
            "async.transaction.context",
            "db.statement.fingerprint",
            "db.operation",
            "db.batch.size",
            "db.connection.mode",
            "messaging.system",
            "messaging.phase",
            "messaging.destination",
            "messaging.partition",
            "messaging.offset",
            "messaging.batch.size",
            "messaging.delivery.attempt",
            "messaging.redelivered",
            "messaging.ack",
            "messaging.message.id",
            "messaging.exception.type",
            "messaging.duration.nanos"
        ));
        private Set<String> tokenizedKeys = new LinkedHashSet<>();
        private boolean tokenizeEntityId = false;
        private String hmacKeyBase64;

        public Set<String> getAllowlistedAttributes() {
            return allowlistedAttributes;
        }

        public void setAllowlistedAttributes(Set<String> allowlistedAttributes) {
            this.allowlistedAttributes = allowlistedAttributes;
        }

        public Set<String> getTokenizedKeys() {
            return tokenizedKeys;
        }

        public void setTokenizedKeys(Set<String> tokenizedKeys) {
            this.tokenizedKeys = tokenizedKeys;
        }

        public boolean isTokenizeEntityId() {
            return tokenizeEntityId;
        }

        public void setTokenizeEntityId(boolean tokenizeEntityId) {
            this.tokenizeEntityId = tokenizeEntityId;
        }

        public String getHmacKeyBase64() {
            return hmacKeyBase64;
        }

        public void setHmacKeyBase64(String hmacKeyBase64) {
            this.hmacKeyBase64 = hmacKeyBase64;
        }
    }

    public static class Storage {
        private Path directory;
        private long maxTotalBytes = 512L * 1024L * 1024L;
        private long maxSegmentSizeBytes = 16L * 1024L * 1024L;
        private Duration maxAge = Duration.ofHours(24);
        private int writeQueueCapacity = 256;
        private int writeQueueEvents = 16_384;
        private int writeBatchSize = 256;
        private SyncMode syncMode = SyncMode.BATCH_FLUSH;

        public Path getDirectory() {
            return directory;
        }

        public void setDirectory(Path directory) {
            this.directory = directory;
        }

        public long getMaxTotalBytes() {
            return maxTotalBytes;
        }

        public void setMaxTotalBytes(long maxTotalBytes) {
            this.maxTotalBytes = maxTotalBytes;
        }

        public long getMaxSegmentSizeBytes() {
            return maxSegmentSizeBytes;
        }

        public void setMaxSegmentSizeBytes(long maxSegmentSizeBytes) {
            this.maxSegmentSizeBytes = maxSegmentSizeBytes;
        }

        public Duration getMaxAge() {
            return maxAge;
        }

        public void setMaxAge(Duration maxAge) {
            this.maxAge = maxAge;
        }

        public int getWriteQueueCapacity() {
            return writeQueueCapacity;
        }

        public void setWriteQueueCapacity(int writeQueueCapacity) {
            this.writeQueueCapacity = writeQueueCapacity;
        }

        public int getWriteQueueEvents() {
            return writeQueueEvents;
        }

        public void setWriteQueueEvents(int writeQueueEvents) {
            this.writeQueueEvents = writeQueueEvents;
        }

        public int getWriteBatchSize() {
            return writeBatchSize;
        }

        public void setWriteBatchSize(int writeBatchSize) {
            this.writeBatchSize = writeBatchSize;
        }

        public SyncMode getSyncMode() {
            return syncMode;
        }

        public void setSyncMode(SyncMode syncMode) {
            this.syncMode = syncMode;
        }
    }

    public static class Shutdown {
        private Duration flushTimeout = Duration.ofSeconds(2);

        public Duration getFlushTimeout() {
            return flushTimeout;
        }

        public void setFlushTimeout(Duration flushTimeout) {
            this.flushTimeout = flushTimeout;
        }
    }
}
