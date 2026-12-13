package com.pocketdock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class FileTransferTest {
    @Test void sanitizesPathTraversalAndUnsafeFileNames() {
        assertEquals("passwd", FileTransfer.sanitizeName("../../etc/passwd"));
        assertEquals("report.pdf", FileTransfer.sanitizeName("C:\\Users\\demo\\report.pdf"));
        assertEquals("tep-pocketdock", FileTransfer.sanitizeName("..."));
        assertEquals("tep-pocketdock", FileTransfer.sanitizeName("   "));
        assertEquals("a_b_c.txt", FileTransfer.sanitizeName("a:b?c.txt"));
    }

    @Test void transfersChunkedFileWithSha256Verification(@TempDir Path temp) throws Exception {
        Path inboxA = temp.resolve("inboxA");
        Path inboxB = temp.resolve("inboxB");
        Path source = temp.resolve("sample.bin");
        byte[] payload = new byte[FileTransfer.CHUNK_SIZE * 3 + 517];
        new Random(42).nextBytes(payload);
        Files.write(source, payload);

        List<String> senderLogs = new ArrayList<>();
        AtomicReference<Path> receivedPath = new AtomicReference<>();
        AtomicReference<String> receivedSummary = new AtomicReference<>();
        AtomicReference<FileTransfer> peerA = new AtomicReference<>();
        AtomicReference<FileTransfer> peerB = new AtomicReference<>();

        FileTransfer.Transport toB = new FileTransfer.Transport() {
            @Override public boolean isOpen() { return true; }
            @Override public long bufferedAmount() { return 0; }
            @Override public void sendText(String json) { peerB.get().onTextMessage(json); }
            @Override public void sendBinary(byte[] data, int len) {
                peerB.get().onBinaryChunk(Arrays.copyOf(data, len));
            }
        };
        FileTransfer.Transport toA = new FileTransfer.Transport() {
            @Override public boolean isOpen() { return true; }
            @Override public long bufferedAmount() { return 0; }
            @Override public void sendText(String json) { peerA.get().onTextMessage(json); }
            @Override public void sendBinary(byte[] data, int len) {
                peerA.get().onBinaryChunk(Arrays.copyOf(data, len));
            }
        };

        peerA.set(new FileTransfer(inboxA, toB, new FileTransfer.Callbacks() {
            @Override public void onProgress(String text) { senderLogs.add(text); }
            @Override public void onComplete(Path savedFile, String summary) {}
            @Override public void onError(String message) { fail("Unexpected sender error: " + message); }
        }));
        peerB.set(new FileTransfer(inboxB, toA, new FileTransfer.Callbacks() {
            @Override public void onProgress(String text) {}
            @Override public void onComplete(Path savedFile, String summary) {
                receivedPath.set(savedFile);
                receivedSummary.set(summary);
            }
            @Override public void onError(String message) { fail("Unexpected receiver error: " + message); }
        }));

        peerA.get().sendFile(source);

        assertNotNull(receivedPath.get());
        assertArrayEquals(payload, Files.readAllBytes(receivedPath.get()));
        assertTrue(receivedSummary.get().contains("SHA-256 khớp"));
        assertTrue(senderLogs.stream().anyMatch(s -> s.contains("Đã gửi sample.bin") && s.contains("SHA-256 khớp")));
    }

    @Test void rejectsTamperedChunksAndDeletesPartialFile(@TempDir Path temp) throws Exception {
        Path inbox = temp.resolve("inbox");
        List<String> acks = new ArrayList<>();
        AtomicReference<String> error = new AtomicReference<>();

        FileTransfer rx = new FileTransfer(inbox, new FileTransfer.Transport() {
            @Override public boolean isOpen() { return true; }
            @Override public long bufferedAmount() { return 0; }
            @Override public void sendText(String json) { acks.add(json); }
            @Override public void sendBinary(byte[] data, int len) {}
        }, new FileTransfer.Callbacks() {
            @Override public void onProgress(String text) {}
            @Override public void onComplete(Path savedFile, String summary) { fail("Tampered file must not succeed"); }
            @Override public void onError(String message) { error.set(message); }
        });

        rx.onTextMessage("{\"t\":\"file-start\",\"id\":\"t1\",\"name\":\"doc.txt\",\"size\":5,"
                + "\"sha256\":\"0000000000000000000000000000000000000000000000000000000000000000\"}");
        rx.onBinaryChunk("hello".getBytes());

        assertNotNull(error.get());
        assertTrue(error.get().contains("SHA-256"));
        assertEquals(1, acks.size());
        assertTrue(acks.getFirst().contains("\"ok\":false"));
        try (var files = Files.list(inbox)) {
            assertEquals(0, files.count(), "Temp .part file must be cleaned up on mismatch");
        }
    }

    @Test void rejectsOversizedFileImmediately(@TempDir Path temp) {
        List<String> acks = new ArrayList<>();
        AtomicReference<String> error = new AtomicReference<>();
        FileTransfer rx = new FileTransfer(temp, new FileTransfer.Transport() {
            @Override public boolean isOpen() { return true; }
            @Override public long bufferedAmount() { return 0; }
            @Override public void sendText(String json) { acks.add(json); }
            @Override public void sendBinary(byte[] data, int len) {}
        }, new FileTransfer.Callbacks() {
            @Override public void onProgress(String text) {}
            @Override public void onComplete(Path savedFile, String summary) { fail(); }
            @Override public void onError(String message) { error.set(message); }
        });

        rx.onTextMessage("{\"t\":\"file-start\",\"id\":\"big\",\"name\":\"huge.iso\",\"size\":"
                + (FileTransfer.MAX_FILE_BYTES + 1) + ",\"sha256\":\"\"}");

        assertNotNull(error.get());
        assertTrue(acks.getFirst().contains("\"ok\":false"));
    }
}
