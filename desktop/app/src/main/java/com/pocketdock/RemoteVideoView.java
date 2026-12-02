package com.pocketdock;

import dev.onvoid.webrtc.media.FourCC;
import dev.onvoid.webrtc.media.video.VideoBufferConverter;
import dev.onvoid.webrtc.media.video.VideoFrame;
import dev.onvoid.webrtc.media.video.VideoFrameBuffer;
import dev.onvoid.webrtc.media.video.VideoTrackSink;
import javafx.application.Platform;
import javafx.scene.image.ImageView;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Nhận khung hình từ điện thoại (luồng của WebRTC) và vẽ lên JavaFX. */
public final class RemoteVideoView implements VideoTrackSink {

    // libyuv đặt tên "ARGB" cho thứ tự byte B,G,R,A, khớp với PixelFormat BGRA của JavaFX.
    // Nếu màu bị đảo (da người xanh lè) thì thử đổi sang FourCC.ABGR rồi chạy lại.
    private static final FourCC COLOR_FORMAT = FourCC.ARGB;

    private final ImageView imageView = new ImageView();
    private final VideoFrameStore buffers = new VideoFrameStore();
    private WritableImage image;
    private final AtomicBoolean drawPending = new AtomicBoolean();
    private final AtomicLong frames = new AtomicLong();
    private volatile int lastWidth;
    private volatile int lastHeight;

    public ImageView getNode() {
        return imageView;
    }

    public long framesTotal() {
        return frames.get();
    }

    public int width() {
        return lastWidth;
    }

    public int height() {
        return lastHeight;
    }

    /** Xóa hình cũ (gọi trên luồng giao diện). */
    public void clear() {
        buffers.clear();
        image = null;
        imageView.setImage(null);
        imageView.setRotate(0);
        lastWidth = 0;
        lastHeight = 0;
    }

    @Override
    public void onVideoFrame(VideoFrame frame) {
        try {
            VideoFrameBuffer buffer = frame.buffer;
            int w = buffer.getWidth();
            int h = buffer.getHeight();
            int size = Math.multiplyExact(Math.multiplyExact(w, h), 4);
            VideoFrameStore.WriteBuffer write = buffers.acquire(size);
            VideoBufferConverter.convertFromI420(buffer, write.pixels(), COLOR_FORMAT);
            // Browser cameras often send landscape pixels plus a rotation hint.
            // Keep that hint with the pixels; applying it separately can rotate
            // an older frame when the phone changes orientation.
            if (!buffers.publish(write, w, h, frame.rotation)) return;
            frames.incrementAndGet();
            boolean quarterTurn = Math.floorMod(frame.rotation, 180) != 0;
            lastWidth = quarterTurn ? h : w;
            lastHeight = quarterTurn ? w : h;

            if (drawPending.compareAndSet(false, true)) {
                Platform.runLater(this::draw);
            }
        } catch (Throwable ignored) {
            // một khung hình lỗi thì bỏ qua
        } finally {
            // QUAN TRỌNG: khung hình nhận từ WebRTC nằm trong bộ nhớ gốc của thư viện (không phải
            // bộ nhớ của Java), nên bộ dọn rác của Java không dọn được. Dùng xong phải báo giải phóng,
            // nếu không mỗi khung hình (khoảng 1,4 MB ở 720p) sẽ bị giữ lại mãi và RAM đầy sau vài phút.
            // Dữ liệu đã được sao sang mảng của mình ở trên nên giải phóng ở đây là an toàn.
            try {
                frame.release();
            } catch (Throwable ignored) {
                // bỏ qua
            }
        }
    }

    private void draw() {
        drawPending.set(false);
        buffers.read((front, width, height, rotation) -> {
            if (image == null || (int) image.getWidth() != width || (int) image.getHeight() != height) {
                image = new WritableImage(width, height);
                imageView.setImage(image);
            }
            image.getPixelWriter().setPixels(0, 0, width, height,
                    PixelFormat.getByteBgraInstance(), front, 0, width * 4);
            imageView.setRotate(rotation);
        });
    }
}
