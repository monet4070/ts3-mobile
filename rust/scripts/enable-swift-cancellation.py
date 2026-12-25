"""Connect Swift Task cancellation to the UniFFI 0.33 future cancellation ABI.

Throwing `async throws` calls propagate `CancellationError`. Non-throwing query,
control, and probe methods also cancel their Rust futures and return an explicit
safe fallback (`Unknown` / `Unconfirmed` / `false` / empty snapshot) instead of
crashing `try!`. Teardown methods (`close`, `disconnectBounded`) stay
uninterruptible so cleanup completes reliably.
"""

from pathlib import Path
import re
import sys
from textwrap import indent

# Non-throwing async FFI methods and their cancellation fallbacks.
NON_THROWING_FALLBACKS = {
    "channelInfo": "FfiChannelInfoResult(outcome: FfiControlOutcome(status: .unknown, errorCode: nil), details: nil)",
    "clientInfo": "FfiClientInfoResult(outcome: FfiControlOutcome(status: .unknown, errorCode: nil), details: nil)",
    "createTemporaryChannel": "FfiControlOutcome(status: .unknown, errorCode: nil)",
    "currentSnapshot": (
        "FfiSessionSnapshot(channels: [], participants: [], ownClientId: nil, "
        "currentChannelId: nil, serverName: nil, serverIcon: nil, serverUid: nil, "
        "welcomeMessage: nil, serverGroups: [], channelGroups: [])"
    ),
    "isConnected": "false",
    "joinChannel": "FfiControlOutcome(status: .unknown, errorCode: nil)",
    "kickClient": "FfiControlOutcome(status: .unknown, errorCode: nil)",
    "moveClient": "FfiControlOutcome(status: .unknown, errorCode: nil)",
    "pokeClient": "FfiTextSendOutcome.unknown",
    "pokeClientChecked": "FfiTextSendOutcome.unknown",
    "sendTextMessage": "FfiTextSendOutcome.unknown",
    "setClientTalker": "FfiControlOutcome(status: .unknown, errorCode: nil)",
    "updatePresence": "FfiControlOutcome(status: .unknown, errorCode: nil)",
    "updateTalkPowerRequest": "FfiControlOutcome(status: .unknown, errorCode: nil)",
    "verifyLiveness": "FfiLivenessProbeResult.unconfirmed",
}

UNINTERRUPTIBLE_TEARDOWN = {"close", "disconnectBounded"}


def replace_once(text: str, old: str, new: str) -> str:
    if text.count(old) != 1:
        raise SystemExit(
            f"UniFFI Swift template changed (expected 1 match for {old[:48]!r}). Review cancellation support."
        )
    return text.replace(old, new)


path = Path(sys.argv[1])
source = path.read_text(encoding="utf-8")

# 1. Wire cancellation into every throwing `try await uniffiRustCallAsync(...)`.
throwing_calls = re.compile(
    r"(\btry +await uniffiRustCallAsync\(\n"
    r" +rustFutureFunc: \{\n[^{}]*\n +\},\n)"
    r"( +)pollFunc: ffi_ts3_ffi_rust_future_poll_([a-z0-9_]+),"
)
source, throwing_count = throwing_calls.subn(
    r"\1\2cancelFunc: ffi_ts3_ffi_rust_future_cancel_\3,\n\2pollFunc: ffi_ts3_ffi_rust_future_poll_\3,",
    source,
)
expected_throwing = len(
    re.findall(
        r"try +await uniffiRustCallAsync\([\s\S]*?errorHandler: FfiConverterTypeFfiError_lift",
        source,
    )
)
if throwing_count == 0 or throwing_count != expected_throwing:
    raise SystemExit(
        f"Unexpected throwing Swift async API: patched {throwing_count}, expected {expected_throwing}."
    )

# 2. Wire cancellation + safe fallback into every cancellable non-throwing `try! await uniffiRustCallAsync(...)`.
non_throwing_block = re.compile(
    r"(?P<header>(?:open|public) func (?P<name>[A-Za-z0-9_]+)\([^{]*\)async[^{]*\{\n"
    r" +return\n"
    r" +try! +await uniffiRustCallAsync\(\n"
    r" +rustFutureFunc: \{\n[^{}]*\n +\},\n)"
    r"(?P<indent> +)pollFunc: ffi_ts3_ffi_rust_future_poll_(?P<kind>[a-z0-9_]+),"
)

seen_non_throwing: set[str] = set()


def patch_non_throwing(match: re.Match[str]) -> str:
    name = match.group("name")
    seen_non_throwing.add(name)
    if name in UNINTERRUPTIBLE_TEARDOWN:
        return match.group(0)
    fallback = NON_THROWING_FALLBACKS.get(name)
    if fallback is None:
        raise SystemExit(
            f"Unclassified non-throwing async Swift method {name!r}; add it to "
            "NON_THROWING_FALLBACKS or UNINTERRUPTIBLE_TEARDOWN in enable-swift-cancellation.py."
        )
    ind = match.group("indent")
    kind = match.group("kind")
    return (
        f"{match.group('header')}"
        f"{ind}cancelFunc: ffi_ts3_ffi_rust_future_cancel_{kind},\n"
        f"{ind}cancelFallback: {{ {fallback} }},\n"
        f"{ind}pollFunc: ffi_ts3_ffi_rust_future_poll_{kind},"
    )


source, non_throwing_count = non_throwing_block.subn(patch_non_throwing, source)
total_try_bang = source.count("try!  await uniffiRustCallAsync(") + source.count(
    "try! await uniffiRustCallAsync("
)
if non_throwing_count != total_try_bang:
    raise SystemExit(
        f"Missed non-throwing async methods: matched {non_throwing_count}, total try! calls {total_try_bang}."
    )
missing_expected = (set(NON_THROWING_FALLBACKS) | UNINTERRUPTIBLE_TEARDOWN) - seen_non_throwing
if missing_expected:
    raise SystemExit(f"Stale non-throwing cancellation entries: {sorted(missing_expected)}")

# 3. Replace UniFFI's fatalError stub and update `uniffiRustCallAsync`.
source = replace_once(
    source, 'fatalError("Cancellation not supported yet")', "throw CancellationError()"
)
source = replace_once(
    source,
    "    pollFunc: (UInt64, @escaping UniffiRustFutureContinuationCallback, UInt64) -> (),",
    """    cancelFunc: (@Sendable (UInt64) -> Void)? = nil,
    cancelFallback: (@Sendable () -> T)? = nil,
    pollFunc: (UInt64, @escaping UniffiRustFutureContinuationCallback, UInt64) -> (),""",
)

poll_start = "    var pollResult: Int8;"
poll_end = "    } while pollResult != UNIFFI_RUST_FUTURE_POLL_READY"
if source.count(poll_start) != 1 or source.count(poll_end) != 1:
    raise SystemExit("Unexpected UniFFI future polling loop.")
poll_loop = source[source.index(poll_start) : source.index(poll_end) + len(poll_end)]

old_async_body = (
    """    let rustFuture = rustFutureFunc()
    defer {
        freeFunc(rustFuture)
    }
"""
    + poll_loop
    + """

    return try liftFunc(makeRustCall(
        { completeFunc(rustFuture, $0) },
        errorHandler: errorHandler
    ))"""
)

new_async_body = (
    """    if cancelFunc != nil && Task.isCancelled {
        if let cancelFallback { return cancelFallback() }
        throw CancellationError()
    }
    let rustFuture = rustFutureFunc()
    defer { freeFunc(rustFuture) }
    func waitForResult() async {
"""
    + indent(poll_loop, "    ")
    + """
    }
    if let cancelFunc {
        let lifetime = Ts3FutureLifetime()
        await withTaskCancellationHandler {
            await waitForResult()
        } onCancel: {
            lifetime.cancel { cancelFunc(rustFuture) }
        }
        lifetime.finish()
    } else {
        await waitForResult()
    }

    do {
        return try liftFunc(makeRustCall(
            { completeFunc(rustFuture, $0) },
            errorHandler: errorHandler
        ))
    } catch is CancellationError {
        if let cancelFallback { return cancelFallback() }
        throw CancellationError()
    }"""
)

source = replace_once(source, old_async_body, new_async_body)

source += """
// A cancellation handler can race completion. Serialize access to the raw
// future handle and disable cancellation before completing or freeing it.
private final class Ts3FutureLifetime: @unchecked Sendable {
    private let lock = NSLock()
    private var live = true

    func cancel(_ action: () -> Void) {
        lock.withLock { if live { action() } }
    }

    func finish() {
        lock.withLock { live = false }
    }
}
"""
path.write_text(source, encoding="utf-8")
