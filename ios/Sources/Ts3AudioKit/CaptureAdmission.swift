/// Protected by the engine state lock. Slots include both conversion and queued
/// encoding. An invalidated buffer still owns its slot until the worker exits.
struct CaptureAdmission {
    private var generation: UInt64 = 0
    private var pending = 0
    private let limit = 4

    mutating func begin() -> UInt64? {
        guard pending < limit else { return nil }
        pending += 1
        return generation
    }

    mutating func finish() {
        precondition(pending > 0)
        pending -= 1
    }

    mutating func invalidate() {
        generation &+= 1
    }

    func accepts(_ ticket: UInt64) -> Bool {
        generation == ticket
    }
}
