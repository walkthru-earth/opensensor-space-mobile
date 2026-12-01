import Foundation

/// The LAN socket's own plumbing. The file protocol, retries, verification and archive writes
/// belong to the shared Kotlin engine (`SensorSync`), which both links use.

/// A LAN length prefix that is zero or above the HELLO payload cap.
struct LanFrameError: Error, Equatable {}

/// One decoded session reply or push. Plain Swift values, so replies cross isolation domains safely.
struct LanReply: Sendable {
    let kind: String
    var code: Int32 = 0
    var count: Int32 = 0
    var json = ""
    /// What this frame means in place of HELLO. The shared `SyncReply.refusal` rule decides it.
    var refusal: LanRefusal = .none
    /// The frame body, kept for the shared HELLO check.
    var body = Data()
}

/// A frame received in place of HELLO. Only `tokenRejected` (ERROR 14, BYE auth-failed or token-rotated) drops the
/// stored token. `peerClosed` is a BYE without an auth verdict and keeps it, like a bare close.
enum LanRefusal: Sendable {
    case none, tokenRejected, busy, peerClosed, invalid
}

/// Firmware's idle timer measures phone traffic, independently of unsolicited sensor pushes.
/// [keepaliveAfter] comes from the shared `SyncWire.lanKeepaliveSeconds`.
struct LanLiveness {
    private(set) var lastSent: TimeInterval
    let keepaliveAfter: TimeInterval
    mutating func sent(now: TimeInterval) { lastSent = now }
    func needsKeepalive(now: TimeInterval, collecting: Bool) -> Bool {
        !collecting && now - lastSent >= keepaliveAfter
    }
}

/// Keep hardware ownership until both the socket and its in-flight archive work have ended.
struct SensorClaims {
    private var sessions: [String: String] = [:]
    private var tasks: [String: String] = [:]
    mutating func connect(name: String, device: String) -> Bool {
        guard !sessions.values.contains(device), !tasks.values.contains(device) else { return false }
        sessions[name] = device
        tasks[name] = device
        return true
    }
    mutating func startTask(name: String) {
        if let device = sessions[name] { tasks[name] = device }
    }
    mutating func closeSession(name: String) { sessions[name] = nil }
    mutating func finishTask(name: String) { tasks[name] = nil }
}

/// Accumulates LAN bytes and splits complete `len` u16 LE frames. Bounded by the payload cap, the
/// shared `SyncWire.lanPayloadMax` until HELLO declares its own. A frame body is lent in place, so
/// a reply reaches Kotlin with one copy, the one `IosLink.offer` makes.
struct LanFrameBuffer {
    private var buffer = Data()
    private var head = 0
    var cap: Int
    init(cap: Int) { self.cap = cap }
    var bufferedBytes: Int { buffer.count - head }
    mutating func append(_ data: Data) {
        if head > 0, head == buffer.count {
            buffer.removeAll(keepingCapacity: true)
            head = 0
        }
        buffer.append(data)
    }

    /// Lends the next complete frame body to [read], in place and with no copy, and returns its
    /// result. Nil when more bytes are needed. The body points into this buffer and is valid only
    /// during the call, so [read] keeps nothing of it but an [owned] copy.
    mutating func next<Result>(_ read: (Data) throws -> Result) throws -> Result? {
        guard bufferedBytes >= 2 else {
            compact()
            return nil
        }
        let base = buffer.startIndex + head
        let count = Int(buffer[base]) | (Int(buffer[base + 1]) << 8)
        guard (1...cap).contains(count) else { throw LanFrameError() }
        guard bufferedBytes >= 2 + count else {
            compact()
            return nil
        }
        let start = head + 2
        head = start + count
        return try buffer.withUnsafeBytes { raw in
            // Read only. Data's no-copy initializer takes a mutable pointer, and nothing writes through it.
            let body = UnsafeMutableRawPointer(mutating: raw.baseAddress!).advanced(by: start)
            return try read(Data(bytesNoCopy: body, count: count, deallocator: .none))
        }
    }

    /// A copy of a lent body in its own storage, for a frame kept after [next] returns.
    static func owned(_ body: Data) -> Data {
        body.withUnsafeBytes { raw in
            guard let base = raw.baseAddress else { return Data() }
            return Data(bytes: base, count: raw.count)
        }
    }

    private mutating func compact() {
        guard head > 0 else { return }
        buffer.removeSubrange(buffer.startIndex..<(buffer.startIndex + head))
        head = 0
    }
}
