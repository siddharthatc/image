package com.oirviewer.core;

import java.io.*;
import java.nio.ByteOrder;

/**
 * Buffered little-endian sequential stream over a file.
 * Mirrors the key methods used by bio-formats RandomAccessInputStream.
 */
public class LittleEndianStream implements Closeable {

    private final RandomAccessFile raf;
    private final long fileLength;

    public LittleEndianStream(String path) throws IOException {
        this.raf = new RandomAccessFile(path, "r");
        this.fileLength = raf.length();
    }

    public long pos() throws IOException { return raf.getFilePointer(); }
    public long length() { return fileLength; }
    public void seek(long pos) throws IOException { raf.seek(pos); }
    public void skipBytes(int n) throws IOException { raf.skipBytes(n); }

    public void readFully(byte[] b) throws IOException { raf.readFully(b); }

    /** Read 4-byte little-endian int */
    public int readInt() throws IOException {
        int b0 = raf.read(), b1 = raf.read(), b2 = raf.read(), b3 = raf.read();
        if ((b0|b1|b2|b3) < 0) throw new EOFException();
        return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
    }

    /** Read 8-byte little-endian long */
    public long readLong() throws IOException {
        long lo = readInt() & 0xFFFFFFFFL;
        long hi = readInt() & 0xFFFFFFFFL;
        return lo | (hi << 32);
    }

    /** Read one unsigned byte */
    public int readByte() throws IOException {
        int b = raf.read();
        if (b < 0) throw new EOFException();
        return b;
    }

    /** Read n bytes as ASCII/UTF-8 string */
    public String readString(int n) throws IOException {
        if (n <= 0) return "";
        byte[] b = new byte[n];
        raf.readFully(b);
        return new String(b, "UTF-8");
    }

    @Override
    public void close() throws IOException { raf.close(); }
}
