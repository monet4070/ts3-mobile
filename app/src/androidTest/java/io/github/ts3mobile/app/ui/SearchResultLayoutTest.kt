package io.github.ts3mobile.app.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.toSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class SearchResultLayoutTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun userNameChannelAndJoinShareOneStructuredRow() {
        val fixture = UiFixture(connected = true)
        rule.setContent { fixture.Render() }
        rule.onNodeWithContentDescription("More options").performClick()
        rule.onNodeWithText("Find channels and users").performScrollTo().performClick()
        // Keep the IME from resizing the lazy list during measurement. SelectedFeaturesTest
        // exercises the same search with keyboard input and the IME search action.
        rule.onNodeWithText("Channel, topic or nickname")
            .performSemanticsAction(SemanticsActions.SetText) { setText -> assertTrue(setText(AnnotatedString("Morgan"))) }
            .assertIsNotFocused()
        val row = hasTestTag("discovery_user_4")
        rule.onNode(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(row)
        val inRow = hasAnyAncestor(row)
        val nameNode = rule.onNode(hasText("Morgan") and inRow).fetchSemanticsNode()
        val channelNode = rule.onNode(hasText("Design studio") and inRow).fetchSemanticsNode()
        val join = rule.onNode(hasContentDescription("Join this user’s channel") and inRow)
        val actionNode = join.fetchSemanticsNode()
        rule.runOnIdle {
            val name = Rect(nameNode.positionInRoot, nameNode.size.toSize())
            val channel = Rect(channelNode.positionInRoot, channelNode.size.toSize())
            val action = Rect(actionNode.positionInRoot, actionNode.size.toSize())
            assertTrue("Channel subtitle must be below the user name", channel.top >= name.bottom)
            assertTrue(
                "Join must remain beside the name/channel group",
                action.left > name.left && action.center.y > name.top && action.center.y < channel.bottom,
            )
        }
        saveDialog("search-user")
        join.performScrollTo().assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(listOf(2 to ""), fixture.joins) }
    }

    @Test fun currentChannelHasAnExplicitStatusAndLargeTextActionsRemainVisible() {
        val fixture = UiFixture(connected = true)
        rule.setContent { fixture.Render(locale = "zh-CN", fontScale = 1.8f, dark = true) }
        rule.onNodeWithContentDescription("更多选项").performClick()
        rule.onNodeWithText("查找频道与用户").performScrollTo().performClick()
        rule.onNodeWithTag("discovery_channel_1").assertIsDisplayed()
        rule.onNode(hasContentDescription("当前频道") and hasAnyAncestor(hasTestTag("discovery_channel_1"))).assertIsDisplayed()
        rule.onNodeWithText("关闭").assertIsDisplayed()
        saveDialog("search-zh-dark-large")
    }

    private fun saveDialog(name: String) {
        val file = File(rule.activity.getExternalFilesDir(null), "ui-hierarchy/" + name + ".png")
        file.parentFile?.mkdirs()
        file.outputStream().use {
            check(rule.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
