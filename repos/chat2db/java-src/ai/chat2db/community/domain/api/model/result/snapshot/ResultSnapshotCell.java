package ai.chat2db.community.domain.api.model.result.snapshot;

import lombok.Builder;
import lombok.Data;

/**
 * Content of one result cell kept by a result snapshot.
 * <p>
 * Only cells whose value was truncated in the response need an entry here; small values are returned in full and are
 * never captured.
 */
@Data
@Builder
public class ResultSnapshotCell {

    private int rowIndex;

    private int columnIndex;

    private volatile SnapshotCellStorage storage;

    /**
     * Content held in memory. For {@link SnapshotCellStorage#MEMORY} this is the encoded record bytes of a text value
     * or the raw bytes of a binary value; for {@link SnapshotCellStorage#LAZY} it is the source object itself, so
     * registering a value costs no copy.
     */
    private transient volatile Object memoryValue;

    /**
     * Absolute path of the backing file for {@link SnapshotCellStorage#FILE}.
     */
    private volatile String filePath;

    /**
     * Size of the content in bytes (UTF-8 for text).
     */
    private long sizeBytes;

    /**
     * Size of the content in characters for text content, {@code null} for binary content.
     */
    private Long sizeChars;
    /* delombok: @Data @Builder */ ResultSnapshotCell(int rowIndex, int columnIndex, SnapshotCellStorage storage, Object memoryValue, String filePath, long sizeBytes, Long sizeChars) { this.rowIndex = rowIndex; this.columnIndex = columnIndex; this.storage = storage; this.memoryValue = memoryValue; this.filePath = filePath; this.sizeBytes = sizeBytes; this.sizeChars = sizeChars; } public static ResultSnapshotCellBuilder builder() { return new ResultSnapshotCellBuilder(); } public int getRowIndex() { return this.rowIndex; } public void setRowIndex(int rowIndex) { this.rowIndex = rowIndex; } public int getColumnIndex() { return this.columnIndex; } public void setColumnIndex(int columnIndex) { this.columnIndex = columnIndex; } public SnapshotCellStorage getStorage() { return this.storage; } public void setStorage(SnapshotCellStorage storage) { this.storage = storage; } public Object getMemoryValue() { return this.memoryValue; } public void setMemoryValue(Object memoryValue) { this.memoryValue = memoryValue; } public String getFilePath() { return this.filePath; } public void setFilePath(String filePath) { this.filePath = filePath; } public long getSizeBytes() { return this.sizeBytes; } public void setSizeBytes(long sizeBytes) { this.sizeBytes = sizeBytes; } public Long getSizeChars() { return this.sizeChars; } public void setSizeChars(Long sizeChars) { this.sizeChars = sizeChars; } public static class ResultSnapshotCellBuilder { private int rowIndex; private int columnIndex; private SnapshotCellStorage storage; private Object memoryValue; private String filePath; private long sizeBytes; private Long sizeChars; ResultSnapshotCellBuilder() { } public ResultSnapshotCellBuilder rowIndex(int rowIndex) { this.rowIndex = rowIndex; return this; } public ResultSnapshotCellBuilder columnIndex(int columnIndex) { this.columnIndex = columnIndex; return this; } public ResultSnapshotCellBuilder storage(SnapshotCellStorage storage) { this.storage = storage; return this; } public ResultSnapshotCellBuilder memoryValue(Object memoryValue) { this.memoryValue = memoryValue; return this; } public ResultSnapshotCellBuilder filePath(String filePath) { this.filePath = filePath; return this; } public ResultSnapshotCellBuilder sizeBytes(long sizeBytes) { this.sizeBytes = sizeBytes; return this; } public ResultSnapshotCellBuilder sizeChars(Long sizeChars) { this.sizeChars = sizeChars; return this; } public ResultSnapshotCell build() { return new ResultSnapshotCell(rowIndex, columnIndex, storage, memoryValue, filePath, sizeBytes, sizeChars); } } }
