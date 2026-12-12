package com.andsv.parent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Watchlist results: every match is kept, with its source, app and time.
 *
 * Runs under Robolectric: org.json and the Activity classes are Android
 * stubs in a plain JVM unit test, so parsing would throw and every
 * "empty" assertion would pass for the wrong reason.
 */
@RunWith(RobolectricTestRunner::class)
class ApiParseTest {

    private val api = Api("https://example.invalid", null)

    @Test
    fun watchMatchesKeepsEveryMatchWithItsSource() {
        val json = """
            {
              "term": "odk",
              "totalMatches": 3,
              "groups": [
                {
                  "key": "chat:WhatsApp:Preshy",
                  "title": "Preshy",
                  "app": "com.whatsapp",
                  "count": 2,
                  "matches": [
                    {"id": "m1", "capturedAt": "2026-12-10T16:51:46Z", "kind": "message",
                     "term": "odk", "source": "chat", "text": "odk is here",
                     "app": "com.whatsapp"},
                    {"id": "m2", "capturedAt": "2026-12-10T16:52:00Z", "kind": "message",
                     "term": "odk", "source": "notification", "text": "odk alert",
                     "app": "com.whatsapp"}
                  ]
                },
                {
                  "key": "call:08031234567",
                  "title": "08031234567",
                  "app": "",
                  "count": 1,
                  "matches": [
                    {"id": "c1", "capturedAt": "2026-12-09T10:00:00Z", "kind": "call",
                     "term": "08031234567", "number": "08031234567", "app": ""}
                  ]
                }
              ]
            }
        """.trimIndent()
        val result = api.parseWatchMatches(json)
        assertEquals(3, result.totalMatches)
        assertEquals(2, result.groups.size)
        val chat = result.groups[0]
        assertEquals("Preshy", chat.title)
        assertEquals(2, chat.matches.size)
        assertEquals("chat", chat.matches[0].source)
        assertEquals("odk is here", chat.matches[0].text)
        assertEquals("notification", chat.matches[1].source)
        assertEquals("odk alert", chat.matches[1].text)
        val call = result.groups[1]
        assertEquals(1, call.matches.size)
        assertEquals("call", call.matches[0].kind)
        assertEquals("08031234567", call.matches[0].number)
    }

    @Test
    fun watchMatchesWithNoGroupsIsEmpty() {
        val result = api.parseWatchMatches("""{"term": "x", "totalMatches": 0, "groups": []}""")
        assertEquals(0, result.totalMatches)
        assertTrue(result.groups.isEmpty())
    }

    @Test
    fun malformedWatchMatchesIsEmptyNotACrash() {
        val result = api.parseWatchMatches("not json at all")
        assertEquals(0, result.totalMatches)
        assertTrue(result.groups.isEmpty())
    }

    @Test
    fun usageSecondsComeFromForegroundMs() {
        assertEquals(120L, UsageActivity.aggregateSeconds(JSONObject("""{"foregroundMs": 120000}""")))
        assertEquals(90L, UsageActivity.aggregateSeconds(JSONObject("""{"durationMs": 90000}""")))
        assertEquals(45L, UsageActivity.aggregateSeconds(JSONObject("""{"durationSec": 45}""")))
        assertEquals(0L, UsageActivity.aggregateSeconds(JSONObject("""{}""")))
    }

    @Test
    fun mediaItemsParseFromServerPayloads() {
        val photo = JSONObject(
            """{"eventId": "e1", "mediaType": "photo", "contentType": "image/jpeg",
                "size": 123456, "app": "com.whatsapp", "name": "IMG-1.jpg",
                "capturedAt": "2026-12-12T15:38:36Z"}""",
        )
        val item = MediaActivity.parse(photo)!!
        assertEquals("e1", item.id)
        assertEquals(MediaFilter.Kind.PHOTO, item.kind)
        assertEquals("IMG-1.jpg", item.name)
        val voice = JSONObject(
            """{"eventId": "e2", "mediaType": "voice", "contentType": "audio/ogg",
                "size": 5000, "durationSec": 12, "capturedAt": "2026-12-12T11:40:28Z"}""",
        )
        assertEquals(MediaFilter.Kind.VOICE, MediaActivity.parse(voice)!!.kind)
        assertEquals(12L, MediaActivity.parse(voice)!!.durationSec)
    }
}
