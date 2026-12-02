package com.pocketdock;

/** Two reusable image buffers; a frame being converted cannot resurrect an image after clear(). */
final class VideoFrameStore {
    record WriteBuffer(long generation, byte[] pixels) {}
    interface Reader { void read(byte[] pixels, int width, int height, int rotation); }
    private static final byte[] EMPTY = new byte[0];
    private byte[] front = EMPTY;
    private byte[] spare = EMPTY;
    private int width;
    private int height;
    private int rotation;
    private long generation;

    synchronized WriteBuffer acquire(int size) {
        byte[] pixels = spare.length == size ? spare : new byte[size];
        spare = EMPTY;
        return new WriteBuffer(generation, pixels);
    }

    synchronized boolean publish(WriteBuffer buffer, int width, int height, int rotation) {
        if (rotation % 90 != 0) throw new IllegalArgumentException("Rotation must be a multiple of 90");
        if (buffer.generation() != generation) return false;
        spare = front;
        front = buffer.pixels();
        this.width = width;
        this.height = height;
        this.rotation = Math.floorMod(rotation, 360);
        return true;
    }

    synchronized void read(Reader reader) {
        if (width > 0 && height > 0) reader.read(front, width, height, rotation);
    }

    synchronized void clear() {
        generation++;
        front = EMPTY;
        spare = EMPTY;
        width = height = 0;
        rotation = 0;
    }

    synchronized int retainedBytes() { return front.length + spare.length; }
}
