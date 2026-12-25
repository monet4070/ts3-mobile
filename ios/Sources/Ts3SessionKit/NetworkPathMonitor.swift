import Foundation
import Network

public struct NetworkPathSnapshot: Equatable, Sendable {
    public let satisfied: Bool
    public let isCellular: Bool
    public let isWifi: Bool
    public let isExpensive: Bool

    public init(satisfied: Bool, isCellular: Bool, isWifi: Bool, isExpensive: Bool) {
        self.satisfied = satisfied
        self.isCellular = isCellular
        self.isWifi = isWifi
        self.isExpensive = isExpensive
    }
}

/// Observes Apple `NWPathMonitor` transitions (Wi-Fi <-> 5G/LTE) so the active TS3
/// session can run a bounded `verifyLiveness` probe after network handoffs.
public final class NetworkPathObserver: @unchecked Sendable {
    public typealias ChangeHandler = @Sendable (NetworkPathSnapshot) -> Void

    private var monitor: NWPathMonitor?
    private let queue = DispatchQueue(label: "io.github.ts3mobile.network.path")
    private let lock = NSLock()
    private var lastSnapshot: NetworkPathSnapshot?

    public init() {}

    deinit {
        stop()
    }

    public func start(onChange: @escaping ChangeHandler) {
        lock.lock()
        defer { lock.unlock() }
        guard self.monitor == nil else { return }
        let monitor = NWPathMonitor()
        self.monitor = monitor
        monitor.pathUpdateHandler = { [weak self, weak monitor] path in
            guard let self, let monitor else { return }
            let snapshot = NetworkPathSnapshot(
                satisfied: path.status == .satisfied,
                isCellular: path.usesInterfaceType(.cellular),
                isWifi: path.usesInterfaceType(.wifi),
                isExpensive: path.isExpensive
            )
            self.lock.lock()
            guard self.monitor === monitor else {
                self.lock.unlock()
                return
            }
            let previous = self.lastSnapshot
            self.lastSnapshot = snapshot
            self.lock.unlock()

            if previous != snapshot && (previous != nil || !snapshot.satisfied) {
                onChange(snapshot)
            }
        }
        monitor.start(queue: queue)
    }

    public func stop() {
        lock.lock()
        let previous = monitor
        monitor = nil
        lastSnapshot = nil
        lock.unlock()
        previous?.cancel()
    }
}
