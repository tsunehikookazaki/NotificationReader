package net.the_okazakis.notificationreader

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationLogicTest {

    data class TestCase(
        val name: String,
        val title: String,
        val text: String,
        val globalKeywords: Set<String>,
        val appKeywords: Set<String>,
        val expectedMatch: Boolean,
        val expectedSpeech: String
    )

    data class SimResult(val matched: Boolean, val speech: String)

    private fun simulateNotification(tc: TestCase): SimResult {
        val allKeywords = tc.globalKeywords + tc.appKeywords
        val content = "${tc.title} ${tc.text}"

        val found = if (allKeywords.isNotEmpty()) {
            allKeywords.any { content.contains(it, ignoreCase = true) }
        } else {
            true
        }

        if (!found) return SimResult(false, "")

        var cleanTitle = tc.title
        var cleanText = tc.text
        allKeywords.forEach { keyword ->
            cleanTitle = cleanTitle.replace(keyword, "", ignoreCase = true)
            cleanText = cleanText.replace(keyword, "", ignoreCase = true)
        }

        val appName = "LINE"
        val speechText = "${appName}から通知です。 ${cleanTitle}。 ${cleanText}"

        return SimResult(true, speechText)
    }

    @Test
    fun testNotificationLogic() {
        val testCases = listOf(
            TestCase(
                name = "Basic match and remove",
                title = "重要",
                text = "会議は @# 10時からです",
                globalKeywords = setOf("@#"),
                appKeywords = emptySet(),
                expectedMatch = true,
                expectedSpeech = "LINEから通知です。 重要。 会議は  10時からです"
            ),
            TestCase(
                name = "Sequence mismatch",
                title = "テスト",
                text = "あ@い#う",
                globalKeywords = setOf("@#"),
                appKeywords = emptySet(),
                expectedMatch = false,
                expectedSpeech = ""
            )
        )

        for (tc in testCases) {
            val result = simulateNotification(tc)
            assertEquals(tc.expectedMatch, result.matched)
            if (result.matched) {
                assertEquals(tc.expectedSpeech, result.speech)
            }
        }
    }
}
