/// Maximum server datagram outside validated legacy Opus bundles.
pub(crate) const MAX_STANDARD_DATAGRAM: usize = 2048;

/// If the OS clips a UDP datagram, the extra byte keeps its prefix over the
/// accepted limit. The caller must reject lengths above its receive budget.
pub(crate) fn receive_buffer(limit: usize) -> Vec<u8> {
    vec![0; limit + 1]
}
