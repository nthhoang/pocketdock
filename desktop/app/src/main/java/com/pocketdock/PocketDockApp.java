package com.pocketdock;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Rectangle2D;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Group;
import javafx.beans.binding.Bindings;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.TitledPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.util.Duration;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

public class PocketDockApp extends Application implements SignalingClient.Handler {
    private static final long PEER_RESTART_COOLDOWN_NS = TimeUnit.SECONDS.toNanos(5);

    private SessionCommands sessionCommands;
    private String pendingApprovalDevice;
    private boolean minimizeAfterPairing;
    private long signalingGeneration;

    // Địa chỉ máy chủ để app kết nối, và địa chỉ công khai để ghi vào mã QR cho điện thoại mở
    private String SERVER = env("POCKETDOCK_SERVER", "http://localhost:8081");
    private String PUBLIC_URL = env("POCKETDOCK_PUBLIC_URL", SERVER);

    private Stage stage;
    private final ImageView qrView = new ImageView();
    private final Label countdownLabel = new Label();
    private final Label statusLabel = new Label();
    private HBox statusBar;
    private final Label lanNoticeLabel = new Label();
    private final Label peerLabel = new Label();
    private final Label channelLabel = new Label();
    private final Label protocolLabel = new Label();
    private final Label telemetryLabel = new Label();
    private final Label mediaLabel = new Label();
    private final Label signalLabel = new Label();
    private final Label messagesLabel = new Label();
    private final Label touchLabel = new Label();
    private volatile long touchCount;
    private MouseController mouse;
    private boolean compatibleClicks = MouseController.compatibleClicksDefault();
    private boolean mouseTried;
    private final Label linkHint = new Label("Không quét được? Sao chép địa chỉ này:");
    private final TextField linkField = new TextField();
    private final Button retryButton = new Button("Kết nối lại");
    private final Button disconnectButton = new Button("Ngắt kết nối thiết bị");
    private final Button checkButton = new Button("Kiểm tra hệ thống");
    private final ToggleButton systemAudioButton = new ToggleButton();
    private final Label systemAudioStatus = new Label();
    private final Button sendFileButton = new Button("Gửi tệp");
    private final Button openFilesButton = new Button("Mở thư mục");
    private final Label fileStatusLabel = new Label("Chờ mở kênh truyền tệp P2P…");
    private final Button sendClipboardButton = new Button("Gửi clipboard");
    private final Label clipboardStatusLabel = new Label("Gửi nhanh văn bản đang sao chép trên máy tính sang điện thoại.");
    private boolean systemAudioEnabled = true;
    private VBox pairingCard;
    private VBox connectedCard;
    private TitledPane connectionDetails;
    private SystemCheckView checkView;
    private DevicesView devicesView;

    private volatile SignalingClient client;
    private Timeline countdown;
    private int secondsLeft;
    private Alert pendingDialog;
    private boolean deviceGone;
    private Database db;
    private long dbSessionId = -1;
    private String endReason = "closed";
    private String currentDevice = "";

    // Giữ phòng và tự nối lại khi mất kết nối tới máy chủ
    private volatile String sessionId;
    private volatile String resumeToken;
    private volatile boolean resumeMode;
    private int resumeWindowSec = 90;
    private boolean sessionActive;
    private boolean phoneAway;
    private volatile String peerStateCode = "NEW";
    private volatile int peerGeneration;
    private Timeline reconnectTimer;
    private Timeline peerCheck;
    private Long lastPeerRestartNs;
    private int reconnectAttempt;
    private long resumeDeadlineNs;

    private JsonArray iceServers = new JsonArray();
    private volatile PeerSession peer;
    private final Deque<String> recentMessages = new ArrayDeque<>();
    // Mọi thao tác WebRTC chạy tuần tự trên một luồng riêng, để không làm đơ giao diện
    // Cử chỉ chạm xử lý tuần tự trên luồng riêng để cuộn và kéo không bị khựng khi giao diện bận
    private final ExecutorService gestureExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "gesture-input");
        t.setDaemon(true);
        return t;
    });
    private long lastGestureLabelNs;
    private long scrollMessages;
    private long scrollLastNs;
    private long scrollMaxGapNs;
    private long scrollFirstNs;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "webrtc-worker");
        t.setDaemon(true);
        return t;
    });

    // Cửa sổ xem webcam từ điện thoại
    private Stage previewStage;
    private final RemoteVideoView videoView = new RemoteVideoView();
    private final Label previewInfo = new Label();
    private final CheckBox flipBox = new CheckBox("Lật ngang");
    private final ToggleButton muteButton = new ToggleButton("Tắt tiếng micro điện thoại");
    private long lastFrames;
    private String webcamState = "Webcam điện thoại: tắt";
    private String micState = "Micro điện thoại: tắt";

    // Theo dõi tín hiệu từ điện thoại (nhịp tim 2 giây một lần)
    private Timeline ticker;
    private volatile long lastSignalNs;
    private boolean inGap;
    private long gapStartNs;
    private int gapCount;
    private double longestGapSec;

    @Override
    public void start(Stage primaryStage) {
        this.stage = primaryStage;
        AppTheme.applyIcon(primaryStage);
        boolean launcherCheck = getParameters().getRaw().contains("--launcher-check");
        if (!launcherCheck && (AutoStack.override("POCKETDOCK_SERVER") != null || System.getenv("POCKETDOCK_SERVER") != null)) {
            sessionCommands = new SessionCommands();
            startConnected();
        } else {
            StartupView.show(stage, profile -> {
                SERVER = profile.serverUrl();
                PUBLIC_URL = profile.publicUrl();
                sessionCommands = new SessionCommands(null, profile.environment());
                startConnected();
            }, () -> {
                // macOS: "Chạy trên máy này" đã bật máy chủ và đường hầm bằng AutoStack
                SERVER = env("POCKETDOCK_SERVER", "http://localhost:8081");
                PUBLIC_URL = env("POCKETDOCK_PUBLIC_URL", SERVER);
                sessionCommands = new SessionCommands();
                startConnected();
            });
            if (launcherCheck) Platform.runLater(() -> {
                try {
                    if (!stage.isShowing() || stage.getScene().lookup("#startup-view") == null)
                        throw new IllegalStateException("Startup screen did not open");
                    java.nio.file.Files.createDirectories(AppPaths.results());
                    java.nio.file.Files.writeString(AppPaths.results().resolve("launcher.txt"), "OK: startup screen opened\n");
                } catch (Exception error) { throw new RuntimeException(error); }
                finally { Platform.exit(); }
            });
        }
    }

    private void startConnected() {
        openDatabase();
        if (db != null && SystemCheck.isMac()) {
            try {
                compatibleClicks = db.getSetting(SettingsView.KEY_COMPATIBLE_CLICKS,
                        Boolean.toString(compatibleClicks)).equals("true");
            } catch (RuntimeException e) {
                EventLog.add("Khong doc duoc cai dat nhap tuong thich: " + e.getMessage());
            }
        }
        AutoStack.onFailure(text -> Platform.runLater(() -> {
            setStatus("Mất máy chủ hoặc đường hầm HTTPS: điện thoại không nối được nữa. Hãy mở lại ứng dụng. (" + text + ")");
            setShown(retryButton, true);
        }));

        HBox brandGroup = new HBox(10, AppTheme.brandMark(false), AppTheme.label("PocketDock", "brand"));
        brandGroup.setAlignment(Pos.CENTER_LEFT);
        checkButton.getStyleClass().add("subtle");
        checkButton.setOnAction(e -> showSystemCheck());

        statusLabel.setWrapText(true);
        statusLabel.getStyleClass().add("status");
        retryButton.getStyleClass().add("primary");
        retryButton.setOnAction(e -> connect());
        statusBar = AppTheme.statusBar(statusLabel, retryButton);
        lanNoticeLabel.setWrapText(true);
        lanNoticeLabel.setMaxWidth(Double.MAX_VALUE);
        lanNoticeLabel.getStyleClass().add("notice-banner");
        setShown(lanNoticeLabel, false);

        countdownLabel.getStyleClass().add("pill-badge");
        linkHint.getStyleClass().add("muted");
        linkHint.setWrapText(true);
        for (Label label : new Label[]{peerLabel, channelLabel, protocolLabel, telemetryLabel, mediaLabel, signalLabel, messagesLabel, touchLabel}) {
            label.setWrapText(true);
            label.setMaxWidth(Double.MAX_VALUE);
        }
        protocolLabel.getStyleClass().add("muted");
        telemetryLabel.getStyleClass().addAll("info-box", "mono-box");
        qrView.setFitWidth(196);
        qrView.setFitHeight(196);
        qrView.setSmooth(false);
        qrView.setAccessibleText("Mã QR để ghép nối điện thoại");
        linkField.setEditable(false);
        linkField.setMaxWidth(Double.MAX_VALUE);
        linkField.getStyleClass().add("mono-box");
        linkField.setAccessibleText("Địa chỉ ghép nối điện thoại");
        Button copyLink = new Button("Sao chép liên kết");
        copyLink.getStyleClass().add("subtle");
        copyLink.setOnAction(e -> {
            ClipboardContent content = new ClipboardContent();
            content.putString(linkField.getText());
            boolean copied = Clipboard.getSystemClipboard().setContent(content);
            linkHint.setText(copied ? "Đã sao chép. Dán liên kết vào trình duyệt trên điện thoại."
                    : "Chưa sao chép được. Bạn có thể chọn liên kết bên dưới để sao chép thủ công.");
        });
        HBox linkRow = new HBox(10, linkField, copyLink);
        linkRow.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(linkField, Priority.ALWAYS);
        StackPane qrFrame = new StackPane(qrView);
        qrFrame.getStyleClass().add("qr-frame");
        Region qrSpacer = new Region();
        HBox.setHgrow(qrSpacer, Priority.ALWAYS);
        HBox pairingHead = new HBox(12, AppTheme.label("Quét mã bằng Camera trên điện thoại", "section-title"), qrSpacer, countdownLabel);
        pairingHead.setAlignment(Pos.CENTER_LEFT);
        VBox instructions = new VBox(9,
                pairingHead,
                AppTheme.stepRow(1, "Đảm bảo điện thoại và máy tính ở cùng mạng Wi-Fi."),
                AppTheme.stepRow(2, "Mở Camera, quét mã QR và mở liên kết hiện ra."),
                AppTheme.stepRow(3, "Bấm Cho phép khi hộp thoại xác nhận xuất hiện tại đây."));
        HBox pairing = new HBox(18, qrFrame, instructions);
        pairing.setAlignment(Pos.CENTER_LEFT);
        HBox.setHgrow(instructions, Priority.ALWAYS);
        pairingCard = AppTheme.card(pairing, AppTheme.divider(), linkHint, linkRow);
        pairingCard.setMinWidth(0);
        pairingCard.setMaxWidth(Double.MAX_VALUE);

        systemAudioButton.setId("system-audio-toggle");
        systemAudioButton.setSelected(systemAudioEnabled);
        updateSystemAudioUi();
        systemAudioButton.setOnAction(e -> changeSystemAudio());
        systemAudioStatus.setWrapText(true);
        systemAudioStatus.getStyleClass().add("muted");
        sendFileButton.setId("send-file-button");
        sendFileButton.getStyleClass().add("subtle");
        sendFileButton.setGraphic(AppTheme.icon(AppTheme.ICON_UPLOAD));
        sendFileButton.setGraphicTextGap(7);
        sendFileButton.setMinWidth(Region.USE_PREF_SIZE);
        sendFileButton.setTooltip(new Tooltip("Chọn tệp trên máy tính gửi sang điện thoại (tối đa 50 MB)"));
        sendFileButton.setDisable(true);
        sendFileButton.setOnAction(e -> chooseAndSendFile());
        openFilesButton.getStyleClass().add("subtle");
        openFilesButton.setGraphic(AppTheme.icon(AppTheme.ICON_FOLDER));
        openFilesButton.setGraphicTextGap(7);
        openFilesButton.setMinWidth(Region.USE_PREF_SIZE);
        openFilesButton.setTooltip(new Tooltip("Mở thư mục nhận tệp: ~/Downloads/PocketDock"));
        openFilesButton.setOnAction(e -> openFilesFolder());
        fileStatusLabel.setWrapText(true);
        fileStatusLabel.getStyleClass().add("muted");
        HBox fileActions = new HBox(8, sendFileButton, openFilesButton);
        fileActions.setAlignment(Pos.CENTER_RIGHT);
        fileActions.setMinWidth(Region.USE_PREF_SIZE);
        sendClipboardButton.setId("send-clipboard-button");
        sendClipboardButton.getStyleClass().add("subtle");
        sendClipboardButton.setGraphic(AppTheme.icon(AppTheme.ICON_CLIPBOARD));
        sendClipboardButton.setGraphicTextGap(7);
        sendClipboardButton.setMinWidth(Region.USE_PREF_SIZE);
        sendClipboardButton.setTooltip(new Tooltip("Gửi nội dung văn bản trong clipboard máy tính sang điện thoại"));
        sendClipboardButton.setDisable(true);
        sendClipboardButton.setOnAction(e -> sendClipboardToPhone());
        clipboardStatusLabel.setWrapText(true);
        clipboardStatusLabel.getStyleClass().add("muted");
        disconnectButton.getStyleClass().add("danger");
        disconnectButton.setMinWidth(Region.USE_PREF_SIZE);
        disconnectButton.setOnAction(e -> disconnectDevice());
        Region disconnectSpacer = new Region();
        HBox.setHgrow(disconnectSpacer, Priority.ALWAYS);
        HBox disconnectRow = new HBox(12,
                AppTheme.label("Ngắt kết nối sẽ dừng chia sẻ ngay và tạo mã QR mới.", "muted"),
                disconnectSpacer, disconnectButton);
        disconnectRow.setAlignment(Pos.CENTER_LEFT);
        connectedCard = AppTheme.card(
                AppTheme.controlRow("Âm thanh máy tính", systemAudioStatus, systemAudioButton),
                AppTheme.divider(),
                AppTheme.controlRow("Truyền tệp P2P (SHA-256)", fileStatusLabel, fileActions),
                AppTheme.divider(),
                AppTheme.controlRow("Clipboard máy tính → điện thoại", clipboardStatusLabel, sendClipboardButton),
                AppTheme.divider(),
                new VBox(6,
                        AppTheme.label("Webcam & micro điện thoại", "section-title"),
                        mediaLabel,
                        AppTheme.label("Bật webcam hoặc micro tại tab Thiết bị trên điện thoại.", "muted")),
                AppTheme.divider(),
                disconnectRow);
        connectedCard.setMinWidth(0);
        connectedCard.setMaxWidth(Double.MAX_VALUE);
        VBox diagnostics = new VBox(8, protocolLabel, telemetryLabel, peerLabel, channelLabel, signalLabel, messagesLabel, touchLabel);
        connectionDetails = new TitledPane("Chi tiết kết nối", diagnostics);
        connectionDetails.setExpanded(false);
        VBox controls = new VBox(10, pairingCard, connectedCard, connectionDetails);
        controls.setMinWidth(0);
        HBox.setHgrow(controls, Priority.ALWAYS);

        VBox root = new VBox(10, statusBar, lanNoticeLabel, controls);
        root.getStyleClass().add("page");
        root.setMaxWidth(740);
        StackPane centered = new StackPane(root);
        centered.setAlignment(Pos.TOP_CENTER);
        ScrollPane connectPane = new ScrollPane(centered);
        connectPane.setFitToWidth(true);

        devicesView = new DevicesView(() -> db, name -> sessionActive && name.equals(currentDevice));
        Node devicesPane = devicesView.node();
        ScrollPane settingsPane = new ScrollPane(
                new SettingsView(db, SERVER, PUBLIC_URL, compatibleClicks, this::setCompatibleClicks).node());
        settingsPane.setFitToWidth(true);

        StackPane contentStack = new StackPane(connectPane, devicesPane, settingsPane);
        ToggleGroup navGroup = new ToggleGroup();
        ToggleButton navConnect = navButton("Kết nối", navGroup);
        ToggleButton navDevices = navButton("Thiết bị", navGroup);
        ToggleButton navSettings = navButton("Cài đặt", navGroup);
        navConnect.setSelected(true);
        Runnable syncNav = () -> {
            ToggleButton selected = (ToggleButton) navGroup.getSelectedToggle();
            setShown(connectPane, selected == navConnect);
            setShown(devicesPane, selected == navDevices);
            setShown(settingsPane, selected == navSettings);
            if (selected == navDevices) devicesView.refresh();
        };
        navGroup.selectedToggleProperty().addListener((obs, oldVal, newVal) -> {
            if (newVal == null) {
                oldVal.setSelected(true);
                return;
            }
            syncNav.run();
        });
        syncNav.run();
        HBox navSegment = new HBox(navConnect, navDevices, navSettings);
        navSegment.getStyleClass().add("nav-segment");
        navSegment.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);

        BorderPane header = new BorderPane();
        header.setLeft(brandGroup);
        header.setCenter(navSegment);
        header.setRight(checkButton);
        BorderPane.setAlignment(brandGroup, Pos.CENTER_LEFT);
        BorderPane.setAlignment(navSegment, Pos.CENTER);
        BorderPane.setAlignment(checkButton, Pos.CENTER_RIGHT);
        header.getStyleClass().add("app-header");

        BorderPane shell = new BorderPane(contentStack);
        shell.setTop(header);
        stage.setTitle("PocketDock");
        stage.setMinWidth(680);
        stage.setMinHeight(500);
        stage.setScene(AppTheme.apply(new Scene(shell, 780, 560)));
        stage.show();

        ticker = new Timeline(new KeyFrame(Duration.seconds(1), e -> tick()));
        ticker.setCycleCount(Timeline.INDEFINITE);
        ticker.play();

        connect();
    }

    @Override
    public void stop() {
        signalingGeneration++;
        cancelReconnectTimer();
        stopCountdown();
        if (peerCheck != null) peerCheck.stop();
        if (ticker != null) ticker.stop();
        endReason = "app_closed";
        closePeer();
        if (mouse != null) mouse.close();
        if (client != null) client.close();
        if (sessionCommands != null) sessionCommands.close();
        worker.execute(RtcRuntime::shutdown);
        gestureExecutor.shutdownNow();
        worker.shutdown();
        try {
            worker.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (db != null) db.close();
    }

    // ---------- kết nối máy chủ ----------

    private void connect() {
        cancelReconnectTimer();
        pendingApprovalDevice = null;
        resumeMode = false;
        sessionActive = false;
        phoneAway = false;
        resumeToken = null;
        closePeer();
        if (client != null) client.close();
        stopCountdown();
        showOnly(false, false, false);
        countdownLabel.setText("");
        setStatus("Đang kết nối tới máy chủ " + SERVER + " ...");
        client = newSignalingClient();
        client.connect(wsUri());
    }

    private SignalingClient newSignalingClient() {
        long generation = ++signalingGeneration;
        return new SignalingClient(new SignalingEvents(this,
                () -> generation == signalingGeneration, Platform::runLater), sessionCommands);
    }

    private URI wsUri() {
        String base = SERVER.replaceAll("/+$", "");
        return URI.create(base.replaceFirst("^http", "ws") + "/ws");
    }

    @Override
    public void onOpen() {
        if (resumeMode && sessionId != null && resumeToken != null) {
            JsonObject resume = new JsonObject();
            resume.addProperty("type", "resume");
            resume.addProperty("role", "desktop");
            resume.addProperty("sessionId", sessionId);
            resume.addProperty("resumeToken", resumeToken);
            client.send(resume);
        } else {
            client.send("create_session");
        }
    }

    @Override
    public void onMessage(JsonObject message) {
        String type = message.has("type") ? message.get("type").getAsString() : "";
        handle(type, message);
    }

    @Override
    public void onClosed(String reason) {
        connectionLost("Máy chủ đã đóng kết nối.");
    }

    @Override
    public void onError(Throwable error) {
        connectionLost("Không kết nối được máy chủ: " + rootMessage(error));
    }

    // ---------- xử lý tin nhắn (chạy trên luồng giao diện) ----------

    private void handle(String type, JsonObject m) {
        switch (type) {
            case "rmi_state" -> EventLog.add("RMI callback: phien " + str(m, "sessionId") + " -> " + str(m, "state"));
            case "rmi_callback_failed" -> {
                // The server has deleted this room; create a fresh session instead of resuming it.
                sessionActive = false;
                resumeMode = false;
                resumeToken = null;
            }
            case "session_created" -> {
                minimizeAfterPairing = false;
                sessionId = m.get("sessionId").getAsString();
                deviceGone = false;
                resumeToken = null;
                sessionActive = false;
                phoneAway = false;
                lastPeerRestartNs = null;
                reconnectAttempt = 0;
                iceServers = m.has("iceServers") && m.get("iceServers").isJsonArray()
                        ? m.getAsJsonArray("iceServers") : new JsonArray();
                showQr(m.get("sessionId").getAsString(),
                        m.get("token").getAsString(),
                        m.get("expiresInSec").getAsInt());
            }
            case "resume_info" -> {
                String token = str(m, "resumeToken");
                if (token != null) resumeToken = token;
                if (m.has("resumeWindowSec")) resumeWindowSec = m.get("resumeWindowSec").getAsInt();
                if (pendingApprovalDevice != null) {
                    String device = pendingApprovalDevice;
                    pendingApprovalDevice = null;
                    showOnly(false, false, true);
                    countdownLabel.setText("");
                    setStatus("Đã kết nối với: " + device);
                    EventLog.add("---- Phien moi: da cho phep thiet bi " + device + " ----");
                    currentDevice = device;
                    sessionActive = true;
                    phoneAway = false;
                    startPeer();
                    startDbSession(device);
                }
            }
            case "device_away" -> {
                phoneAway = true;
                if (m.has("resumeWindowSec")) resumeWindowSec = m.get("resumeWindowSec").getAsInt();
                EventLog.add("May chu bao: dien thoai tam vang, giu phong " + resumeWindowSec + " giay");
                setStatus("Điện thoại tạm vắng, đang chờ nối lại (tối đa " + resumeWindowSec + " giây)...");
            }
            case "device_back" -> {
                phoneAway = false;
                EventLog.add("May chu bao: dien thoai da quay lai");
                keepOrRestartPeer("dien thoai quay lai");
            }
            case "restart_request" -> {
                if (sessionActive && !phoneAway && !resumeMode
                        && (lastPeerRestartNs == null
                        || System.nanoTime() - lastPeerRestartNs >= PEER_RESTART_COOLDOWN_NS)) {
                    restartPeer("dien thoai bao ket noi truc tiep that bai");
                }
            }
            case "resumed" -> {
                resumeMode = false;
                cancelReconnectTimer();
                reconnectAttempt = 0;
                String token = str(m, "resumeToken");
                if (token != null) resumeToken = token;
                if (m.has("resumeWindowSec")) resumeWindowSec = m.get("resumeWindowSec").getAsInt();
                boolean phonePresent = m.has("phonePresent") && m.get("phonePresent").getAsBoolean();
                EventLog.add("May chu: da nhoi lai phong (dien thoai " + (phonePresent ? "con" : "dang vang") + ")");
                if (!phonePresent) {
                    phoneAway = true;
                    setStatus("Đã nối lại máy chủ, điện thoại đang tạm vắng...");
                } else {
                    phoneAway = false;
                    keepOrRestartPeer("nhoi lai phong");
                }
            }
            case "resume_rejected" -> {
                String reason = str(m, "reason");
                EventLog.add("May chu tu choi nhoi lai phong: " + reason);
                giveUpResume("may chu tu choi (" + reason + ")");
            }
            case "session_expired" -> {
                setStatus("Mã QR đã hết hạn, đang tạo mã mới...");
                client.send("create_session");
            }
            case "join_request" -> {
                if (!deviceGone && sessionId != null && (!m.has("sessionId") || sessionId.equals(str(m, "sessionId")))) {
                    EventLog.add("Yeu cau ghep noi: " + m.get("device").getAsString());
                    askApproval(m.get("device").getAsString());
                }
            }
            case "answer" -> {
                PeerSession p = peer;
                if (p != null && m.has("sdp")) {
                    String sdp = m.get("sdp").getAsString();
                    worker.execute(() -> p.handleAnswer(sdp));
                }
            }
            case "ice" -> {
                PeerSession p = peer;
                if (p != null && m.has("candidate")) {
                    String candidate = m.get("candidate").getAsString();
                    String mid = m.has("sdpMid") && !m.get("sdpMid").isJsonNull()
                            ? m.get("sdpMid").getAsString() : null;
                    int index = m.has("sdpMLineIndex") && !m.get("sdpMLineIndex").isJsonNull()
                            ? m.get("sdpMLineIndex").getAsInt() : 0;
                    worker.execute(() -> p.handleRemoteIce(mid, index, candidate));
                }
            }
            case "device_left" -> {
                deviceGone = true;
                EventLog.add("May chu bao: dien thoai da roi di");
                endReason = "phone_left";
                sessionActive = false;
                phoneAway = false;
                resumeToken = null;
                closePeer();
                if (pendingDialog != null) pendingDialog.close();
                setStatus("Thiết bị đã rời đi, đang tạo mã mới...");
                client.send("create_session");
            }
            default -> { }
        }
    }

    private void showQr(String sessionId, String token, int expiresInSec) {
        String link = JoinLink.build(PUBLIC_URL, sessionId, token);
        qrView.setImage(QrImage.render(link, 240));
        linkField.setText(link);
        linkHint.setText("Không quét được? Sao chép liên kết này gửi sang điện thoại:");
        showOnly(true, true, false);
        setStatus("Sẵn sàng ghép nối");
        String lan = AutoStack.lanNotice();
        lanNoticeLabel.setText(lan == null ? "" : lan);
        setShown(lanNoticeLabel, lan != null && !lan.isBlank());
        startCountdown(expiresInSec);
    }

    private void askApproval(String device) {
        stopCountdown();
        deviceGone = false;
        setStatus("Có thiết bị muốn kết nối: " + device);

        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.initOwner(stage);
        AppTheme.apply(alert.getDialogPane().getScene());
        alert.setTitle("PocketDock");
        alert.setHeaderText("Thiết bị “" + device + "” muốn kết nối");
        Label instruction = AppTheme.label("Chỉ cho phép nếu đó là thiết bị của bạn.", "muted");
        CheckBox minimize = new CheckBox("Thu nhỏ PocketDock khi điều khiển sẵn sàng");
        minimize.setSelected(SystemCheck.isMac() && MouseController.enabled());
        alert.getDialogPane().setContent(new VBox(10, instruction, minimize));
        ButtonType allow = new ButtonType("Cho phép", ButtonBar.ButtonData.OK_DONE);
        ButtonType deny = new ButtonType("Từ chối", ButtonBar.ButtonData.CANCEL_CLOSE);
        alert.getButtonTypes().setAll(allow, deny);

        pendingDialog = alert;
        Optional<ButtonType> result = alert.showAndWait();
        pendingDialog = null;

        if (deviceGone) return; // điện thoại đã rời trong lúc hộp thoại đang mở

        if (result.isPresent() && result.get() == allow) {
            minimizeAfterPairing = minimize.isSelected();
            pendingApprovalDevice = device;
            setStatus("Đang chờ máy chủ xác nhận cho phép: " + device);
            client.send("approve");
        } else {
            client.send("reject");
            setStatus("Đã từ chối thiết bị, đang tạo mã mới...");
            client.send("create_session");
        }
    }

    private void disconnectDevice() {
        endReason = "desktop_disconnect";
        resumeMode = false;
        sessionActive = false;
        phoneAway = false;
        resumeToken = null;
        closePeer();
        client.send("bye");
        setStatus("Đã ngắt kết nối thiết bị, đang tạo mã mới...");
        client.send("create_session");
    }

    private void connectionLost(String text) {
        pendingApprovalDevice = null;
        deviceGone = true;
        if (pendingDialog != null) pendingDialog.close();
        if (sessionActive && resumeToken != null && sessionId != null) {
            // Đang có điện thoại: giữ nguyên kết nối trực tiếp và thử nối lại phòng
            startResume(text);
            return;
        }
        endReason = "server_lost";
        closePeer();
        stopCountdown();
        countdownLabel.setText("");
        showOnly(false, false, false);
        setShown(retryButton, true);
        setStatus(text);
        scheduleRetry();
    }

    // ---------- nối trực tiếp với điện thoại ----------

    private void startPeer() {
        teardownPeer();
        peerStateCode = "NEW";
        protocolLabel.setText(sessionCommands != null ? sessionCommands.protocolSummary() : "");
        telemetryLabel.setText("Đang đo thông số mạng (RTT, bitrate, mất gói, tuyến ICE)…");
        peerLabel.setText("Kết nối trực tiếp: đang khởi tạo...");
        channelLabel.setText("Kênh điều khiển: chưa mở");
        webcamState = "Webcam điện thoại: tắt";
        micState = "Micro điện thoại: tắt";
        mediaLabel.setText(webcamState + "\n" + micState);
        signalLabel.setText("Tín hiệu điện thoại: chờ tin đầu tiên");
        messagesLabel.setText("");
        touchLabel.setText("Chạm từ điện thoại: chưa có");
        touchCount = 0;
        recentMessages.clear();
        lastSignalNs = 0;
        inGap = false;
        gapStartNs = 0;
        gapCount = 0;
        longestGapSec = 0;
        muteButton.setSelected(false);

        final int generation = peerGeneration;
        PeerSession session = new PeerSession(iceServers, new PeerSession.Listener() {
            @Override
            public void onSignal(JsonObject message) {
                deliverPeerEvent(generation, () -> {
                    SignalingClient c = client;
                    if (c != null) c.send(message);
                });
            }

            @Override
            public void onPeerState(String text) {
                EventLog.add("May tinh: " + text);
                deliverPeerEvent(generation, () -> peerLabel.setText(text));
            }

            @Override
            public void onPeerStateCode(String code) {
                if (generation == peerGeneration) peerStateCode = code;
            }

            @Override
            public void onChannelState(String text) {
                EventLog.add("May tinh: " + text);
                deliverPeerEvent(generation, () -> channelLabel.setText(text));
            }

            @Override
            public void onControlReady() {
                deliverPeerEvent(generation, () -> {
                    sendClipboardButton.setDisable(false);
                    if (!sessionActive || !minimizeAfterPairing) return;
                    minimizeAfterPairing = false;
                    stage.setIconified(true);
                });
            }

            @Override
            public void onControlMessage(String text) {
                if (GestureInput.isGesture(text)) {
                    // Cử chỉ đi thẳng sang luồng riêng, không chờ luồng giao diện (đang vẽ hình và hộp thoại)
                    lastSignalNs = System.nanoTime();
                    gestureExecutor.execute(() -> { if (generation == peerGeneration) handleGesture(text); });
                    return;
                }
                deliverPeerEvent(generation, () -> handleControlText(text));
            }

            @Override
            public boolean supportsRemoteInput() {
                return MouseController.enabled() && SystemCheck.isDesktopPlatform();
            }

            @Override
            public boolean supportsPermissionStatus() {
                return SystemCheck.isMac();
            }

            @Override
            public void onPermissionStatusRequest(Consumer<MacChecks.Permissions> reply) {
                worker.execute(() -> {
                    MacChecks.Permissions permissions = new MacChecks.Permissions(null, null);
                    try {
                        if (generation == peerGeneration) permissions = MacChecks.readPermissions();
                    } finally {
                        reply.accept(permissions);
                    }
                });
            }

            @Override
            public void onRemoteInput(RemoteInput.Command command, BooleanSupplier active, Consumer<Boolean> reply) {
                if (generation != peerGeneration) return;
                lastSignalNs = System.nanoTime();
                // Dùng chung hàng đợi với cử chỉ màn hình để giữ thứ tự khi đổi chế độ.
                gestureExecutor.execute(() -> {
                    if (generation != peerGeneration || !active.getAsBoolean()) return;
                    MouseController controller = mouseController(null);
                    if (controller == null) {
                        reply.accept(false);
                    } else {
                        controller.remoteInput(command, () -> generation == peerGeneration && active.getAsBoolean(), reply);
                    }
                });
            }

            @Override
            public void onRemoteMedia(String kind, boolean on, String detail) {
                deliverPeerEvent(generation, () -> handleRemoteMedia(kind, on, detail));
            }

            @Override
            public void onFileChannelState(boolean open) {
                deliverPeerEvent(generation, () -> sendFileButton.setDisable(!open));
            }

            @Override
            public void onFileStatus(String text) {
                deliverPeerEvent(generation, () -> fileStatusLabel.setText(text));
            }

            @Override
            public void onFileReceived(Path savedFile, String summary) {
                deliverPeerEvent(generation, () -> fileStatusLabel.setText(summary));
            }

            @Override
            public void onNetworkStats(NetworkStats.Snapshot snapshot) {
                deliverPeerEvent(generation, () -> telemetryLabel.setText(snapshot.formatTelemetry()));
            }
        });
        session.setRemoteVideoSink(frame -> {
            if (generation == peerGeneration) videoView.onVideoFrame(frame);
            else frame.release();
        });
        peer = session;
        systemAudioButton.setDisable(true);
        final boolean audioEnabled = systemAudioEnabled;

        worker.execute(() -> {
            try {
                session.setScreenQuality(db != null
                        ? db.getSetting(SettingsView.KEY_QUALITY, "720p") : "720p");
                session.setSystemAudioEnabled(audioEnabled);
                session.start();
                deliverPeerEvent(generation, () -> systemAudioButton.setDisable(false));
            } catch (Throwable t) {
                deliverPeerEvent(generation, () -> peerLabel.setText("Lỗi khởi tạo WebRTC: " + rootMessage(t)));
            }
        });
    }

    private void deliverPeerEvent(int generation, Runnable event) {
        if (generation != peerGeneration) return;
        Platform.runLater(() -> { if (generation == peerGeneration) event.run(); });
    }

    // ---------- tự nối lại khi mất kết nối máy chủ ----------

    private static String str(JsonObject m, String key) {
        return m.has(key) && !m.get(key).isJsonNull() ? m.get(key).getAsString() : null;
    }

    /** Kết nối trực tiếp còn tốt: trạng thái đã nối và vừa nhận được tin từ điện thoại. */
    private boolean peerHealthy() {
        return peer != null
                && "CONNECTED".equals(peerStateCode)
                && lastSignalNs != 0
                && (System.nanoTime() - lastSignalNs) / 1e9 <= 6;
    }

    /**
     * Điện thoại hoặc phòng vừa nối lại: kết nối trực tiếp còn tốt thì giữ. Nếu chưa chắc (nhịp tim cuối đã cũ
     * vì điện thoại vừa mở lại trang) thì chờ tối đa 5 giây cho nhịp tim đầu tiên rồi mới quyết định dựng lại.
     */
    private void keepOrRestartPeer(String reason) {
        if (peerCheck != null) peerCheck.stop();
        if (peerHealthy()) {
            EventLog.add("Giu nguyen ket noi truc tiep");
            setStatus("Đã kết nối với: " + currentDevice);
            return;
        }
        if (peer == null || "FAILED".equals(peerStateCode) || "CLOSED".equals(peerStateCode)) {
            restartPeer(reason);
            return;
        }
        EventLog.add("Cho nhip tim dien thoai toi da 5 giay truoc khi quyet dinh dung lai");
        int[] left = {5};
        peerCheck = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
            if (!sessionActive || phoneAway) {
                peerCheck.stop();
            } else if (peerHealthy()) {
                peerCheck.stop();
                EventLog.add("Giu nguyen ket noi truc tiep (nhip tim da tro lai)");
                setStatus("Đã kết nối với: " + currentDevice);
            } else if (--left[0] <= 0) {
                peerCheck.stop();
                restartPeer(reason);
            }
        }));
        peerCheck.setCycleCount(Timeline.INDEFINITE);
        peerCheck.play();
    }

    /** Dựng lại kết nối trực tiếp mà vẫn giữ nguyên phiên (không ghi đóng phiên vào CSDL). */
    private void restartPeer(String reason) {
        if (peerCheck != null) peerCheck.stop();
        lastPeerRestartNs = System.nanoTime();
        EventLog.add("Dung lai ket noi truc tiep: " + reason);
        SignalingClient c = client;
        if (c != null) c.send("restart");
        startPeer();
        setStatus("Đã kết nối với: " + currentDevice);
    }

    private void startResume(String reason) {
        if (!resumeMode) {
            resumeMode = true;
            reconnectAttempt = 0;
            resumeDeadlineNs = System.nanoTime() + resumeWindowSec * 1_000_000_000L;
            EventLog.add("Mat ket noi may chu (" + reason + "), thu nhoi lai phong trong " + resumeWindowSec + " giay");
        }
        scheduleResumeAttempt();
    }

    private void scheduleResumeAttempt() {
        cancelReconnectTimer();
        long left = (resumeDeadlineNs - System.nanoTime()) / 1_000_000_000L;
        if (left <= 0) {
            giveUpResume("het thoi gian giu phong");
            return;
        }
        int delay = Math.min(1 << Math.min(reconnectAttempt, 3), 8);
        reconnectAttempt++;
        setStatus("Mất kết nối máy chủ, thử nối lại sau " + delay + " giây (còn khoảng " + left + " giây giữ phòng)");
        reconnectTimer = new Timeline(new KeyFrame(Duration.seconds(delay), e -> doResumeConnect()));
        reconnectTimer.play();
    }

    private void doResumeConnect() {
        if (!resumeMode) return;
        SignalingClient old = client;
        if (old != null) old.close();
        client = newSignalingClient();
        client.connect(wsUri());
    }

    /** Không nối lại được phòng cũ: bỏ phiên cũ và tạo mã QR mới. */
    private void giveUpResume(String why) {
        EventLog.add("Bo nhoi lai phong: " + why);
        resumeMode = false;
        sessionActive = false;
        phoneAway = false;
        resumeToken = null;
        endReason = "server_lost";
        closePeer();
        connect();
    }

    /** Chưa có điện thoại: tự thử kết nối lại máy chủ, khoảng chờ tăng dần 2, 4, 8, 15 giây. */
    private void scheduleRetry() {
        cancelReconnectTimer();
        int delay = Math.min(2 << Math.min(reconnectAttempt, 3), 15);
        reconnectAttempt++;
        statusLabel.setText(statusLabel.getText() + " Tự thử lại sau " + delay + " giây.");
        reconnectTimer = new Timeline(new KeyFrame(Duration.seconds(delay), e -> connect()));
        reconnectTimer.play();
    }

    private void cancelReconnectTimer() {
        if (reconnectTimer != null) {
            reconnectTimer.stop();
            reconnectTimer = null;
        }
    }

    // ---------- kiểm tra hệ thống ----------

    private void showSystemCheck() {
        if (checkView == null) {
            checkView = new SystemCheckView(stage, () -> {
                Rectangle2D screen = Screen.getPrimary().getBounds();
                String screenInfo = (int) screen.getWidth() + "x" + (int) screen.getHeight()
                        + ", phóng " + Math.round(Screen.getPrimary().getOutputScaleX() * 100) + "%";
                return new SystemCheck.Context(SERVER, PUBLIC_URL, db, screenInfo, AppPaths.results().toAbsolutePath());
            });
        }
        checkView.show();
    }

    // ---------- cơ sở dữ liệu SQLite ----------

    private void openDatabase() {
        try {
            db = Database.open(Database.defaultPath());
            db.closeStaleSessions();
            EventLog.add("CSDL: " + db.path() + ", " + db.countDevices() + " thiet bi, " + db.countSessions() + " phien");
        } catch (RuntimeException e) {
            db = null;
            EventLog.add("Khong mo duoc CSDL: " + rootMessage(e));
        }
    }

    private void startDbSession(String device) {
        if (db == null) return;
        try {
            dbSessionId = db.startSession(device);
            if (devicesView != null) devicesView.refresh();
        } catch (RuntimeException e) {
            dbSessionId = -1;
            EventLog.add("Khong ghi duoc phien vao CSDL: " + rootMessage(e));
        }
    }

    private void endDbSession() {
        String reason = endReason;
        endReason = "closed";
        if (db == null || dbSessionId < 0) return;
        long id = dbSessionId;
        dbSessionId = -1;
        try {
            db.endSession(id, reason);
            if (devicesView != null) devicesView.refresh();
            EventLog.add("CSDL: dong phien " + id + " (" + reason + ")");
        } catch (RuntimeException e) {
            EventLog.add("Khong dong duoc phien trong CSDL: " + rootMessage(e));
        }
    }

    /** Gọi trên luồng giao diện. */
    private void closePeer() {
        minimizeAfterPairing = false;
        endDbSession();
        teardownPeer();
    }

    /** Chỉ đóng kết nối trực tiếp hiện tại, không kết thúc phiên (dùng khi dựng lại kết nối). */
    private void teardownPeer() {
        peerGeneration++;
        PeerSession p = peer;
        peer = null;
        MouseController mc = mouse;
        if (mc != null) mc.releaseAll();
        if (p != null) worker.execute(p::close);
        resetMediaUi();
    }

    private void resetMediaUi() {
        systemAudioButton.setDisable(true);
        sendFileButton.setDisable(true);
        sendClipboardButton.setDisable(true);
        fileStatusLabel.setText("Chờ mở kênh truyền tệp P2P…");
        clipboardStatusLabel.setText("Gửi nhanh văn bản đang sao chép trên máy tính sang điện thoại.");
        if (previewStage != null) previewStage.hide();
        videoView.clear();
        lastFrames = videoView.framesTotal();
        lastSignalNs = 0;
        webcamState = "Webcam điện thoại: tắt";
        micState = "Micro điện thoại: tắt";
        mediaLabel.setText("");
        signalLabel.setText("");
    }

    private void handleControlText(String text) {
        lastSignalNs = System.nanoTime();
        MouseController alive = mouse;
        if (alive != null) alive.keepAlive();
        if (text.contains("\"hb\"")) return; // nhịp tim chỉ dùng để theo dõi, không hiện ra
        if (GestureInput.isGesture(text)) {
            handleGesture(text);
            return;
        }
        if (text.contains("\"touch\"")) {
            handleTouch(text);
            return;
        }
        EventLog.add("Dien thoai: " + text);
        recentMessages.addLast(text);
        while (recentMessages.size() > 4) recentMessages.removeFirst();
        messagesLabel.setText("Tin nhắn từ điện thoại:\n" + String.join("\n", recentMessages));
    }

    /** Cử chỉ đã được điện thoại nhận diện (chạm, giữ, kéo, cuộn, thu phóng): dịch thành thao tác con trỏ. Chạy ngoài luồng giao diện. */
    private void handleGesture(String text) {
        try {
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            MouseController mc = mouseController(null); // luồng này không được gọi JavaFX Screen
            if (mc == null) return;
            String kind = GestureInput.handle(o, mc.bounds(), mc);
            if (kind == null) {
                EventLog.add("Cu chi khong hop le: " + text);
                return;
            }
            long now = System.nanoTime();
            if (kind.equals("scroll")) trackScroll(o, now);
            else if (!kind.equals("drag") && !kind.equals("zoom") && !kind.equals("hover")) EventLog.add("Cu chi: " + kind);
            touchCount++;
            if (now - lastGestureLabelNs > 250_000_000L) { // tránh bắt giao diện vẽ lại 60 lần mỗi giây
                lastGestureLabelNs = now;
                long count = touchCount;
                Platform.runLater(() -> touchLabel.setText("Cử chỉ từ điện thoại: " + count + " tin, mới nhất: " + kind));
            }
        } catch (RuntimeException e) {
            EventLog.add("Loi khi xu ly cu chi (" + e + "): " + text);
        }
    }

    /** Đo độ đều của tin cuộn đến: nhật ký cuối mỗi lần cuộn để biết khựng do mạng hay do nơi khác. */
    private void trackScroll(JsonObject o, long now) {
        String phase = o.has("p") ? o.get("p").getAsString() : "c";
        if (phase.equals("b") || scrollMessages == 0) {
            EventLog.add("Cu chi: cuon bat dau");
            scrollMessages = 0;
            scrollMaxGapNs = 0;
            scrollFirstNs = now;
        } else if (scrollLastNs != 0) {
            scrollMaxGapNs = Math.max(scrollMaxGapNs, now - scrollLastNs);
        }
        scrollMessages++;
        scrollLastNs = now;
        if (phase.equals("e") && scrollMessages > 3) {
            double spanMs = (now - scrollFirstNs) / 1e6;
            EventLog.add(String.format(java.util.Locale.ROOT, "Cuon: %d tin trong %.0f ms (trung binh %.1f ms/tin), khoang cach lon nhat %.0f ms",
                    scrollMessages, spanMs, spanMs / Math.max(1, scrollMessages - 1), scrollMaxGapNs / 1e6));
            scrollMessages = 0;
            scrollLastNs = 0;
        }
    }

    /** Nhận tọa độ chạm từ điện thoại, đổi sang tọa độ màn hình, ghi log và điều khiển chuột thật khi được bật. */
    private void handleTouch(String text) {
        try {
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            String action = o.get("a").getAsString();
            double nx = o.get("x").getAsDouble();
            double ny = o.get("y").getAsDouble();
            Rectangle2D screen = Screen.getPrimary().getBounds();
            TouchMapper.Bounds bounds = new TouchMapper.Bounds(
                    (int) screen.getMinX(), (int) screen.getMinY(),
                    (int) screen.getWidth(), (int) screen.getHeight());
            MouseController mc = mouseController(bounds);
            if (mc != null) bounds = mc.bounds();
            var point = TouchMapper.map(nx, ny, bounds);
            if (point.isEmpty()) return;
            int touchId = o.has("id") ? o.get("id").getAsInt() : 0;
            if (mc != null) mc.handle(action, touchId, point.get());
            touchCount++;
            String line = action + " (" + nx + ", " + ny + ") -> màn hình (" + point.get().x + ", " + point.get().y + ")";
            touchLabel.setText("Chạm từ điện thoại: " + touchCount + " tin, mới nhất: " + line);
            if (!"move".equals(action)) {
                EventLog.add("Cham: " + action + " (" + nx + ", " + ny + ") -> (" + point.get().x + ", " + point.get().y + ")");
            }
        } catch (RuntimeException e) {
            EventLog.add("Tin cham khong hop le: " + text);
        }
    }

    /** Tạo bộ điều khiển chuột ở lần chạm đầu tiên. Trả về null nếu không bật (chỉ ghi log). */
    /** Dòng nhật ký mô tả vùng chuột. javafxBounds có thể null khi gọi từ luồng không phải luồng giao diện. */
    static String mouseLog(TouchMapper.Bounds awt, TouchMapper.Bounds javafxBounds) {
        return "Chuot: dieu khien that; vung AWT " + awt.x() + "," + awt.y() + " " + awt.width() + "x" + awt.height()
                + (javafxBounds == null ? "" : ", vung JavaFX " + javafxBounds.x() + "," + javafxBounds.y() + " "
                + javafxBounds.width() + "x" + javafxBounds.height());
    }

    private synchronized MouseController mouseController(TouchMapper.Bounds javafxBounds) {
        if (!mouseTried) {
            mouseTried = true;
            mouse = MouseController.tryCreate();
            if (mouse != null) {
                mouse.setCompatibleClicks(compatibleClicks);
                TouchMapper.Bounds awt = mouse.bounds();
                EventLog.add(mouseLog(awt, javafxBounds));
            } else {
                EventLog.add("Chuot: khong dieu khien chuot that (chi ghi log)");
            }
        }
        return mouse;
    }

    private synchronized void setCompatibleClicks(boolean enabled) {
        compatibleClicks = enabled;
        if (mouse != null) mouse.setCompatibleClicks(enabled);
    }

    private void handleRemoteMedia(String kind, boolean on, String detail) {
        String suffix = detail.isEmpty() ? "" : " (" + detail + ")";
        if ("webcam".equals(kind)) {
            webcamState = "Webcam điện thoại: " + (on ? "đang bật" : "tắt") + suffix;
            if (on) {
                ensurePreview();
                previewStage.show();
                previewStage.toFront();
            } else if (previewStage != null) {
                previewStage.hide();
            }
        } else if ("mic".equals(kind)) {
            micState = "Micro điện thoại: " + (on ? "đang bật" : "tắt") + suffix;
        }
        mediaLabel.setText(webcamState + "\n" + micState);
        EventLog.add("Dien thoai: " + kind + (on ? " BAT " : " TAT ") + detail);
    }

    // ---------- cửa sổ webcam ----------

    private void ensurePreview() {
        if (previewStage != null) return;

        ImageView view = videoView.getNode();
        view.setPreserveRatio(true);
        // The group includes the rotated bounds in layout and mirrors the final
        // upright picture horizontally, including portrait camera frames.
        Group picture = new Group(view);
        StackPane center = new StackPane(picture);
        center.setStyle("-fx-background-color: black;");
        center.setMinSize(0, 0);
        var quarterTurn = Bindings.createBooleanBinding(
                () -> Math.floorMod((int) view.getRotate(), 180) != 0, view.rotateProperty());
        view.fitWidthProperty().bind(Bindings.when(quarterTurn)
                .then(center.heightProperty()).otherwise(center.widthProperty()));
        view.fitHeightProperty().bind(Bindings.when(quarterTurn)
                .then(center.widthProperty()).otherwise(center.heightProperty()));

        picture.setScaleX(flipBox.isSelected() ? -1 : 1);
        flipBox.selectedProperty().addListener((o, was, now) -> picture.setScaleX(now ? -1 : 1));
        muteButton.selectedProperty().addListener((o, was, now) -> {
            muteButton.setText(now ? "Bật lại tiếng micro điện thoại" : "Tắt tiếng micro điện thoại");
            setPhoneMicMuted(now);
        });
        Label warning = AppTheme.label("Dùng tai nghe để tránh bị hú", "muted");
        Region previewSpacer = new Region();
        HBox.setHgrow(previewSpacer, Priority.ALWAYS);
        previewInfo.getStyleClass().add("mono-box");

        HBox bar = new HBox(14, previewInfo, warning, previewSpacer, flipBox, muteButton);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("preview-bar");

        BorderPane pane = new BorderPane(center);
        pane.setBottom(bar);

        previewStage = new Stage();
        AppTheme.applyIcon(previewStage);
        previewStage.setTitle("Webcam từ điện thoại");
        previewStage.setScene(AppTheme.apply(new Scene(pane, 840, 540)));
    }

    private void setPhoneMicMuted(boolean muted) {
        PeerSession p = peer;
        if (p != null) worker.execute(() -> p.setRemoteAudioVolume(muted ? 0.0 : 1.0));
    }

    // ---------- bộ đếm 1 giây: thống kê hình và theo dõi nhịp tim ----------

    private void tick() {
        if (previewStage != null && previewStage.isShowing()) {
            long total = videoView.framesTotal();
            long fps = total - lastFrames;
            lastFrames = total;
            previewInfo.setText(videoView.width() + "x" + videoView.height() + ", " + fps + " khung hình/giây");
        }

        long signalNs = lastSignalNs;
        if (peer == null || signalNs == 0) return;
        double gap = (System.nanoTime() - signalNs) / 1e9;
        if (gap > 6) {
            if (!inGap) {
                inGap = true;
                gapStartNs = signalNs;
                EventLog.add("MAT TIN HIEU tu dien thoai (qua 6 giay khong co tin)");
            }
            signalLabel.setText("Tín hiệu điện thoại: im lặng " + (int) gap + " giây" + gapSummary());
        } else {
            if (inGap) {
                inGap = false;
                gapCount++;
                double silenceSec = Math.max(6.0, (signalNs - gapStartNs) / 1e9);
                longestGapSec = Math.max(longestGapSec, silenceSec);
                EventLog.add("Tin hieu dien thoai tro lai (im lang khoang " + Math.round(silenceSec) + " giay)");
            }
            signalLabel.setText("Tín hiệu điện thoại: bình thường" + gapSummary());
        }
    }

    private String gapSummary() {
        return gapCount == 0 ? "" : " (đã mất " + gapCount + " lần, lâu nhất khoảng " + Math.round(longestGapSec) + " giây)";
    }

    // ---------- đồng hồ đếm ngược ----------

    private void startCountdown(int seconds) {
        stopCountdown();
        secondsLeft = seconds;
        updateCountdownLabel();
        countdown = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
            secondsLeft--;
            updateCountdownLabel();
        }));
        countdown.setCycleCount(Timeline.INDEFINITE);
        countdown.play();
    }

    private void stopCountdown() {
        if (countdown != null) countdown.stop();
    }

    private void updateCountdownLabel() {
        if (secondsLeft > 0) {
            countdownLabel.setText(String.format("Mã hết hạn sau %d:%02d", secondsLeft / 60, secondsLeft % 60));
        } else {
            countdownLabel.setText("Mã đã hết hạn, đang làm mới...");
        }
    }

    // ---------- tiện ích giao diện ----------

    private void updateSystemAudioUi() {
        systemAudioButton.setSelected(systemAudioEnabled);
        systemAudioButton.setText(systemAudioEnabled ? "Tắt truyền âm thanh" : "Bật truyền âm thanh");
        systemAudioButton.setAccessibleText(systemAudioEnabled
                ? "Âm thanh máy tính đang bật. Bấm để tắt truyền." : "Âm thanh máy tính đang tắt. Bấm để bật truyền.");
        systemAudioStatus.setText(systemAudioEnabled
                ? "Đã bật truyền. Bấm Bật tiếng trên điện thoại để nghe."
                : "Đã tắt truyền âm thanh. Màn hình, webcam và micro vẫn hoạt động.");
    }

    private void sendClipboardToPhone() {
        PeerSession session = peer;
        if (session == null) return;
        String text = Clipboard.getSystemClipboard().getString();
        if (text == null || text.isBlank()) {
            clipboardStatusLabel.setText("Bộ nhớ tạm máy tính đang trống (hãy sao chép văn bản trước).");
            return;
        }
        String trimmed = text.length() > PeerSession.MAX_CLIPBOARD_CHARS
                ? text.substring(0, PeerSession.MAX_CLIPBOARD_CHARS) : text;
        if (!session.sendClipboard(trimmed)) {
            clipboardStatusLabel.setText("Kênh điều khiển chưa mở để gửi clipboard.");
            return;
        }
        String preview = trimmed.replaceAll("\\s+", " ").trim();
        if (preview.length() > 48) preview = preview.substring(0, 48) + "…";
        clipboardStatusLabel.setText("Đã gửi (" + trimmed.length() + " ký tự): “" + preview + "”");
        EventLog.add("Clipboard -> dien thoai (" + trimmed.length() + " ky tu)");
    }

    private void chooseAndSendFile() {
        PeerSession session = peer;
        if (session == null) return;
        FileChooser chooser = new FileChooser();
        chooser.setTitle("Chọn tệp gửi sang điện thoại (tối đa 50 MB)");
        java.io.File chosen = chooser.showOpenDialog(stage);
        if (chosen != null) session.sendFile(chosen.toPath());
    }

    private void openFilesFolder() {
        Path dir = FileTransfer.defaultInboxDir();
        worker.execute(() -> {
            try {
                java.nio.file.Files.createDirectories(dir);
                if (SystemCheck.isMac()) {
                    new ProcessBuilder("open", dir.toString()).start();
                } else if (java.awt.Desktop.isDesktopSupported()) {
                    java.awt.Desktop.getDesktop().open(dir.toFile());
                }
            } catch (Exception e) {
                Platform.runLater(() -> fileStatusLabel.setText("Thư mục nhận tệp: " + dir));
            }
        });
    }

    private void changeSystemAudio() {
        PeerSession session = peer;
        if (session == null) { updateSystemAudioUi(); return; }
        boolean enabled = systemAudioButton.isSelected();
        int generation = peerGeneration;
        systemAudioButton.setDisable(true);
        worker.execute(() -> {
            try {
                session.setSystemAudioEnabled(enabled);
                deliverPeerEvent(generation, () -> {
                    systemAudioEnabled = enabled;
                    updateSystemAudioUi();
                    systemAudioButton.setDisable(false);
                });
            } catch (RuntimeException error) {
                deliverPeerEvent(generation, () -> {
                    updateSystemAudioUi();
                    systemAudioStatus.setText("Không đổi được âm thanh. Hãy thử lại hoặc kết nối lại thiết bị.");
                    systemAudioButton.setDisable(false);
                });
                EventLog.add("Khong doi duoc am thanh may tinh: " + rootMessage(error));
            }
        });
    }

    private void showOnly(boolean qr, boolean link, boolean connected) {
        setShown(pairingCard, qr);
        setShown(connectedCard, connected);
        setShown(connectionDetails, connected);
        setShown(qrView, qr);
        setShown(linkHint, link);
        setShown(linkField, link);
        setShown(disconnectButton, connected);
        setShown(peerLabel, connected);
        setShown(channelLabel, connected);
        setShown(protocolLabel, connected);
        setShown(telemetryLabel, connected);
        setShown(mediaLabel, connected);
        setShown(signalLabel, connected);
        setShown(messagesLabel, connected);
        setShown(touchLabel, connected);
        setShown(retryButton, false);
    }

    private static ToggleButton navButton(String title, ToggleGroup group) {
        ToggleButton button = new ToggleButton(title);
        button.setToggleGroup(group);
        button.getStyleClass().setAll("nav-tab");
        return button;
    }

    private static void setShown(Node node, boolean on) {
        node.setVisible(on);
        node.setManaged(on);
    }

    private void setStatus(String text) {
        statusLabel.setText(text);
        statusLabel.getStyleClass().removeAll("status-error", "status-waiting");
        if (statusBar != null) statusBar.getStyleClass().removeAll("status-bar-error", "status-bar-waiting");
        if (text.startsWith("Không") || text.startsWith("Lỗi") || text.startsWith("Mất")) {
            statusLabel.getStyleClass().add("status-error");
            if (statusBar != null) statusBar.getStyleClass().add("status-bar-error");
        } else if (text.startsWith("Đang") || text.startsWith("Chờ") || text.startsWith("Điện thoại tạm")) {
            statusLabel.getStyleClass().add("status-waiting");
            if (statusBar != null) statusBar.getStyleClass().add("status-bar-waiting");
        }
    }

    private static String env(String key, String fallback) {
        String forced = AutoStack.override(key);
        if (forced != null) return forced;
        String value = System.getenv(key);
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private static String rootMessage(Throwable error) {
        Throwable t = error;
        while (t.getCause() != null) t = t.getCause();
        return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
    }
}
