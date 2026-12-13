package com.pocketdock;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;

/** Nhật ký sự kiện, dùng để ghi lại thử nghiệm khóa màn hình: ketqua/m4-nhat-ky.txt */
public final class EventLog {
    private static final long MAX_BYTES = 2 * 1024 * 1024;
    private static Path file() { return AppPaths.results().resolve("m4-nhat-ky.txt"); }
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private EventLog() {}

    public static synchronized void add(String text) {
        try {
            Path file = file();
            Files.createDirectories(file.toAbsolutePath().getParent());
            rotateIfOversized(file, MAX_BYTES);
            String line = LocalTime.now().format(TIME) + "  " + text + System.lineSeparator();
            Files.writeString(file, line, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // không ghi được thì bỏ qua, không ảnh hưởng chức năng
        }
    }

    static void rotateIfOversized(Path file, long maxBytes) throws IOException {
        if (Files.isRegularFile(file) && Files.size(file) >= maxBytes) {
            Files.move(file, file.resolveSibling("m4-nhat-ky.old.txt"), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
