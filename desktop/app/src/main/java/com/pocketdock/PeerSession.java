package com.pocketdock;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.onvoid.webrtc.PeerConnectionFactory;
import dev.onvoid.webrtc.PeerConnectionObserver;
import dev.onvoid.webrtc.RTCConfiguration;
import dev.onvoid.webrtc.RTCDataChannel;
import dev.onvoid.webrtc.RTCDataChannelBuffer;
import dev.onvoid.webrtc.RTCDataChannelInit;
import dev.onvoid.webrtc.RTCDataChannelObserver;
import dev.onvoid.webrtc.RTCDataChannelState;
import dev.onvoid.webrtc.RTCIceCandidate;
import dev.onvoid.webrtc.RTCIceServer;
import dev.onvoid.webrtc.RTCPeerConnection;
import dev.onvoid.webrtc.RTCPeerConnectionState;
import dev.onvoid.webrtc.RTCRtpTransceiver;
import dev.onvoid.webrtc.RTCDegradationPreference;
import dev.onvoid.webrtc.RTCRtpEncodingParameters;
import dev.onvoid.webrtc.RTCRtpSendParameters;
import dev.onvoid.webrtc.RTCRtpSender;
import dev.onvoid.webrtc.RTCRtpReceiver;
import dev.onvoid.webrtc.RTCRtpTransceiverDirection;
import dev.onvoid.webrtc.RTCRtpTransceiverInit;
import dev.onvoid.webrtc.RTCSdpType;
import dev.onvoid.webrtc.RTCSessionDescription;
import dev.onvoid.webrtc.SetSessionDescriptionObserver;
import dev.onvoid.webrtc.media.MediaStreamTrack;
import dev.onvoid.webrtc.media.audio.AudioTrack;
import dev.onvoid.webrtc.media.audio.CustomAudioSource;
import dev.onvoid.webrtc.media.video.CustomVideoSource;
import dev.onvoid.webrtc.media.video.VideoTrack;
import dev.onvoid.webrtc.media.video.VideoTrackSink;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Một cuộc nối trực tiếp với một điện thoại.
 * Máy tính là bên tạo đề nghị (offer). Có bốn làn:
 * hình và tiếng từ máy tính sang điện thoại (đang gửi nguồn thử),
 * hình và tiếng từ điện thoại sang máy tính (webcam và micro).
 */
public final class PeerSession implements PeerConnectionObserver {

    public interface Listener {
        /** Có tin cần gửi lên máy chủ (offer hoặc ice). */
        void onSignal(JsonObject message);

        void onPeerState(String text);

        /** Mã trạng thái kết nối trực tiếp: NEW, CONNECTING, CONNECTED, DISCONNECTED, FAILED, CLOSED. */
        default void onPeerStateCode(String code) { }

        void onChannelState(String text);

        default void onControlReady() { }

        /** Tin điều khiển cũ và nhịp tim. */
        void onControlMessage(String text);

        default boolean supportsRemoteInput() { return false; }

        default boolean supportsPermissionStatus() { return false; }

        default void onPermissionStatusRequest(Consumer<MacChecks.Permissions> reply) { }

        default void onRemoteInput(RemoteInput.Command command, BooleanSupplier active, Consumer<Boolean> reply) { }

        /** Điện thoại bật hoặc tắt webcam, micro. kind là "webcam" hoặc "mic". */
        void onRemoteMedia(String kind, boolean on, String detail);

        default void onFileChannelState(boolean open) { }

        default void onFileStatus(String text) { }

        default void onFileReceived(Path savedFile, String summary) { }

        default void onNetworkStats(NetworkStats.Snapshot snapshot) { }
    }

    private static final String STREAM_ID = "pocketdock";

    private final JsonArray iceServers;
    private final Listener listener;
    private final Object lock = new Object();
    private final List<JsonObject> queuedLocalIce = new ArrayList<>();
    private final List<RTCIceCandidate> pendingRemoteIce = new ArrayList<>();
    private boolean offerSent;
    private boolean remoteSet;
    private volatile boolean closed;
    private final Object mediaLock = new Object();
    private boolean mediaRunning;
    private volatile boolean systemAudioEnabled = true;
    private final AtomicInteger cleanupFailures = new AtomicInteger();
    private final AtomicBoolean checkingPermissions = new AtomicBoolean();

    private volatile java.util.concurrent.ScheduledExecutorService statsLogger;
    private final NetworkStats networkStats = new NetworkStats();
    private final AtomicInteger statsTick = new AtomicInteger();
    private volatile RTCPeerConnection pc;
    private volatile RTCDataChannel control;
    private volatile boolean controlChannelOpen;
    private volatile RTCDataChannel fileChannel;
    private volatile FileTransfer fileTransfer;
    private volatile ExecutorService fileSender;
    private CustomVideoSource videoSource;
    private CustomVideoSource rxVideoSource;
    private CustomAudioSource audioSource;
    private CustomAudioSource rxAudioSource;
    private VideoTrack videoTrack;
    private VideoTrack rxVideoTrack;
    private AudioTrack audioTrack;
    private AudioTrack rxAudioTrack;
    private volatile TestPatternVideo pattern;
    private volatile BeepAudio beep;
    private volatile LoopbackAudio loopback;
    private volatile ScreenCapture screen;
    private volatile String screenQuality = "720p";

    // Hình và tiếng nhận từ điện thoại
    private volatile VideoTrackSink remoteVideoSink;
    private volatile VideoTrack remoteVideo;
    private volatile AudioTrack remoteAudio;
    private volatile double remoteVolume = 1.0;

    public PeerSession(JsonArray iceServers, Listener listener) {
        this.iceServers = iceServers;
        this.listener = listener;
    }

    /** Nơi nhận các khung hình webcam từ điện thoại. Gọi trước start(). */
    public void setRemoteVideoSink(VideoTrackSink sink) {
        this.remoteVideoSink = sink;
    }

    /** Âm lượng phát tiếng micro điện thoại ra loa máy tính: 0 là tắt tiếng, 1 là nguyên bản. */
    public void setRemoteAudioVolume(double volume) {
        remoteVolume = volume;
        AudioTrack track = remoteAudio;
        if (track != null) {
            try {
                track.setVolume(volume);
            } catch (RuntimeException e) {
                // bỏ qua
            }
        }
    }

    /** Chất lượng chụp màn hình ("720p" hoặc "1080p"). Gọi trước start(). */
    public void setScreenQuality(String quality) {
        this.screenQuality = UiText.normalizeQuality(quality);
    }

    /** Call on the WebRTC worker, like start/close. Phone microphone is independent. */
    public void setSystemAudioEnabled(boolean enabled) {
        if (closed) return;
        // Native track operations can wait for WebRTC's signaling thread. Do not hold
        // mediaLock here: connection callbacks on that thread also need this lock.
        if (audioTrack != null) audioTrack.setEnabled(enabled);
        synchronized (mediaLock) {
            if (closed) return;
            systemAudioEnabled = enabled;
            updateAudioCapture();
        }
        publishSystemAudioState();
    }

    private void publishSystemAudioState() {
        JsonObject state = new JsonObject();
        state.addProperty("t", "system-audio");
        state.addProperty("on", systemAudioEnabled);
        sendControl(state);
    }

    private void updateAudioCapture() {
        if (mediaRunning && systemAudioEnabled) {
            if (beep != null) beep.start();
            if (loopback != null) loopback.start();
        } else {
            if (beep != null) beep.stop();
            if (loopback != null) loopback.stop();
        }
    }

    // ---------- khởi tạo ----------

    public void start() {
        synchronized (lock) { if (closed) return; }
        PeerConnectionFactory factory = RtcRuntime.factory();

        videoSource = new CustomVideoSource();
        audioSource = new CustomAudioSource();
        rxVideoSource = new CustomVideoSource();
        rxAudioSource = new CustomAudioSource();
        pattern = new TestPatternVideo(videoSource);
        beep = new BeepAudio(audioSource);
        LoopbackAudio loop = LoopbackAudio.tryCreate(audioSource);
        if (loop != null) {
            loopback = loop;
            beep = null;
        }

        pc = factory.createPeerConnection(buildConfig(), this);

        // Làn 1 và 2: máy tính → điện thoại
        ScreenCapture capture = ScreenCapture.tryCreate(ScreenQuality.of(screenQuality));
        if (capture != null) {
            screen = capture;
            pattern = null;
            videoTrack = factory.createVideoTrack("screen", capture.source());
        } else {
            videoTrack = factory.createVideoTrack("screen", videoSource);
            EventLog.add("Nguon hinh: dung hinh thu (khong chup man hinh that)");
        }
        audioTrack = factory.createAudioTrack("system-audio", audioSource);
        audioTrack.setEnabled(systemAudioEnabled);
        addLane(videoTrack, RTCRtpTransceiverDirection.SEND_ONLY, true, this::tuneScreenSender);
        addLane(audioTrack, RTCRtpTransceiverDirection.SEND_ONLY, true, null);

        // Làn 3 và 4: điện thoại → máy tính (webcam, micro). Nếu bước này lỗi thì bỏ qua.
        try {
            rxVideoTrack = factory.createVideoTrack("webcam-in", rxVideoSource);
            rxAudioTrack = factory.createAudioTrack("mic-in", rxAudioSource);
            addLane(rxVideoTrack, RTCRtpTransceiverDirection.RECV_ONLY, false, null);
            addLane(rxAudioTrack, RTCRtpTransceiverDirection.RECV_ONLY, false, null);
        } catch (RuntimeException e) {
            listener.onPeerState("Không dựng được làn nhận (bỏ qua): " + e.getMessage());
        }

        // Kênh điều khiển và kênh truyền tệp phải tạo trước khi tạo offer
        control = pc.createDataChannel("control", new RTCDataChannelInit());
        control.registerObserver(controlObserver);

        fileSender = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "p2p-file-send");
            t.setDaemon(true);
            return t;
        });
        fileTransfer = new FileTransfer(FileTransfer.defaultInboxDir(), fileTransport, fileCallbacks);
        fileChannel = pc.createDataChannel("file", new RTCDataChannelInit());
        fileChannel.registerObserver(fileObserver);

        createOffer();
    }

    private RTCConfiguration buildConfig() {
        RTCConfiguration config = new RTCConfiguration();
        for (JsonElement element : iceServers) {
            if (!element.isJsonObject()) continue;
            JsonObject o = element.getAsJsonObject();
            JsonElement urls = o.get("urls");
            if (urls == null) continue;

            RTCIceServer server = new RTCIceServer();
            if (urls.isJsonArray()) {
                for (JsonElement u : urls.getAsJsonArray()) server.urls.add(u.getAsString());
            } else {
                server.urls.add(urls.getAsString());
            }
            if (server.urls.isEmpty()) continue;
            if (o.has("username")) server.username = o.get("username").getAsString();
            if (o.has("credential")) server.password = o.get("credential").getAsString();
            config.iceServers.add(server);
        }
        return config;
    }

    /**
     * Hình màn hình đổi nhiều khi cuộn. Mặc định WebRTC giữ độ phân giải và hạ số khung khi bận (cuộn bị khựng),
     * nên ép giữ số khung (hạ độ phân giải thay vì hạ khung) và cho trần bitrate đủ cao trong mạng LAN.
     */
    private void tuneScreenSender(RTCRtpSender sender) {
        try {
            ScreenQuality quality = ScreenQuality.of(screenQuality);
            RTCRtpSendParameters params = sender.getParameters();
            params.degradationPreference = RTCDegradationPreference.MAINTAIN_FRAMERATE;
            if (params.encodings == null) params.encodings = new ArrayList<>();
            if (params.encodings.isEmpty()) params.encodings.add(new RTCRtpEncodingParameters());
            RTCRtpEncodingParameters encoding = params.encodings.get(0);
            encoding.maxFramerate = (double) quality.fps();
            encoding.maxBitrate = quality.maxBitrate();
            sender.setParameters(params);
            EventLog.add("Nguon hinh: giu so khung " + quality.fps() + "/giay, tran " + quality.maxBitrate() / 1_000_000 + " Mbit/s");
        } catch (Throwable t) {
            EventLog.add("Nguon hinh: khong chinh duoc tham so gui hinh (" + t + ")");
        }
    }

    private void addLane(MediaStreamTrack track, RTCRtpTransceiverDirection direction, boolean withStream,
                         java.util.function.Consumer<RTCRtpSender> tune) {
        RTCRtpTransceiverInit init = new RTCRtpTransceiverInit();
        init.direction = direction;
        RTCRtpTransceiver transceiver = pc.addTransceiver(track, init);
        try {
            if (withStream || tune != null) {
                RTCRtpSender sender = transceiver.getSender();
                try {
                    if (withStream) sender.setStreams(List.of(STREAM_ID));
                    if (tune != null) tune.accept(sender);
                }
                finally { sender.dispose(); }
            }
        } finally {
            // These wrappers own native references, independent of the connection's references.
            transceiver.dispose();
        }
    }

    private void createOffer() {
        RTCPeerConnection connection = pc;
        if (connection == null) return;
        // Let WebRTC create and own the offer. The explicit createOffer callback in 0.20.0
        // hands a native SDP object to JNI without freeing it after copying it to Java.
        connection.setLocalDescription(new SetSessionDescriptionObserver() {
            @Override
            public void onSuccess() {
                RTCSessionDescription description;
                synchronized (lock) {
                    if (closed) return;
                    description = connection.getLocalDescription();
                }
                if (description != null) sendOffer(description.sdp);
            }

            @Override
            public void onFailure(String error) {
                listener.onPeerState("Lỗi tạo đề nghị kết nối: " + error);
            }
        });
    }

    private void sendOffer(String sdp) {
        synchronized (lock) { if (closed) return; }
        JsonObject offer = new JsonObject();
        offer.addProperty("type", "offer");
        offer.addProperty("sdp", sdp);
        listener.onSignal(offer);

        // Các candidate sinh ra trước khi offer được gửi thì gửi sau offer, đúng thứ tự
        List<JsonObject> queued;
        synchronized (lock) {
            offerSent = true;
            queued = new ArrayList<>(queuedLocalIce);
            queuedLocalIce.clear();
        }
        for (JsonObject ice : queued) listener.onSignal(ice);
    }

    // ---------- nhận tin từ điện thoại ----------

    public void handleAnswer(String sdp) {
        RTCPeerConnection p = pc;
        if (p == null) return;
        p.setRemoteDescription(new RTCSessionDescription(RTCSdpType.ANSWER, sdp),
                new SetSessionDescriptionObserver() {
                    @Override
                    public void onSuccess() {
                        List<RTCIceCandidate> toAdd;
                        synchronized (lock) {
                            if (closed) return;
                            remoteSet = true;
                            toAdd = new ArrayList<>(pendingRemoteIce);
                            pendingRemoteIce.clear();
                        }
                        for (RTCIceCandidate c : toAdd) addCandidate(c);
                    }

                    @Override
                    public void onFailure(String error) {
                        listener.onPeerState("Lỗi nhận phản hồi: " + error);
                    }
                });
    }

    public void handleRemoteIce(String mid, int index, String sdp) {
        RTCIceCandidate candidate = new RTCIceCandidate(mid == null ? "" : mid, index, sdp, "");
        synchronized (lock) {
            if (closed) return;
            if (!remoteSet) {
                pendingRemoteIce.add(candidate);
                return;
            }
        }
        addCandidate(candidate);
    }

    private void addCandidate(RTCIceCandidate candidate) {
        try {
            RTCPeerConnection p = pc;
            if (p != null) p.addIceCandidate(candidate);
        } catch (RuntimeException e) {
            // một candidate lỗi không làm hỏng cuộc nối
        }
    }

    // ---------- sự kiện từ WebRTC (chạy trên luồng của thư viện) ----------

    @Override
    public void onIceCandidate(RTCIceCandidate candidate) {
        JsonObject ice = new JsonObject();
        ice.addProperty("type", "ice");
        ice.addProperty("candidate", candidate.sdp);
        ice.addProperty("sdpMid", candidate.sdpMid);
        ice.addProperty("sdpMLineIndex", candidate.sdpMLineIndex);
        synchronized (lock) {
            if (closed) return;
            if (!offerSent) {
                queuedLocalIce.add(ice);
                return;
            }
        }
        listener.onSignal(ice);
    }

    @Override
    public void onConnectionChange(RTCPeerConnectionState state) {
        synchronized (lock) { if (closed) return; }
        listener.onPeerState("Kết nối trực tiếp: " + describe(state));
        listener.onPeerStateCode(state.name());
        if (state == RTCPeerConnectionState.CONNECTED) {
            startMedia();
        } else if (state == RTCPeerConnectionState.FAILED || state == RTCPeerConnectionState.CLOSED) {
            stopMedia();
        }
    }

    /** Được gọi khi điện thoại đồng ý gửi hình hoặc tiếng về làn nhận. */
    @Override
    public void onTrack(RTCRtpTransceiver transceiver) {
        RTCRtpReceiver receiver = null;
        MediaStreamTrack track = null;
        boolean retained = false;
        try {
            receiver = transceiver.getReceiver();
            track = receiver.getTrack();
            synchronized (lock) {
                if (closed) return;
                if (track instanceof VideoTrack video) {
                    VideoTrack old = remoteVideo;
                    VideoTrackSink sink = remoteVideoSink;
                    if (old != null && old != video) {
                        if (sink != null) quietly(() -> old.removeSink(sink));
                        quietly(old::dispose);
                    }
                    remoteVideo = video;
                    retained = true;
                    if (sink != null) video.addSink(sink);
                    EventLog.add("May tinh: lan nhan hinh tu dien thoai san sang");
                } else if (track instanceof AudioTrack audio) {
                    AudioTrack old = remoteAudio;
                    if (old != null && old != audio) quietly(old::dispose);
                    remoteAudio = audio;
                    retained = true;
                    try { audio.setVolume(remoteVolume); } catch (RuntimeException ignored) { }
                    EventLog.add("May tinh: lan nhan tieng tu dien thoai san sang");
                }
            }
        } finally {
            if (!retained && track != null) quietly(track::dispose);
            if (receiver != null) quietly(receiver::dispose);
            quietly(transceiver::dispose);
        }
    }

    private static String describe(RTCPeerConnectionState state) {
        return switch (state) {
            case NEW -> "mới";
            case CONNECTING -> "đang nối...";
            case CONNECTED -> "đã nối";
            case DISCONNECTED -> "mất kết nối";
            case FAILED -> "thất bại";
            case CLOSED -> "đã đóng";
        };
    }

    // ---------- nguồn hình, tiếng thử ----------

    /** Lấy thống kê WebRTC mỗi 2 giây cho giao diện Telemetry và ghi nhật ký mỗi 10 giây. */
    private void startStatsLogger() {
        if (statsLogger != null) return;
        statsLogger = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "webrtc-stats");
            t.setDaemon(true);
            return t;
        });
        statsLogger.scheduleWithFixedDelay(() -> {
            RTCPeerConnection p = pc;
            if (p == null || closed || !mediaRunning) return;
            try {
                p.getStats(report -> {
                    if (closed) return;
                    NetworkStats.Snapshot snapshot = networkStats.sample(report);
                    listener.onNetworkStats(snapshot);
                    if (statsTick.incrementAndGet() % 5 == 1) {
                        EventLog.add(snapshot.formatLogLine());
                    }
                });
            } catch (Throwable ignored) {
                // thống kê chỉ để chẩn đoán
            }
        }, 2, 2, java.util.concurrent.TimeUnit.SECONDS);
    }

    private void startMedia() {
        startStatsLogger();
        synchronized (mediaLock) {
            if (closed) return;
            mediaRunning = true;
            if (pattern != null) pattern.start();
            if (screen != null) screen.start();
            updateAudioCapture();
        }
    }

    private void stopMedia() {
        synchronized (mediaLock) {
            mediaRunning = false;
            if (pattern != null) pattern.stop();
            if (screen != null) screen.stop();
            updateAudioCapture();
        }
    }

    // ---------- kênh điều khiển ----------

    private final RTCDataChannelObserver controlObserver = new RTCDataChannelObserver() {
        @Override
        public void onBufferedAmountChange(long previousAmount) {
        }

        @Override
        public void onStateChange() {
            RTCDataChannel channel = control;
            if (channel == null) return;
            RTCDataChannelState state = channel.getState();
            controlChannelOpen = state == RTCDataChannelState.OPEN;
            listener.onChannelState("Kênh điều khiển: "
                    + (state == RTCDataChannelState.OPEN ? "đã mở" : state.name().toLowerCase()));
            if (state == RTCDataChannelState.OPEN) {
                listener.onControlReady();
                JsonObject hello = new JsonObject();
                hello.addProperty("t", "hello");
                hello.addProperty("from", "desktop");
                sendControl(hello);
                publishSystemAudioState();
                publishInputCapabilities();
            }
        }

        @Override
        public void onMessage(RTCDataChannelBuffer buffer) {
            ByteBuffer copy = buffer.data.duplicate();
            if (copy.remaining() > RemoteInput.MAX_MESSAGE_BYTES) return;
            byte[] bytes = new byte[copy.remaining()];
            copy.get(bytes);
            handleControl(new String(bytes, StandardCharsets.UTF_8));
        }
    };

    private void handleControl(String text) {
        try {
            JsonObject obj = JsonParser.parseString(text).getAsJsonObject();
            String type = obj.has("t") ? obj.get("t").getAsString() : "";
            if ("input".equals(type)) {
                handleRemoteInput(obj);
                return;
            }
            if ("input-status-request".equals(type)) {
                publishPermissionStatus();
                return;
            }
            listener.onControlMessage(text.length() > 120 ? text.substring(0, 120) : text);
            switch (type) {
                case "hello" -> {
                    publishSystemAudioState();
                    publishInputCapabilities();
                }
                case "ping" -> {
                    JsonObject pong = new JsonObject();
                    pong.addProperty("t", "pong");
                    if (obj.has("id")) pong.add("id", obj.get("id"));
                    if (obj.has("ts")) pong.add("ts", obj.get("ts"));
                    sendControl(pong);
                }
                case "webcam", "mic" -> {
                    boolean on = obj.has("on") && obj.get("on").getAsBoolean();
                    StringBuilder detail = new StringBuilder();
                    if (obj.has("w") && obj.has("h")) {
                        detail.append(obj.get("w").getAsInt()).append("x").append(obj.get("h").getAsInt());
                    }
                    if (obj.has("fps")) detail.append(" @").append(obj.get("fps").getAsInt());
                    if (obj.has("facing")) detail.append(", camera ").append(obj.get("facing").getAsString());
                    if (obj.has("reason")) detail.append(", lý do: ").append(obj.get("reason").getAsString());
                    listener.onRemoteMedia(type, on, detail.toString().trim());
                }
                default -> { }
            }
        } catch (RuntimeException e) {
            // tin không đúng định dạng, bỏ qua
        }
    }

    private boolean controlOpen() {
        return !closed && controlChannelOpen;
    }

    private void publishInputCapabilities() {
        if (!listener.supportsRemoteInput()) return;
        JsonObject capabilities = new JsonObject();
        capabilities.addProperty("t", "input-capabilities");
        capabilities.addProperty("version", RemoteInput.VERSION);
        capabilities.addProperty("presentation", true);
        capabilities.addProperty("permissionStatus", listener.supportsPermissionStatus());
        sendControl(capabilities);
    }

    private void publishPermissionStatus() {
        if (!controlOpen() || !listener.supportsPermissionStatus()
                || !checkingPermissions.compareAndSet(false, true)) return;
        listener.onPermissionStatusRequest(permissions -> {
            try {
                if (!controlOpen()) return;
                JsonObject status = new JsonObject();
                status.addProperty("t", "input-status");
                status.addProperty("screen", permissionStatus(permissions.screen()));
                status.addProperty("accessibility", permissionStatus(permissions.accessibility()));
                sendControl(status);
            } finally {
                checkingPermissions.set(false);
            }
        });
    }

    private static String permissionStatus(Boolean granted) {
        return granted == null ? "unknown" : granted ? "granted" : "denied";
    }

    private void handleRemoteInput(JsonObject message) {
        if (!controlOpen() || !listener.supportsRemoteInput()) return;
        RemoteInput.Command command = RemoteInput.parse(message);
        if (command == null) return;
        listener.onRemoteInput(command, this::controlOpen, ok -> {
            if (command instanceof RemoteInput.Text text && controlOpen()) {
                JsonObject result = new JsonObject();
                result.addProperty("t", "input-result");
                result.addProperty("id", text.id());
                result.addProperty("ok", ok);
                sendControl(result);
            }
        });
    }

    static final int MAX_CLIPBOARD_CHARS = 4000;

    public boolean sendClipboard(String text) {
        if (!controlOpen() || text == null || text.isEmpty()) return false;
        String body = text.length() > MAX_CLIPBOARD_CHARS ? text.substring(0, MAX_CLIPBOARD_CHARS) : text;
        JsonObject msg = new JsonObject();
        msg.addProperty("t", "clipboard");
        msg.addProperty("text", body);
        sendControl(msg);
        return true;
    }

    public void sendControl(JsonObject message) {
        RTCDataChannel channel = control;
        if (channel == null || channel.getState() != RTCDataChannelState.OPEN) return;
        try {
            byte[] bytes = message.toString().getBytes(StandardCharsets.UTF_8);
            channel.send(new RTCDataChannelBuffer(ByteBuffer.wrap(bytes), false));
        } catch (Exception e) {
            // kênh vừa đóng, bỏ qua
        }
    }

    // ---------- kênh truyền tệp P2P ----------

    public void sendFile(Path file) {
        FileTransfer transfer = fileTransfer;
        ExecutorService executor = fileSender;
        if (closed || transfer == null || executor == null) {
            listener.onFileStatus("Kênh truyền tệp P2P chưa sẵn sàng.");
            return;
        }
        executor.execute(() -> transfer.sendFile(file));
    }

    private final FileTransfer.Transport fileTransport = new FileTransfer.Transport() {
        @Override
        public boolean isOpen() {
            RTCDataChannel ch = fileChannel;
            return !closed && ch != null && ch.getState() == RTCDataChannelState.OPEN;
        }

        @Override
        public long bufferedAmount() {
            RTCDataChannel ch = fileChannel;
            return ch == null ? 0 : ch.getBufferedAmount();
        }

        @Override
        public void sendText(String json) throws Exception {
            RTCDataChannel ch = fileChannel;
            if (ch == null || ch.getState() != RTCDataChannelState.OPEN) throw new IllegalStateException("Kênh tệp chưa mở");
            ch.send(new RTCDataChannelBuffer(ByteBuffer.wrap(json.getBytes(StandardCharsets.UTF_8)), false));
        }

        @Override
        public void sendBinary(byte[] data, int length) throws Exception {
            RTCDataChannel ch = fileChannel;
            if (ch == null || ch.getState() != RTCDataChannelState.OPEN) throw new IllegalStateException("Kênh tệp chưa mở");
            ByteBuffer direct = ByteBuffer.allocateDirect(length);
            direct.put(data, 0, length).flip();
            ch.send(new RTCDataChannelBuffer(direct, true));
        }
    };

    private final FileTransfer.Callbacks fileCallbacks = new FileTransfer.Callbacks() {
        @Override
        public void onProgress(String text) {
            if (!closed) listener.onFileStatus(text);
        }

        @Override
        public void onComplete(Path savedFile, String summary) {
            if (!closed) listener.onFileReceived(savedFile, summary);
        }

        @Override
        public void onError(String message) {
            if (!closed) listener.onFileStatus(message);
        }
    };

    private final RTCDataChannelObserver fileObserver = new RTCDataChannelObserver() {
        @Override
        public void onBufferedAmountChange(long previousAmount) {
            FileTransfer transfer = fileTransfer;
            if (transfer != null) transfer.onBufferedAmountChange();
        }

        @Override
        public void onStateChange() {
            RTCDataChannel ch = fileChannel;
            if (ch == null || closed) return;
            boolean open = ch.getState() == RTCDataChannelState.OPEN;
            listener.onFileChannelState(open);
            listener.onFileStatus(open ? "Sẵn sàng gửi/nhận tệp P2P (tối đa 50 MB, kiểm tra SHA-256)."
                    : "Kênh truyền tệp P2P: " + ch.getState().name().toLowerCase());
        }

        @Override
        public void onMessage(RTCDataChannelBuffer buffer) {
            FileTransfer transfer = fileTransfer;
            if (transfer == null || closed) return;
            ByteBuffer copy = buffer.data.duplicate();
            if (copy.remaining() > FileTransfer.CHUNK_SIZE * 4) return;
            byte[] bytes = new byte[copy.remaining()];
            copy.get(bytes);
            if (buffer.binary) {
                transfer.onBinaryChunk(bytes);
            } else {
                transfer.onTextMessage(new String(bytes, StandardCharsets.UTF_8));
            }
        }
    };

    // ---------- đóng ----------

    public void close() {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            queuedLocalIce.clear();
            pendingRemoteIce.clear();
        }
        stopMedia();
        quietly(() -> { var l = statsLogger; if (l != null) l.shutdownNow(); });
        quietly(() -> {
            VideoTrack video = remoteVideo;
            VideoTrackSink sink = remoteVideoSink;
            if (video != null && sink != null) video.removeSink(sink);
        });
        quietly(() -> {
            FileTransfer ft = fileTransfer;
            if (ft != null) ft.close();
        });
        quietly(() -> {
            ExecutorService fs = fileSender;
            if (fs != null) fs.shutdownNow();
        });
        quietly(() -> {
            RTCDataChannel channel = fileChannel;
            if (channel != null) {
                channel.unregisterObserver();
                channel.close();
                channel.dispose();
            }
        });
        quietly(() -> {
            RTCDataChannel channel = control;
            if (channel != null) {
                channel.unregisterObserver();
                channel.close();
                channel.dispose();
            }
        });
        quietly(() -> {
            RTCPeerConnection p = pc;
            if (p != null) p.close();
        });
        quietly(() -> { if (remoteVideo != null) remoteVideo.dispose(); });
        quietly(() -> { if (remoteAudio != null) remoteAudio.dispose(); });
        quietly(() -> { if (videoTrack != null) videoTrack.dispose(); });
        quietly(() -> { LoopbackAudio l = loopback; if (l != null) l.stop(); });
        quietly(() -> { if (audioTrack != null) audioTrack.dispose(); });
        quietly(() -> { if (rxVideoTrack != null) rxVideoTrack.dispose(); });
        quietly(() -> { if (rxAudioTrack != null) rxAudioTrack.dispose(); });
        quietly(() -> { ScreenCapture s = screen; if (s != null) s.dispose(); });
        quietly(() -> { if (videoSource != null) videoSource.dispose(); });
        quietly(() -> { if (audioSource != null) audioSource.dispose(); });
        quietly(() -> { if (rxVideoSource != null) rxVideoSource.dispose(); });
        quietly(() -> { if (rxAudioSource != null) rxAudioSource.dispose(); });
        pc = null;
        control = null;
        fileChannel = null;
        fileTransfer = null;
        fileSender = null;
        remoteVideo = null;
        remoteVideoSink = null;
        remoteAudio = null;
        videoTrack = null;
        audioTrack = null;
        rxVideoTrack = null;
        rxAudioTrack = null;
        videoSource = null;
        audioSource = null;
        rxVideoSource = null;
        rxAudioSource = null;
        pattern = null;
        beep = null;
        screen = null;
        loopback = null;
    }

    int cleanupFailureCount() { return cleanupFailures.get(); }

    private void quietly(Runnable action) {
        try {
            action.run();
        } catch (Throwable error) {
            cleanupFailures.incrementAndGet();
            EventLog.add("WebRTC: loi giai phong tai nguyen native: " + error);
        }
    }
}
