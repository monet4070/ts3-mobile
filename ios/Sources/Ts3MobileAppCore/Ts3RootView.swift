import SwiftUI

public struct Ts3RootView: View {
    @StateObject private var viewModel: SessionViewModel
    @Environment(\.scenePhase) private var scenePhase

    public init(viewModel: SessionViewModel? = nil) {
        _viewModel = StateObject(wrappedValue: viewModel ?? SessionViewModel())
    }

    public var body: some View {
        Group {
            if viewModel.isConnected {
                LiveSessionView(viewModel: viewModel)
            } else {
                ConnectView(viewModel: viewModel)
            }
        }
        .onChange(of: scenePhase) { phase in
            viewModel.handleScenePhase(phase)
        }
    }
}
