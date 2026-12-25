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
    }

    deinit {
        storage.deinitialize(count: capacity)
        storage.deallocate()
        writeIndex.deallocate()
        readIndex.deallocate()
    }

    var availableSamples: Int {
        let write = loadWrite()
        let read = loadRead()
        return max(0, Int(write - read))
    }

    var freeSamples: Int {
        capacity - min(capacity, availableSamples)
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
        let read = loadRead()
        let write = loadWrite()
        let available = max(0, Int(write - read))
        let taken = min(count, available)
        let offset = read
        for index in 0..<taken {
            output[index] = Float(storage[Int((offset + Int64(index)) & mask)]) * scale
        }
        if taken < count {
            for index in taken..<count {
                output[index] = 0
            }
        }
        if taken > 0 {
            advanceRead(from: read, to: read + Int64(taken))
        }
    }

    /// Discards buffered audio without touching sample storage or freeing memory.
    func clear() {
        let snapshot = loadWrite()
        var current = loadRead()
        while current < snapshot {
            if OSAtomicCompareAndSwap64Barrier(current, snapshot, readIndex) {
                return
            }
            current = loadRead()
        }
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
