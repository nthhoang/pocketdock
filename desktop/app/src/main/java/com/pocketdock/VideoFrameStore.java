package com.pocketdock;

/** Two reusable image buffers; a frame being converted cannot resurrect an image after clear(). */
final class VideoFrameStore {
    record WriteBuffer(long generation, byte[] pixels) {}
    interface Reader { void read(byte[] pixels, int width, int height); }
    private static final byte[] EMPTY = new byte[0];
    private byte[] front = EMPTY;
    private byte[] spare = EMPTY;
    private int width;
    private int height;
    private long generation;

    synchronized WriteBuffer acquire(int size) {
        byte[] pixels = spare.length == size ? spare : new byte[size];
        spare = EMPTY;
        return new WriteBuffer(generation, pixels);
    }

    synchronized boolean publish(WriteBuffer buffer, int width, int height) {
        if (buffer.generation() != generation) return false;
        spare = front;
        front = buffer.pixels();
        this.width = width;
        this.height = height;
        return true;
    }

    synchronized void read(Reader reader) {
        if (width > 0 && height > 0) reader.read(front, width, height);
    }

    synchronized void clear() {
        generation++;
        front = EMPTY;
        spare = EMPTY;
        width = height = 0;
    }

    synchronized int retainedBytes() { return front.length + spare.length; }
}
