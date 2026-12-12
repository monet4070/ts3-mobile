package io.github.ts3mobile.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class Ts3jGroupMetadataTest {
    @Test fun unchangedGroupsReuseTheViewAndEditsKeepEarlierSnapshotsStable() {
        val metadata = Ts3jGroupMetadata()
        val icon = checkNotNull(GroupIconRef.parse("100"))
        val group = Ts3GroupInfo(1, "Original", icon)
        metadata.record(group)
        val initial = metadata.view()
        metadata.record(group)
        assertSame(initial, metadata.view())

        metadata.record(group.copy(name = "Edited", icon = null))
        assertEquals("Original", initial.groups.getValue(1).name)
        assertEquals(icon, initial.icons[1])
        val edited = metadata.view()
        assertEquals("Edited", edited.groups.getValue(1).name)
        assertEquals(emptyMap<Int, GroupIconRef>(), edited.icons)
    }
}
