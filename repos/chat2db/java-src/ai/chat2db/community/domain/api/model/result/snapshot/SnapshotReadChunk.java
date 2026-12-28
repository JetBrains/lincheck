package ai.chat2db.community.domain.api.model.result.snapshot;

import lombok.Builder;
import lombok.Data;

/**
 * One chunk of snapshot cell content, base64 encoded for transport.
 * <p>
 * {@code offset} is a byte offset, text is encoded as UTF-8 before slicing, and {@code nextOffset} always equals
 * {@code offset + decoded byte length}, so callers can advance without gaps or repeats.
 */
@Data
@Builder
public class SnapshotReadChunk {

    private String value;

    private long offset;

    private long nextOffset;

    private boolean eof;

    private long sizeBytes;

    private Long sizeChars;
    /* delombok: @Data @Builder */ SnapshotReadChunk(String value, long offset, long nextOffset, boolean eof, long sizeBytes, Long sizeChars) { this.value = value; this.offset = offset; this.nextOffset = nextOffset; this.eof = eof; this.sizeBytes = sizeBytes; this.sizeChars = sizeChars; } public static SnapshotReadChunkBuilder builder() { return new SnapshotReadChunkBuilder(); } public String getValue() { return this.value; } public void setValue(String value) { this.value = value; } public long getOffset() { return this.offset; } public void setOffset(long offset) { this.offset = offset; } public long getNextOffset() { return this.nextOffset; } public void setNextOffset(long nextOffset) { this.nextOffset = nextOffset; } public boolean isEof() { return this.eof; } public void setEof(boolean eof) { this.eof = eof; } public long getSizeBytes() { return this.sizeBytes; } public void setSizeBytes(long sizeBytes) { this.sizeBytes = sizeBytes; } public Long getSizeChars() { return this.sizeChars; } public void setSizeChars(Long sizeChars) { this.sizeChars = sizeChars; } public static class SnapshotReadChunkBuilder { private String value; private long offset; private long nextOffset; private boolean eof; private long sizeBytes; private Long sizeChars; SnapshotReadChunkBuilder() { } public SnapshotReadChunkBuilder value(String value) { this.value = value; return this; } public SnapshotReadChunkBuilder offset(long offset) { this.offset = offset; return this; } public SnapshotReadChunkBuilder nextOffset(long nextOffset) { this.nextOffset = nextOffset; return this; } public SnapshotReadChunkBuilder eof(boolean eof) { this.eof = eof; return this; } public SnapshotReadChunkBuilder sizeBytes(long sizeBytes) { this.sizeBytes = sizeBytes; return this; } public SnapshotReadChunkBuilder sizeChars(Long sizeChars) { this.sizeChars = sizeChars; return this; } public SnapshotReadChunk build() { return new SnapshotReadChunk(value, offset, nextOffset, eof, sizeBytes, sizeChars); } } }
