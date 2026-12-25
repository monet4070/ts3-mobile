import Foundation

public enum DiagnosticEventKind: String, Sendable {
    case connectStarted
    case connectSucceeded
    case connectFailed
    case disconnectConfirmed
    case disconnectUnconfirmed
    case networkHandoffProbe
    case reconnectScheduled
    case reconnectTerminalStop
    case voicePacketReadFailure
}

/// Privacy-safe diagnostic entry carrying only fixed enum kinds and numeric values.
/// Never stores hostnames, IP addresses, passwords, nicknames, or message bodies.
public struct DiagnosticEntry: Equatable, Sendable {
    public let timestampUptimeMs: UInt64
    public let kind: DiagnosticEventKind
    public let code: Int64

    public init(timestampUptimeMs: UInt64, kind: DiagnosticEventKind, code: Int64 = 0) {
        self.timestampUptimeMs = timestampUptimeMs
        self.kind = kind
        self.code = code
    }
}

/// Bounded in-memory ring buffer for privacy-safe session diagnostics.
public final class DiagnosticJournal: @unchecked Sendable {
    private let capacity: Int
    private let lock = NSLock()
    private var entries: [DiagnosticEntry] = []

    public init(capacity: Int = 256) {
        self.capacity = max(16, capacity)
        self.entries.reserveCapacity(self.capacity)
    }

    public func record(_ kind: DiagnosticEventKind, code: Int64 = 0) {
        let uptimeMs = DispatchTime.now().uptimeNanoseconds / 1_000_000
        let entry = DiagnosticEntry(timestampUptimeMs: uptimeMs, kind: kind, code: code)
        lock.lock()
        if entries.count == capacity {
            entries.removeFirst()
        }
        entries.append(entry)
        lock.unlock()
    }

    public func snapshot() -> [DiagnosticEntry] {
        lock.lock()
        defer { lock.unlock() }
        return entries
    }

    public func clear() {
        lock.lock()
        entries.removeAll(keepingCapacity: true)
        lock.unlock()
    }
}
