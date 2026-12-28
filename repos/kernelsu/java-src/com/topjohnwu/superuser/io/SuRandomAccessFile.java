package com.topjohnwu.superuser.io;

import java.io.Closeable;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * STUB of libsu's SuRandomAccessFile (abstract, DataInput + DataOutput + Closeable, opened through static open()).
 * open() hands out a fake file recorded by FakeSuFiles: every read returns zero or a default value, writes are
 * dropped, and every access after close() throws IOException, as a closed RandomAccessFile does.
 */
public abstract class SuRandomAccessFile implements DataInput, DataOutput, Closeable {

    public static SuRandomAccessFile open(String path, String mode) throws FileNotFoundException {
        return FakeSuFiles.register(new Fake());
    }

    public static SuRandomAccessFile open(File file, String mode) throws FileNotFoundException {
        return FakeSuFiles.register(new Fake());
    }

    public abstract int read() throws IOException;
    public abstract int read(byte[] b) throws IOException;
    public abstract void seek(long pos) throws IOException;
    public abstract long getFilePointer() throws IOException;
    public abstract long length() throws IOException;
    public abstract void setLength(long newLength) throws IOException;

    private static final class Fake extends SuRandomAccessFile implements FakeSuFiles.Handle {
        private volatile boolean closed;

        private void ensureOpen() throws IOException {
            if (closed) throw new IOException("Stream Closed");
        }

        @Override public boolean isClosed() { return closed; }
        @Override public void close() { closed = true; }

        @Override public int read() throws IOException { ensureOpen(); return 0; }
        @Override public int read(byte[] b) throws IOException { ensureOpen(); return -1; }
        @Override public void seek(long pos) throws IOException { ensureOpen(); }
        @Override public long getFilePointer() throws IOException { ensureOpen(); return 0L; }
        @Override public long length() throws IOException { ensureOpen(); return 0L; }
        @Override public void setLength(long newLength) throws IOException { ensureOpen(); }

        @Override public void readFully(byte[] b) throws IOException { ensureOpen(); }
        @Override public void readFully(byte[] b, int off, int len) throws IOException { ensureOpen(); }
        @Override public int skipBytes(int n) throws IOException { ensureOpen(); return 0; }
        @Override public boolean readBoolean() throws IOException { ensureOpen(); return false; }
        @Override public byte readByte() throws IOException { ensureOpen(); return 0; }
        @Override public int readUnsignedByte() throws IOException { ensureOpen(); return 0; }
        @Override public short readShort() throws IOException { ensureOpen(); return 0; }
        @Override public int readUnsignedShort() throws IOException { ensureOpen(); return 0; }
        @Override public char readChar() throws IOException { ensureOpen(); return 0; }
        @Override public int readInt() throws IOException { ensureOpen(); return 0; }
        @Override public long readLong() throws IOException { ensureOpen(); return 0L; }
        @Override public float readFloat() throws IOException { ensureOpen(); return 0f; }
        @Override public double readDouble() throws IOException { ensureOpen(); return 0.0; }
        @Override public String readLine() throws IOException { ensureOpen(); return null; }
        @Override public String readUTF() throws IOException { ensureOpen(); return ""; }

        @Override public void write(int b) throws IOException { ensureOpen(); }
        @Override public void write(byte[] b) throws IOException { ensureOpen(); }
        @Override public void write(byte[] b, int off, int len) throws IOException { ensureOpen(); }
        @Override public void writeBoolean(boolean v) throws IOException { ensureOpen(); }
        @Override public void writeByte(int v) throws IOException { ensureOpen(); }
        @Override public void writeShort(int v) throws IOException { ensureOpen(); }
        @Override public void writeChar(int v) throws IOException { ensureOpen(); }
        @Override public void writeInt(int v) throws IOException { ensureOpen(); }
        @Override public void writeLong(long v) throws IOException { ensureOpen(); }
        @Override public void writeFloat(float v) throws IOException { ensureOpen(); }
        @Override public void writeDouble(double v) throws IOException { ensureOpen(); }
        @Override public void writeBytes(String s) throws IOException { ensureOpen(); }
        @Override public void writeChars(String s) throws IOException { ensureOpen(); }
        @Override public void writeUTF(String s) throws IOException { ensureOpen(); }
    }
}
