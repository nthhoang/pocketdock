// Chuong trinh phu cua PocketDock tren macOS: lay am thanh dang phat cua may bang ScreenCaptureKit
// (macOS 13 tro len), doi sang 16-bit, 48 kHz, 2 kenh va ghi ra stdout tung khuc 10 ms (1920 byte),
// deu dan theo dong ho. Cung giao thuc voi PocketDock.AudioHelper.exe (C#, WASAPI) tren Windows.
// Khi chua co quyen hoac chua lay duoc tieng thi ghi khuc im lang de ben nhan luon co nhip deu.
// Nhat ky (chu khong dau) di ra stderr. Thoat khi ben nhan dong ong dan.
//
// Tham so:
//   --version                 in phien ban
//   --probe                   thu mo nguon am thanh he thong roi in "OK ..." hoac "LOI ..."
//   --permissions             in "screen=yes|no accessibility=yes|no"
//   --request-screen          hien hop thoai xin quyen Ghi man hinh (Screen Recording)
//   --request-accessibility   hien hop thoai xin quyen Tro nang (Accessibility) de dieu khien chuot
//   (khong tham so)           chay lien tuc

import AppKit
import ApplicationServices
import CoreGraphics
import CoreMedia
import Foundation
import ScreenCaptureKit

let outRate = 48_000
let chunkMs = 10
let chunkFrames = 480            // 10 ms o 48 kHz
let chunkSamples = chunkFrames * 2
let chunkBytes = chunkSamples * 2 // 1920 byte

// MARK: - Nhat ky

var lastLogText = ""
var lastLogTime = Date.distantPast
let logLock = NSLock()

func log(_ text: String) {
    logLock.lock()
    defer { logLock.unlock() }
    let now = Date()
    if text == lastLogText && now.timeIntervalSince(lastLogTime) < 30 { return } // tranh lap lai moi giay
    lastLogText = text
    lastLogTime = now
    FileHandle.standardError.write((text + "\n").data(using: .utf8)!)
}

// MARK: - Quyen

func screenPermission() -> Bool { CGPreflightScreenCaptureAccess() }
func accessibilityPermission() -> Bool { AXIsProcessTrusted() }

// MARK: - Bo dem vong (mau Int16 xen ke trai/phai)

final class SampleRing {
    private var storage: [Int16]
    private var readIndex = 0
    private var count = 0
    private let lock = NSLock()

    init(capacity: Int) { storage = [Int16](repeating: 0, count: capacity) }

    var buffered: Int {
        lock.lock(); defer { lock.unlock() }
        return count
    }

    func clear() {
        lock.lock(); defer { lock.unlock() }
        readIndex = 0
        count = 0
    }

    /// Ghi them; day thi bo phan cu nhat.
    func write(_ samples: [Int16]) {
        lock.lock(); defer { lock.unlock() }
        let cap = storage.count
        for s in samples {
            if count == cap {
                readIndex = (readIndex + 1) % cap
                count -= 1
            }
            storage[(readIndex + count) % cap] = s
            count += 1
        }
    }

    /// Doc dung n mau vao dest (con thieu thi dien 0). Tra ve so mau that.
    func read(into dest: inout [Int16], n: Int) -> Int {
        lock.lock(); defer { lock.unlock() }
        let cap = storage.count
        let take = min(n, count)
        for i in 0..<take { dest[i] = storage[(readIndex + i) % cap] }
        for i in take..<n { dest[i] = 0 }
        readIndex = (readIndex + take) % cap
        count -= take
        return take
    }
}

// MARK: - Doi dinh dang tu CMSampleBuffer sang Int16 48 kHz 2 kenh

func floatToInt16(_ v: Float) -> Int16 {
    let c = max(-1.0, min(1.0, v))
    return Int16(c * 32767.0)
}

/// Doc mot CMSampleBuffer am thanh, tra ve mau Int16 xen ke 2 kenh o 48 kHz.
func convert(_ sb: CMSampleBuffer) -> [Int16]? {
    guard let fmt = CMSampleBufferGetFormatDescription(sb),
          let asbdPtr = CMAudioFormatDescriptionGetStreamBasicDescription(fmt) else { return nil }
    let asbd = asbdPtr.pointee
    let frames = CMSampleBufferGetNumSamples(sb)
    if frames <= 0 { return nil }

    var sizeNeeded = 0
    var status = CMSampleBufferGetAudioBufferListWithRetainedBlockBuffer(
        sb, bufferListSizeNeededOut: &sizeNeeded, bufferListOut: nil, bufferListSize: 0,
        blockBufferAllocator: nil, blockBufferMemoryAllocator: nil, flags: 0, blockBufferOut: nil)
    if status != noErr || sizeNeeded <= 0 { return nil }

    let raw = UnsafeMutableRawPointer.allocate(byteCount: sizeNeeded, alignment: 16)
    defer { raw.deallocate() }
    let ablPtr = raw.bindMemory(to: AudioBufferList.self, capacity: 1)
    var block: CMBlockBuffer?
    status = CMSampleBufferGetAudioBufferListWithRetainedBlockBuffer(
        sb, bufferListSizeNeededOut: nil, bufferListOut: ablPtr, bufferListSize: sizeNeeded,
        blockBufferAllocator: kCFAllocatorDefault, blockBufferMemoryAllocator: kCFAllocatorDefault,
        flags: UInt32(kCMSampleBufferFlag_AudioBufferList_Assure16ByteAlignment), blockBufferOut: &block)
    if status != noErr { return nil }

    let buffers = UnsafeMutableAudioBufferListPointer(ablPtr)
    let isFloat = (asbd.mFormatFlags & kAudioFormatFlagIsFloat) != 0
    let nonInterleaved = (asbd.mFormatFlags & kAudioFormatFlagIsNonInterleaved) != 0
    let bits = Int(asbd.mBitsPerChannel)
    let channels = max(1, Int(asbd.mChannelsPerFrame))

    // Lay mau thu f cua kenh ch duoi dang Float -1..1
    func sample(_ f: Int, _ ch: Int) -> Float {
        let bufIndex = nonInterleaved ? min(ch, buffers.count - 1) : 0
        guard bufIndex >= 0, let data = buffers[bufIndex].mData else { return 0 }
        let idx = nonInterleaved ? f : f * channels + ch
        if isFloat && bits == 32 {
            return data.assumingMemoryBound(to: Float.self)[idx]
        } else if bits == 16 {
            return Float(data.assumingMemoryBound(to: Int16.self)[idx]) / 32768.0
        } else if bits == 32 {
            return Float(data.assumingMemoryBound(to: Int32.self)[idx]) / 2147483648.0
        }
        return 0
    }

    let left = 0
    let right = channels > 1 ? 1 : 0
    let inRate = asbd.mSampleRate > 0 ? asbd.mSampleRate : Double(outRate)
    var out: [Int16] = []
    if Int(inRate) == outRate {
        out.reserveCapacity(frames * 2)
        for f in 0..<frames {
            out.append(floatToInt16(sample(f, left)))
            out.append(floatToInt16(sample(f, right)))
        }
    } else {
        // Doi tan so don gian bang noi suy tuyen tinh (chi dung khi he thong khong cho 48 kHz)
        let outFrames = Int(Double(frames) * Double(outRate) / inRate)
        out.reserveCapacity(outFrames * 2)
        for o in 0..<outFrames {
            let pos = Double(o) * inRate / Double(outRate)
            let i0 = min(frames - 1, Int(pos))
            let i1 = min(frames - 1, i0 + 1)
            let t = Float(pos - Double(i0))
            for ch in [left, right] {
                let v = sample(i0, ch) * (1 - t) + sample(i1, ch) * t
                out.append(floatToInt16(v))
            }
        }
    }
    return out
}

// MARK: - Phien thu ScreenCaptureKit

final class Capture: NSObject, SCStreamOutput, SCStreamDelegate {
    let ring: SampleRing
    private var stream: SCStream?
    private let audioQueue = DispatchQueue(label: "pocketdock.audio")
    private let videoQueue = DispatchQueue(label: "pocketdock.video")
    private let stateLock = NSLock()
    private var _running = false
    private var _faulted = false
    private var cancelled = false
    var running: Bool { stateLock.lock(); defer { stateLock.unlock() }; return _running }
    var faulted: Bool { stateLock.lock(); defer { stateLock.unlock() }; return _faulted }
    var formatText = ""

    /// Start đã quá thời gian chờ: nếu luồng vẫn bật được sau đó thì phải tắt ngay, tránh luồng mồ côi ghi chung bộ đệm.
    private func cancelStart() {
        stateLock.lock(); cancelled = true; stateLock.unlock()
    }

    init(ring: SampleRing) { self.ring = ring }

    /// Mo luong thu. Goi tu luong bat ky; cho toi da timeout giay.
    func start(timeout: Double = 8) -> String? {
        let done = DispatchSemaphore(value: 0)
        var failure: String?
        SCShareableContent.getExcludingDesktopWindows(false, onScreenWindowsOnly: true) { content, error in
            guard let content = content, let display = content.displays.first else {
                failure = "khong lay duoc danh sach man hinh (\(error?.localizedDescription ?? "khong ro")); "
                    + "can quyen Ghi man hinh (Screen Recording)"
                done.signal()
                return
            }
            // Bo tieng cua chinh PocketDock (tien trinh cha) de tieng micro dien thoai phat ra loa
            // khong bi gui nguoc lai dien thoai.
            let parent = getppid()
            let excluded = content.applications.filter { $0.processID == parent }
            let filter = SCContentFilter(display: display, excludingApplications: excluded, exceptingWindows: [])

            let config = SCStreamConfiguration()
            config.capturesAudio = true
            config.excludesCurrentProcessAudio = true
            config.sampleRate = outRate
            config.channelCount = 2
            // Hinh khong dung den: giu nho nhat va cham nhat co the
            config.width = 64
            config.height = 64
            config.minimumFrameInterval = CMTime(value: 1, timescale: 1)
            config.queueDepth = 3
            config.showsCursor = false

            let s = SCStream(filter: filter, configuration: config, delegate: self)
            do {
                try s.addStreamOutput(self, type: .screen, sampleHandlerQueue: self.videoQueue)
                try s.addStreamOutput(self, type: .audio, sampleHandlerQueue: self.audioQueue)
            } catch {
                failure = "khong them duoc dau ra: \(error.localizedDescription)"
                done.signal()
                return
            }
            s.startCapture { err in
                if let err = err {
                    failure = "khong bat dau thu duoc: \(err.localizedDescription)"
                } else {
                    self.stateLock.lock()
                    let late = self.cancelled
                    if !late { self._running = true }
                    self.stateLock.unlock()
                    if late {
                        s.stopCapture { _ in }
                        done.signal()
                        return
                    }
                    self.stream = s
                    self.formatText = "\(outRate) Hz, 2 kenh, 32 bit float"
                    if !excluded.isEmpty { log("Bo qua tieng cua PocketDock (pid \(parent))") }
                }
                done.signal()
            }
        }
        if done.wait(timeout: .now() + timeout) == .timedOut {
            cancelStart()
            return "het thoi gian cho ScreenCaptureKit (\(Int(timeout)) giay)"
        }
        return failure
    }

    func stop() {
        guard let s = stream else { return }
        let done = DispatchSemaphore(value: 0)
        s.stopCapture { _ in done.signal() }
        _ = done.wait(timeout: .now() + 2)
        stream = nil
        stateLock.lock(); _running = false; stateLock.unlock()
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sampleBuffer: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .audio, sampleBuffer.isValid else { return }
        if let samples = convert(sampleBuffer), !samples.isEmpty { ring.write(samples) }
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        log("Luong thu dung: \(error.localizedDescription)")
        stateLock.lock(); _running = false; _faulted = true; stateLock.unlock()
    }
}

// MARK: - Cac che do

func runProbe() -> Int32 {
    if !screenPermission() {
        print("LOI chua co quyen Ghi man hinh (Screen Recording) cho ung dung chay PocketDock")
        return 1
    }
    let cap = Capture(ring: SampleRing(capacity: outRate))
    if let err = cap.start() {
        print("LOI " + err)
        return 1
    }
    let fmt = cap.formatText
    cap.stop()
    print("OK thiet bi=Am thanh he thong macOS (ScreenCaptureKit); dinh dang=" + fmt)
    return 0
}

func writeAll(_ bytes: UnsafeRawPointer, _ n: Int) -> Bool {
    var off = 0
    while off < n {
        let w = Darwin.write(STDOUT_FILENO, bytes + off, n - off)
        if w < 0 {
            if errno == EINTR { continue }
            return false
        }
        off += w
    }
    return true
}

func runStreaming() -> Int32 {
    signal(SIGPIPE, SIG_IGN)
    let ring = SampleRing(capacity: outRate) // toi da 0,5 giay (2 kenh)
    var capture: Capture?
    var nextRetry = Date.distantPast

    let needSamples = chunkSamples
    let maxBuffered = outRate * 2 / 5     // 200 ms (2 kenh)
    var primed = false
    var chunk = [Int16](repeating: 0, count: chunkSamples)
    var zero = [Int16](repeating: 0, count: chunkSamples)

    let start = DispatchTime.now().uptimeNanoseconds
    var nextNs: UInt64 = 0
    let stepNs = UInt64(chunkMs) * 1_000_000

    while true {
        // Kiem tra / mo lai luong thu khoang moi 3 giay khi chua chay
        if capture == nil || capture!.faulted || !capture!.running {
            if Date() >= nextRetry {
                capture?.stop()
                capture = nil
                if !screenPermission() {
                    // Khong goi SCShareableContent khi chua co quyen de tranh macOS bat pop-up xin quyen lien tuc.
                    log("Chua co quyen Ghi man hinh (Screen Recording); tam gui im lang cho den khi cap quyen va mo lai app")
                    nextRetry = Date().addingTimeInterval(30)
                } else {
                    let c = Capture(ring: ring)
                    if let err = c.start(timeout: 5) {
                        log("Khong mo duoc nguon am thanh he thong: " + err)
                        nextRetry = Date().addingTimeInterval(3)
                        // Bu nhip da tre trong luc cho
                        nextNs = DispatchTime.now().uptimeNanoseconds - start
                    } else {
                        log("Dang thu tu: Am thanh he thong macOS (" + c.formatText + ")")
                        capture = c
                        ring.clear()
                        primed = false
                        nextNs = DispatchTime.now().uptimeNanoseconds - start
                    }
                }
            }
        }

        nextNs += stepNs
        // Cho den moc thoi gian tiep theo
        while true {
            let now = DispatchTime.now().uptimeNanoseconds - start
            if now >= nextNs { break }
            let remain = nextNs - now
            if remain > 1_500_000 { usleep(1000) } else { sched_yield() }
        }
        let now = DispatchTime.now().uptimeNanoseconds - start
        if now > nextNs + 100_000_000 { nextNs = now } // tre qua nhieu, dat lai nhip

        if ring.buffered > maxBuffered { ring.clear() } // tre qua 200 ms thi bo bot

        var useSilence = false
        if !primed {
            if ring.buffered >= needSamples * 4 { primed = true } else { useSilence = true }
        } else if ring.buffered < needSamples {
            primed = false
            useSilence = true
        }

        let ok: Bool
        if useSilence {
            ok = zero.withUnsafeMutableBytes { writeAll($0.baseAddress!, chunkBytes) }
        } else {
            _ = ring.read(into: &chunk, n: needSamples)
            ok = chunk.withUnsafeBytes { writeAll($0.baseAddress!, chunkBytes) }
        }
        if !ok {
            capture?.stop()
            return 0 // ben nhan da dong ong dan
        }
    }
}

// MARK: - Che do nhap (--input): nhan lenh tu stdin va gui su kien chuot/cuon bang CGEvent

/// Giu vi tri con tro trong luc chuoi su kien cuon duoc gui den cua so duoi hai ngon tay.
final class CursorKeeper {
    private let lock = NSLock()
    private var holders = 0
    private var saved: CGPoint?
    private var pending: DispatchWorkItem?

    init() {
        // Mac dinh macOS bo qua chuot that 0,25 giay sau moi lan dat lai con tro; tat di de khong lam mat chuot that
        CGEventSource(stateID: .combinedSessionState)?.localEventsSuppressionInterval = 0
        CGEventSource(stateID: .hidSystemState)?.localEventsSuppressionInterval = 0
    }

    func acquire() {
        lock.lock(); defer { lock.unlock() }
        pending?.cancel()
        pending = nil
        if holders == 0 && saved == nil { saved = CGEvent(source: nil)?.location }
        holders += 1
    }

    func release() {
        lock.lock(); defer { lock.unlock() }
        holders = max(0, holders - 1)
        guard holders == 0 else { return }
        let item = DispatchWorkItem { [weak self] in self?.restore() }
        pending = item
        DispatchQueue.global().asyncAfter(deadline: .now() + 0.04, execute: item)
    }

    private func restore() {
        lock.lock()
        let point = holders == 0 ? saved : nil
        if point != nil { saved = nil; pending = nil }
        lock.unlock()
        if let p = point { CGWarpMouseCursorPosition(p) }
    }
}

/// Phat su kien cuon deu dan theo nhip co dinh (khoang 125 Hz) nhu bo dieu khien trackpad that.
/// Tin tu dien thoai den khong deu (mang, dong ho trinh duyet), neu chuyen thang thanh su kien cuon thi nhin thay khung.
/// Thay vao do cac muc di chuyen duoc cong don va nha ra theo ham suy giam mu (hang so thoi gian ~25 ms), nen chuyen dong
/// luon lien tuc, doi lai tre them khoang mot hai chuc mili giay. Het tin (pha "e") thi nha not phan con lai roi ket thuc cu chi.
final class ScrollSmoother {
    private let queue = DispatchQueue(label: "pocketdock.scroll.smoother")
    private let source: CGEventSource?
    private let flags: CGEventFlags
    private let phased: Bool
    private var timer: DispatchSourceTimer?
    private var pendingX = 0.0
    private var pendingY = 0.0
    private var carryX = 0.0
    private var carryY = 0.0
    private var began = false
    private var endRequested = false
    private var target: CGPoint?
    private var sessionOpen = false
    private let onBegin: (() -> Void)?
    private let onEnd: (() -> Void)?
    private var lastTick = DispatchTime.now()
    private var lastInput = DispatchTime.now()
    private static let tau = 0.025          // giay: do muot, nho hon thi sat ngon tay nhung de giat
    private static let tickMs = 8           // ~125 Hz
    private static let idleEndSeconds = 0.5 // mat tin hieu (khong co pha "e") thi tu ket thuc cu chi

    init(source: CGEventSource?, flags: CGEventFlags, phased: Bool,
         onBegin: (() -> Void)? = nil, onEnd: (() -> Void)? = nil) {
        self.source = source
        self.flags = flags
        self.phased = phased
        self.onBegin = onBegin
        self.onEnd = onEnd
    }

    /// at: diem man hinh cua hai ngon (cuon tac dong len cua so duoi diem do, khong phai duoi con tro).
    func push(dx: Double, dy: Double, phase: String, at: CGPoint? = nil) {
        queue.async {
            if phase == "b" {
                // Xả phần còn lại trước khi đổi từ điểm chạm sang vị trí con trỏ hiện tại.
                self.endGesture()
            }
            if let p = at { self.target = p }
            self.pendingX += dx
            self.pendingY += dy
            self.lastInput = DispatchTime.now()
            if phase == "e" { self.endRequested = true }
            self.startTimer()
        }
    }

    /// Dung khi dong chuong trinh: xa het va ket thuc, cho den khi xong.
    func finish() {
        queue.sync {
            if self.timer != nil || self.began {
                self.endGesture()
                self.stopTimer()
            }
        }
    }

    private func startTimer() {
        if timer != nil { return }
        lastTick = DispatchTime.now()
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + .milliseconds(ScrollSmoother.tickMs),
                   repeating: .milliseconds(ScrollSmoother.tickMs), leeway: .milliseconds(1))
        t.setEventHandler { [weak self] in self?.tick() }
        timer = t
        t.resume()
    }

    private func stopTimer() {
        timer?.cancel()
        timer = nil
    }

    private func tick() {
        let now = DispatchTime.now()
        let dt = max(0.001, Double(now.uptimeNanoseconds - lastTick.uptimeNanoseconds) / 1e9)
        lastTick = now
        if endRequested {
            endGesture()
            stopTimer()
            return
        }
        let idle = Double(now.uptimeNanoseconds - lastInput.uptimeNanoseconds) / 1e9
        if idle > ScrollSmoother.idleEndSeconds && abs(pendingX) < 0.01 && abs(pendingY) < 0.01 {
            endGesture()
            stopTimer()
            return
        }
        let f = 1 - exp(-dt / ScrollSmoother.tau)
        let ex = pendingX * f
        let ey = pendingY * f
        pendingX -= ex
        pendingY -= ey
        emit(ex, ey, ended: false)
    }

    private func endGesture() {
        emit(pendingX, pendingY, ended: false)
        // Cuộn ngắn vẫn phải có pha bắt đầu trước pha kết thúc.
        emit(0, 0, ended: true)
        pendingX = 0
        pendingY = 0
        carryX = 0
        carryY = 0
        target = nil
        began = false
        if sessionOpen { sessionOpen = false; onEnd?() }
        endRequested = false
    }

    private func emit(_ dx: Double, _ dy: Double, ended: Bool) {
        carryX += dx
        carryY += dy
        let ix = Int32(carryX.rounded(.towardZero))
        let iy = Int32(carryY.rounded(.towardZero))
        carryX -= Double(ix)
        carryY -= Double(iy)
        let moved = ix != 0 || iy != 0
        if !moved && !(ended && began && phased) { return }
        guard let e = CGEvent(scrollWheelEvent2Source: source, units: .pixel, wheelCount: 2,
                              wheel1: iy, wheel2: ix, wheel3: 0) else { return }
        e.setIntegerValueField(.scrollWheelEventIsContinuous, value: 1)
        if let t = target {
            if !sessionOpen { sessionOpen = true; onBegin?() }
            e.location = t
        }
        if phased {
            // CGScrollPhase: began = 1, changed = 2, ended = 4
            let code: Int64 = ended ? 4 : (began ? 2 : 1)
            e.setIntegerValueField(.scrollWheelEventScrollPhase, value: code)
        } else {
            e.setIntegerValueField(.scrollWheelEventScrollPhase, value: 2)
        }
        if !flags.isEmpty { e.flags = flags }
        e.post(tap: .cghidEventTap)
        if moved { began = true }
    }
}

/// Giao thuc theo dong (toa do la diem man hinh, goc tren trai, giong AWT):
///   move x y | down x y | drag x y | up x y | click x y | rclick x y
///   tap x y [mouse|accessibility] | rclick x y [mouse|accessibility]
///   scroll dx dy phase   (dx, dy: do dich vung nhin; phase b|c|e)
///   zoom v               (v duong la phong to; gui Ctrl + cuon pixel nhu cu chi chum tren trinh duyet)
/// Dong dau tien in ra la READY hoac NOACCESS (chua co quyen Tro nang). Thoat khi dong stdin.
final class InputInjector {
    private let mouseClicks = ProcessInfo.processInfo.environment["POCKETDOCK_TAP_MODE"] == "mouse"
    private let source = CGEventSource(stateID: .hidSystemState)
    private var position = CGPoint.zero
    private var leftDown = false
    private var lastClickTime = Date.distantPast
    private var lastClickPoint = CGPoint.zero
    private var clickCount = 0
    private let keeper = CursorKeeper()
    private lazy var accessibility: AXUIElement = {
        let system = AXUIElementCreateSystemWide()
        AXUIElementSetMessagingTimeout(system, 0.25)
        return system
    }()
    private lazy var scroller = ScrollSmoother(source: source, flags: [], phased: true,
                                               onBegin: { [keeper] in keeper.acquire() },
                                               onEnd: { [keeper] in keeper.release() })
    private lazy var zoomer = ScrollSmoother(source: source, flags: .maskControl, phased: false)

    private func post(_ type: CGEventType, _ button: CGMouseButton, clickState: Int? = nil) {
        guard let e = CGEvent(mouseEventSource: source, mouseType: type, mouseCursorPosition: position, mouseButton: button) else { return }
        if let c = clickState { e.setIntegerValueField(.mouseEventClickState, value: Int64(c)) }
        e.post(tap: .cghidEventTap)
    }

    func move(_ p: CGPoint) {
        position = p
        post(leftDown ? .leftMouseDragged : .mouseMoved, .left, clickState: leftDown ? clickCount : nil)
    }

    func down(_ p: CGPoint) {
        position = p
        let now = Date()
        // macOS nhan ra nhap dup tu truong clickState, nen phai tu dem: trong 0,4 giay va gan nhau thi tang so lan
        if now.timeIntervalSince(lastClickTime) < 0.4 && hypot(p.x - lastClickPoint.x, p.y - lastClickPoint.y) < 8 {
            clickCount = min(clickCount + 1, 3)
        } else {
            clickCount = 1
        }
        lastClickTime = now
        lastClickPoint = p
        leftDown = true
        post(.leftMouseDown, .left, clickState: clickCount)
    }

    func drag(_ p: CGPoint) {
        position = p
        post(.leftMouseDragged, .left, clickState: clickCount)
    }

    func up(_ p: CGPoint) {
        position = p
        post(.leftMouseUp, .left, clickState: clickCount)
        leftDown = false
    }

    func tap(_ p: CGPoint, button: CGMouseButton, compatible: Bool?) -> String {
        let useMouse = compatible ?? mouseClicks
        let result = useMouse ? clickWithMouse(at: p, button: button)
            : performAtPoint(button == .right ? kAXShowMenuAction : kAXPressAction, p)
        switch result {
        case .success: return useMouse ? "posted" : "applied"
        case .actionUnsupported, .attributeUnsupported, .notImplemented, .noValue: return "unsupported"
        case .apiDisabled: return useMouse ? "post-access-denied" : "noaccess"
        default: return "failed \(result.rawValue)"
        }
    }

    func clickAtCursor(button: CGMouseButton) {
        scroller.finish()
        guard !leftDown, let point = CGEvent(source: nil)?.location else { return }
        if button == .left {
            down(point)
            up(point)
        } else {
            _ = clickWithMouse(at: point, button: button, restoreCursor: false)
        }
    }

    private func clickWithMouse(at point: CGPoint, button: CGMouseButton, restoreCursor: Bool = true) -> AXError {
        guard !leftDown else { return .cannotComplete }
        guard CGPreflightPostEventAccess() else { return .apiDisabled }
        let right = button == .right
        guard let down = CGEvent(mouseEventSource: source, mouseType: right ? .rightMouseDown : .leftMouseDown,
                                 mouseCursorPosition: point, mouseButton: button),
              let up = CGEvent(mouseEventSource: source, mouseType: right ? .rightMouseUp : .leftMouseUp,
                               mouseCursorPosition: point, mouseButton: button) else { return .failure }
        if restoreCursor {
            scroller.finish()
            keeper.acquire()
        }
        defer { if restoreCursor { keeper.release() } }
        for event in [down, up] {
            event.setIntegerValueField(.mouseEventClickState, value: 1)
            event.post(tap: .cghidEventTap)
        }
        return .success
    }

    private func performAtPoint(_ action: String, _ point: CGPoint) -> AXError {
        var hit: AXUIElement?
        let hitResult = AXUIElementCopyElementAtPosition(accessibility, Float(point.x), Float(point.y), &hit)
        guard hitResult == .success else { return hitResult }
        guard var element = hit else { return .noValue }

        // Hit-testing co the tra ve nhan chu ben trong nut. Tim dieu khien cha gan nhat ho tro lenh.
        for _ in 0..<8 {
            var role: CFTypeRef?
            AXUIElementCopyAttributeValue(element, kAXRoleAttribute as CFString, &role)
            let roleName = role as? String
            if roleName == kAXWindowRole || roleName == kAXApplicationRole { break }

            var actions: CFArray?
            let actionList = AXUIElementCopyActionNames(element, &actions)
            if actionList == .success, (actions as? [String])?.contains(action) == true {
                let result = AXUIElementPerformAction(element, action as CFString)
                // Lỗi timeout có thể xuất hiện sau khi ứng dụng đã thực hiện lệnh.
                // Chỉ tìm lên phần tử cha khi thao tác thực sự không được hỗ trợ.
                if result != .actionUnsupported && result != .notImplemented { return result }
            } else if actionList == .apiDisabled || actionList == .cannotComplete {
                return actionList
            }
            if action == kAXPressAction && (roleName == kAXTextFieldRole || roleName == kAXTextAreaRole) {
                return AXUIElementSetAttributeValue(element, kAXFocusedAttribute as CFString, kCFBooleanTrue)
            }
            var parent: CFTypeRef?
            guard AXUIElementCopyAttributeValue(element, kAXParentAttribute as CFString, &parent) == .success,
                  let parent = parent, CFGetTypeID(parent) == AXUIElementGetTypeID() else { break }
            element = unsafeBitCast(parent, to: AXUIElement.self)
        }
        return .actionUnsupported
    }

    func scroll(dx: Double, dy: Double, phase: String, at: CGPoint?) {
        // CGEvent dùng dấu dương để cuộn lên, ngược chiều tăng tọa độ của vùng nhìn.
        scroller.push(dx: -dx, dy: -dy, phase: phase, at: at)
    }

    func zoom(_ v: Double) {
        // Ctrl + cuon pixel la quy uoc thu phong cua Chrome va cac trinh duyet khac (wheel1 duong la phong to)
        zoomer.push(dx: 0, dy: v, phase: "c")
    }

    func releaseAll() {
        if leftDown { up(position) }
        scroller.finish()
        zoomer.finish()
    }
}

func runInput() -> Int32 {
    signal(SIGPIPE, SIG_IGN)
    guard AXIsProcessTrusted() else {
        print("NOACCESS"); fflush(stdout)
        return 3
    }
    print("READY"); fflush(stdout)
    let injector = InputInjector()
    while let line = readLine() {
        let parts = line.split(separator: " ").map(String.init)
        guard let cmd = parts.first else { continue }
        func num(_ i: Int) -> Double? { i < parts.count ? Double(parts[i]) : nil }
        switch cmd {
        case "move", "down", "drag", "up", "click", "tap", "rclick":
            guard let x = num(1), let y = num(2) else { continue }
            let p = CGPoint(x: x, y: y)
            switch cmd {
            case "move": injector.move(p)
            case "down": injector.down(p)
            case "drag": injector.drag(p)
            case "up": injector.up(p)
            default:
                let compatible: Bool?
                switch parts.dropFirst(3).first {
                case "mouse": compatible = true
                case "accessibility": compatible = false
                default: compatible = nil
                }
                let status = injector.tap(p, button: cmd == "rclick" ? .right : .left, compatible: compatible)
                print("TAP \(cmd) \(status)")
                fflush(stdout)
            }
        case "click-here":
            injector.clickAtCursor(button: .left)
        case "right-click-here":
            injector.clickAtCursor(button: .right)
        case "scroll":
            guard let dx = num(1), let dy = num(2) else { continue }
            var at: CGPoint? = nil
            if let x = num(4), let y = num(5) { at = CGPoint(x: x, y: y) }
            injector.scroll(dx: dx, dy: dy, phase: parts.count > 3 ? parts[3] : "c", at: at)
        case "zoom":
            guard let v = num(1) else { continue }
            injector.zoom(v)
        default:
            break
        }
    }
    injector.releaseAll()
    return 0
}

// MARK: - Diem vao

let args = CommandLine.arguments.dropFirst()
let mode = args.first ?? ""
// ScreenCaptureKit can mot ket noi toi WindowServer; khoi tao NSApplication o che do an.
_ = NSApplication.shared
NSApp.setActivationPolicy(.prohibited)

var exitCode: Int32 = 0
switch mode {
case "--version":
    print("PocketDock.AudioHelper macOS 1.0")
case "--permissions":
    print("screen=\(screenPermission() ? "yes" : "no") accessibility=\(accessibilityPermission() ? "yes" : "no")")
case "--request-screen":
    let granted = CGRequestScreenCaptureAccess()
    print("screen=\(granted ? "yes" : "no")")
case "--request-accessibility":
    let key = kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String
    let trusted = AXIsProcessTrustedWithOptions([key: true] as CFDictionary)
    print("accessibility=\(trusted ? "yes" : "no")")
case "--probe":
    exitCode = runProbe()
case "--input":
    exitCode = runInput()
case "":
    // Chay vong ghi tren luong rieng; luong chinh giu run loop cho ScreenCaptureKit
    Thread.detachNewThread {
        let code = runStreaming()
        exit(code)
    }
    RunLoop.main.run()
default:
    FileHandle.standardError.write("Tham so khong hop le: \(mode)\n".data(using: .utf8)!)
    exitCode = 2
}
fflush(stdout)
exit(exitCode)
