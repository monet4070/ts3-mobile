package io.github.ts3mobile.app.updates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalizedReleaseNotesTest {
    @Test fun splitsEnglishFirstMarkerBodyAndDropsNavHeaderAndDividers() {
        val raw =
            """
            [English](#english) · [简体中文](#简体中文)

            <!-- lang:en -->
            ## English

            - Improved inline microphone testing.
            - Added per-user volume memory.

            ---

            <!-- lang:zh -->
            ## 简体中文

            - 优化页内实时试麦。
            - 新增单人音量持久化。
            """.trimIndent()

        val parsed = parseLocalizedReleaseNotes(raw)
        assertTrue(parsed.isBilingual)
        assertEquals(
            "## English\n\n- Improved inline microphone testing.\n- Added per-user volume memory.",
            parsed.resolve(preferChinese = false),
        )
        assertEquals(
            "## 简体中文\n\n- 优化页内实时试麦。\n- 新增单人音量持久化。",
            parsed.resolve(preferChinese = true),
        )
    }

    @Test fun splitsChineseFirstMarkerBodyWithOptionalEndMarker() {
        val raw =
            """
            <!-- lang:zh -->
            ## 中文说明
            - 修复蓝牙切网问题。
            <!-- lang:en -->
            ## English
            - Fixed Bluetooth handoff issue.
            <!-- /lang -->
            Ignored trailing comment block.
            """.trimIndent()

        val parsed = parseLocalizedReleaseNotes(raw)
        assertTrue(parsed.isBilingual)
        assertEquals("## English\n- Fixed Bluetooth handoff issue.", parsed.resolve(preferChinese = false))
        assertEquals("## 中文说明\n- 修复蓝牙切网问题。", parsed.resolve(preferChinese = true))
    }

    @Test fun splitsLegacyHeadingBasedChineseFirstBodyWithBothHeadings() {
        val raw =
            """
            ## 中文更新说明

            - 修复浮窗长时间静默收听消失的问题。

            ---

            ## English Release Notes

            - Fixed floating PTT disappearing during idle listening.
            """.trimIndent()

        val parsed = parseLocalizedReleaseNotes(raw)
        assertTrue(parsed.isBilingual)
        assertEquals(
            "## English Release Notes\n\n- Fixed floating PTT disappearing during idle listening.",
            parsed.resolve(preferChinese = false),
        )
        assertEquals(
            "## 中文更新说明\n\n- 修复浮窗长时间静默收听消失的问题。",
            parsed.resolve(preferChinese = true),
        )
    }

    @Test fun splitsLegacyChinesePreambleFollowedByEnglishHeading() {
        val raw =
            """
            # TS3 Mobile 1.3.1

            - 蓝牙输出默认使用标准音轨 AudioTrack，降低卡顿。

            ---

            ## English

            - Bluetooth output now defaults to standard AudioTrack mode.
            """.trimIndent()

        val parsed = parseLocalizedReleaseNotes(raw)
        assertTrue(parsed.isBilingual)
        assertEquals(
            "## English\n\n- Bluetooth output now defaults to standard AudioTrack mode.",
            parsed.resolve(preferChinese = false),
        )
        assertEquals(
            "# TS3 Mobile 1.3.1\n\n- 蓝牙输出默认使用标准音轨 AudioTrack，降低卡顿。",
            parsed.resolve(preferChinese = true),
        )
    }

    @Test fun splitsEnglishPreambleFollowedByChineseSummaryHeading() {
        val raw =
            """
            [English](#added) · [简体中文](#中文摘要)

            ### Added

            - Channel file uploads up to 20 MiB with progress display.

            ### 中文摘要（1.4.0）

            - 支持上传 20 MiB 以内的频道文件并显示进度。
            """.trimIndent()

        val parsed = parseLocalizedReleaseNotes(raw)
        assertTrue(parsed.isBilingual)
        assertEquals(
            "### Added\n\n- Channel file uploads up to 20 MiB with progress display.",
            parsed.resolve(preferChinese = false),
        )
        assertEquals(
            "### 中文摘要（1.4.0）\n\n- 支持上传 20 MiB 以内的频道文件并显示进度。",
            parsed.resolve(preferChinese = true),
        )
    }

    @Test fun singleLanguageReleasesFallbackWithoutBilingualToggle() {
        val englishOnly = "# Release 1.2.0\n\n## Highlights\n\n- Audio focus improvements."
        val parsedEn = parseLocalizedReleaseNotes(englishOnly)
        assertFalse(parsedEn.isBilingual)
        assertNull(parsedEn.chinese)
        assertEquals(englishOnly, parsedEn.resolve(preferChinese = false))
        assertEquals(englishOnly, parsedEn.resolve(preferChinese = true))

        val chineseOnly = "## 简体中文\n\n- 仅包含中文说明的旧版本。"
        val parsedZh = parseLocalizedReleaseNotes(chineseOnly)
        assertFalse(parsedZh.isBilingual)
        assertNull(parsedZh.english)
        assertEquals(chineseOnly, parsedZh.resolve(preferChinese = false))
        assertEquals(chineseOnly, parsedZh.resolve(preferChinese = true))
    }

    @Test fun stripsStrayHtmlCommentsOutsideCodeFencesWhilePreservingCodeExamples() {
        val raw =
            """
            <!-- internal note -->
            # Release

            ```markdown
            <!-- lang:en -->
            Example marker inside code fence
            ```
            """.trimIndent()

        val parsed = parseLocalizedReleaseNotes(raw)
        assertFalse(parsed.isBilingual)
        val resolved = parsed.resolve(preferChinese = false)
        assertFalse(resolved.contains("internal note"))
        assertTrue(resolved.contains("<!-- lang:en -->"))
        assertTrue(resolved.contains("Example marker inside code fence"))
    }

    @Test fun blankNotesReturnEmptyFallback() {
        val parsed = parseLocalizedReleaseNotes("   \r\n\t  ")
        assertFalse(parsed.isBilingual)
        assertEquals("", parsed.resolve(preferChinese = false))
        assertEquals("", parsed.resolve(preferChinese = true))
    }
}
