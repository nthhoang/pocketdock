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
    private(set) var running = false
    private(set) var faulted = false
    var formatText = ""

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
                    self.stream = s
                    self.running = true
                    self.formatText = "\(outRate) Hz, 2 kenh, 32 bit float"
                    if !excluded.isEmpty { log("Bo qua tieng cua PocketDock (pid \(parent))") }
                }
                done.signal()
            }
        }
        if done.wait(timeout: .now() + timeout) == .timedOut {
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
        running = false
    }

    func stream(_ stream: SCStream, didOutputSampleBuffer sampleBuffer: CMSampleBuffer, of type: SCStreamOutputType) {
        guard type == .audio, sampleBuffer.isValid else { return }
        if let samples = convert(sampleBuffer), !samples.isEmpty { ring.write(samples) }
    }

    func stream(_ stream: SCStream, didStopWithError error: Error) {
        log("Luong thu dung: \(error.localizedDescription)")
        running = false
        faulted = true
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
