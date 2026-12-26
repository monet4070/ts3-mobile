import Darwin
import Foundation

/// Fixed-capacity single-producer / single-consumer PCM ring buffer.
///
/// The producer is the dedicated non-real-time mix queue; the consumer is the
/// `AVAudioSourceNode` render callback. Index updates use barrier atomics only:
/// `renderFloat` performs no locking, allocation, Swift collection work, or decoder calls.
final class SpscAudioRingBuffer: @unchecked Sendable {
    let capacity: Int
    private let mask: Int64
    private let storage: UnsafeMutablePointer<Int16>
    private let writeIndex: UnsafeMutablePointer<Int64>
    private let readIndex: UnsafeMutablePointer<Int64>
    private let discardBefore = UnsafeMutablePointer<Int64>.allocate(capacity: 1)
    private let muted = UnsafeMutablePointer<Int32>.allocate(capacity: 1)

    init(capacity: Int) {
        precondition(capacity > 0 && capacity & (capacity - 1) == 0, "Ring capacity must be a power of two")
        self.capacity = capacity
        self.mask = Int64(capacity - 1)
        self.storage = .allocate(capacity: capacity)
        self.storage.initialize(repeating: 0, count: capacity)
        self.writeIndex = .allocate(capacity: 1)
        self.writeIndex.initialize(to: 0)
        self.readIndex = .allocate(capacity: 1)
        self.readIndex.initialize(to: 0)
        discardBefore.initialize(to: 0)
        muted.initialize(to: 0)
    }

    deinit {
        storage.deinitialize(count: capacity)
        storage.deallocate()
        writeIndex.deallocate()
        readIndex.deallocate()
        discardBefore.deallocate()
        muted.deallocate()
    }

    var availableSamples: Int {
        let write = loadWrite()
        let read = max(loadRead(), loadDiscardBefore())
        return max(0, Int(write - read))
    }

    var freeSamples: Int {
        // A discard request cannot release storage until the consumer acknowledges it.
        max(0, capacity - Int(loadWrite() - loadRead()))
    }

    /// Writes up to `count` samples and returns how many were accepted.
    @discardableResult
    func write(_ samples: UnsafePointer<Int16>, count: Int) -> Int {
        guard count > 0 else { return 0 }
        let write = loadWrite()
        let read = loadRead()
        let free = capacity - Int(write - read)
        let accepted = min(count, max(0, free))
        guard accepted > 0 else { return 0 }
        for offset in 0..<accepted {
            storage[Int((write + Int64(offset)) & mask)] = samples[offset]
        }
        storeWrite(write + Int64(accepted))
        return accepted
    }

    /// All-or-nothing frame write: a full ring drops the whole frame instead of tearing it.
    @discardableResult
    func writeFrame(_ samples: UnsafePointer<Int16>, count: Int) -> Bool {
        guard count > 0 else { return false }
        let write = loadWrite()
        let read = loadRead()
        guard capacity - Int(write - read) >= count else { return false }
        for offset in 0..<count {
            storage[Int((write + Int64(offset)) & mask)] = samples[offset]
        }
        storeWrite(write + Int64(count))
        return true
    }

    /// Real-time consumer: copies available samples as normalized Float32 and
    /// fills any underrun portion with silence.
    @inline(__always)
    func renderFloat(
        into output: UnsafeMutablePointer<Float>,
        count: Int,
        scale: Float
    ) {
        guard count > 0 else { return }
        let previousRead = loadRead()
        let write = loadWrite()
        let read = min(write, max(previousRead, loadDiscardBefore()))
        let silent = OSAtomicAdd32Barrier(0, muted) != 0
        let taken = silent ? 0 : min(count, Int(write - read))
        for index in 0..<taken {
            output[index] = Float(storage[Int((read + Int64(index)) & mask)]) * scale
        }
        // A mute or reset racing the copy must also suppress the in-flight samples.
        let discard = loadDiscardBefore()
        let suppress = silent || discard > read || OSAtomicAdd32Barrier(0, muted) != 0
        for index in (suppress ? 0 : taken)..<count { output[index] = 0 }
        let consumed = silent ? write : max(read + Int64(taken), min(discard, write))
        advanceRead(from: previousRead, to: consumed)
    }

    // Serialized by the receive pipeline. Only the render consumer advances readIndex.
    func setMuted(_ value: Bool) {
        if value {
            _ = OSAtomicCompareAndSwap32Barrier(0, 1, muted)
            clear()
        } else {
            clear()
            _ = OSAtomicCompareAndSwap32Barrier(1, 0, muted)
        }
    }

    func clear() {
        let snapshot = loadWrite()
        var current = loadDiscardBefore()
        while current < snapshot {
            if OSAtomicCompareAndSwap64Barrier(current, snapshot, discardBefore) { return }
            current = loadDiscardBefore()
        }
    }

    @inline(__always)
    private func loadDiscardBefore() -> Int64 {
        OSAtomicAdd64Barrier(0, discardBefore)
    }

    @inline(__always)
    private func loadRead() -> Int64 {
        OSAtomicAdd64Barrier(0, readIndex)
    }

    @inline(__always)
    private func loadWrite() -> Int64 {
        OSAtomicAdd64Barrier(0, writeIndex)
    }

    @inline(__always)
    private func storeWrite(_ value: Int64) {
        while true {
            let current = loadWrite()
            if OSAtomicCompareAndSwap64Barrier(current, value, writeIndex) {
                return
            }
        }
    }

    @inline(__always)
    private func advanceRead(from current: Int64, to target: Int64) {
        var observed = current
        while observed < target {
            if OSAtomicCompareAndSwap64Barrier(observed, target, readIndex) {
                return
            }
            observed = loadRead()
        }
    }
}
