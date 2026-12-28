package inc.`fun`.joyride.gemini

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GeminiClientTest {
    private val client = GeminiClient("gemini-2.5-flash", "test-key")

    @Test fun acceptsOneJsonAction() {
        val actions = client.parseActions(
            """{"candidates":[{"content":{"parts":[{"text":"{\"actions\":[{\"action\":\"back\"}]}"}]}}]}"""
        )
        assertEquals(1, actions.size)
        assertEquals("back", actions.single().getString("action"))
    }

    @Test fun rejectsMultipleActionsFromOneScreenSnapshot() {
        val body =
            """{"candidates":[{"content":{"parts":[{"text":"{\"actions\":[{\"action\":\"back\"},{\"action\":\"home\"}]}"}]}}]}"""
        assertThrows(IllegalArgumentException::class.java) { client.parseActions(body) }
    }

    @Test fun ignoresThoughtPartsAndAcceptsFinalAction() {
        val body =
            """{"candidates":[{"content":{"parts":[{"thought":true,"text":"I should go back"},{"text":"{\"actions\":[{\"action\":\"back\"}]}"}]}}]}"""
        assertEquals(1, client.parseActions(body).size)
    }
}
