// STUB of upstream apps/opik-backend/src/main/java/com/comet/opik/infrastructure/ClickHouseLogAppenderConfig.java
// (comet-ml/opik@25d8c05d): a Dropwizard configuration POJO. The same five fields; the accessors Lombok's @Data
// generates are written out (only the getters matter: ClickHouseAppender's constructor reads them); the Jackson and
// Bean Validation annotations are left out.
package com.comet.opik.infrastructure;

import java.time.Duration;

public class ClickHouseLogAppenderConfig {

    private int batchSize;
    private int maxQueuedBatches;
    private Duration flushIntervalDuration;
    private Duration shutdownTimeout;
    private Duration insertTimeout;

    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
    public int getMaxQueuedBatches() { return maxQueuedBatches; }
    public void setMaxQueuedBatches(int maxQueuedBatches) { this.maxQueuedBatches = maxQueuedBatches; }
    public Duration getFlushIntervalDuration() { return flushIntervalDuration; }
    public void setFlushIntervalDuration(Duration d) { this.flushIntervalDuration = d; }
    public Duration getShutdownTimeout() { return shutdownTimeout; }
    public void setShutdownTimeout(Duration d) { this.shutdownTimeout = d; }
    public Duration getInsertTimeout() { return insertTimeout; }
    public void setInsertTimeout(Duration d) { this.insertTimeout = d; }
}
