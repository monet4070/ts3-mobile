import Ts3CoreBindings

final class CoordinatorReconnectAdapter: ReconnectDelegate, @unchecked Sendable {
    weak var coordinator: SessionCoordinator?

    init(coordinator: SessionCoordinator) {
        self.coordinator = coordinator
    }

    func isEpochActive(_ epoch: UInt64) async -> Bool {
        await MainActor.run { coordinator?.isEpochCurrent(epoch) ?? false }
    }

    func isNetworkAvailable() async -> Bool {
        await MainActor.run { coordinator?.isNetAvailable() ?? false }
    }

    func waitForNetworkAvailable() async {
        guard let coordinator else { return }
        await coordinator.waitForNetwork()
    }

    func currentNetworkGeneration() async -> UInt64? {
        await MainActor.run { coordinator?.currentNetGen() }
    }

    func performReconnectAttempt(epoch: UInt64) async -> ReconnectAttemptOutcome {
        guard let coordinator else { return .stale }
        return await coordinator.performReconnect(epoch: epoch)
    }

    func onReconnectStageChanged(_ stage: ReconnectStage, epoch: UInt64) async {
        await MainActor.run { coordinator?.handleReconnectStage(stage, epoch: epoch) }
    }

    func onTerminalFailure(_ status: FfiConnectionStatus, epoch: UInt64) async {
        guard let coordinator else { return }
        await coordinator.handleTerminalReconnectFailure(status, epoch: epoch)
    }
}
