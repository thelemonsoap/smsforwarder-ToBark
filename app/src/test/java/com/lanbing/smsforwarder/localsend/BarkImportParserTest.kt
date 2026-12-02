package com.lanbing.smsforwarder.localsend

import com.lanbing.smsforwarder.utils.WebhookSender
import org.junit.Assert.*
import org.junit.Test

class BarkImportParserTest {
    @Test fun bareOfficialUrlCreatesAChannelThatStillNeedsEncryptionSetup() {
        val candidate = BarkImportParser.parse("https://api.day.app/ExampleDevice/")!!
        assertEquals("https://api.day.app", candidate.server)
        assertEquals("ExampleDevice", candidate.deviceKey)
        assertEquals("", candidate.encryptionKey)
        assertTrue(WebhookSender.isSecureBarkUrl(candidate.target()))
    }
    @Test fun labelledServerAndSeparateKeysAreUnambiguous() {
        val key = "0123456789abcdef0123456789abcdef"
        val candidate = BarkImportParser.parse("Bark服务器: https://bark.example.test/\nDeviceKey: demoDevice\n加密密钥: $key")!!
        assertEquals("https://bark.example.test/demoDevice/", candidate.target())
        assertEquals(key, candidate.encryptionKey)
        assertEquals("", candidate.ambiguousKey)
        assertNotNull(BarkImportParser.parse("地址: https://api.day.app/demo/\nKey: abcdef123456"))
        assertNotNull(BarkImportParser.parse("Address: https://bark.example.test/demo/\nKey: abcdef123456"))
        assertThrows(IllegalArgumentException::class.java) { BarkImportCandidate("https://api.day.app", "demo\u0000").target() }
    }
    @Test fun genericKeyAndUnlabelledKeyAreNeverGuessed() {
        listOf("Key: abcdef123456", "abcdef123456").forEach { key ->
            val candidate = BarkImportParser.parse("https://api.day.app/demo/\n$key")!!
            assertEquals("abcdef123456", candidate.ambiguousKey)
            assertEquals("", candidate.encryptionKey)
        }
    }
    @Test fun extraExampleBodyIsOnlyRemovedWithAVisibleWarning() {
        val candidate = BarkImportParser.parse("https://api.day.app/demo/example-title/example-body/")!!
        assertEquals("https://api.day.app/demo/", candidate.target())
        assertNotNull(candidate.warning)
        val repeated = BarkImportParser.parse("Bark: https://bark.example.test/demo/\nDeviceKey: demo")!!
        assertEquals("https://bark.example.test/demo/", repeated.target())
    }
    @Test fun ordinaryTextUnsafeUrlsAndUnlabelledCustomUrlsDoNotTriggerImport() {
        listOf("普通消息", "See https://api.day.app/demo/ thanks", "http://api.day.app/demo/", "https://user:pass@api.day.app/demo/",
            "https://api.day.app/demo/?body=hello", "https://api.day.app/demo/#body", "https://example.test/demo/",
            "https://api.day.app/demo/\nhttps://api.day.app/other/", "https://api.day.app/a%2Fb/", "x".repeat(70_000)).forEach {
            assertNull("Must not import: ${it.take(80)}", BarkImportParser.parse(it))
        }
        assertNotNull(BarkImportParser.parse("https://example.test/demo/", manual = true))
    }
}
