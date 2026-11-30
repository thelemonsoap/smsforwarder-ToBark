package com.lanbing.smsforwarder.localsend

import android.security.keystore.KeyProperties
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.lanbing.smsforwarder.ui.connectionQrBitmap
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 34])
class LocalSendConnectCodeTest {
    private val fingerprint = "a1".repeat(32)

    @Test fun receiveCodeSurvivesRealQrEncodingAndDecodingWithUnicodeAlias() {
        val payload = LocalSendConnectCode.encode("192.168.20.4", 53318, fingerprint.uppercase(), "我的 Android 📱 & Mac")
        val bitmap = connectionQrBitmap(payload)
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val decoded = MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width, bitmap.height, pixels))),
            mapOf(DecodeHintType.CHARACTER_SET to "UTF-8")).text
        assertEquals(payload, decoded)
        assertEquals(LocalSendConnection("192.168.20.4", 53318, fingerprint, "我的 Android 📱 & Mac"), LocalSendConnectCode.parse(decoded))
        assertFalse(payload.contains("pin="))
        assertFalse(payload.contains("key="))
    }

    @Test fun httpsDeviceAddressesSupportDefaultAndExplicitPortsAndPrivateIpv6() {
        assertEquals(LocalSendConnection("192.168.1.3", 53317), LocalSendConnectCode.parse("https://192.168.1.3"))
        assertEquals(LocalSendConnection("192.168.1.3", 443), LocalSendConnectCode.parse("https://192.168.1.3:443/"))
        assertEquals(LocalSendConnection("192.168.1.3", 53317), LocalSendConnectCode.parse("https://192.168.1.3:53317/?pin=123456"))
        val ipv6 = LocalSendConnectCode.parse("https://[fd00::1234]:53318/")
        assertEquals(53318, ipv6.port)
        assertTrue(ipv6.address.startsWith("fd00:"))
    }

    @Test fun malformedOrExternalCodesCannotOpenAnUnrelatedServiceOrDowngradeTls() {
        val code = LocalSendConnectCode.encode("192.168.1.4", 53317, fingerprint, "Receiver")
        listOf(
            "http://192.168.1.4:53317", "https://example.com", "https://8.8.8.8:53317",
            "https://api.day.app/deviceKey/", "https://192.168.1.4:53317/download",
            "https://user:password@192.168.1.4:53317", "https://192.168.1.4:53317/?key=secret",
            "https://192.168.1.4:53317/#fragment", "https://0.0.0.0:53317", "https://224.0.0.1:53317",
            "https://[2001:4860:4860::8888]:53317", "https://192.168.1.4:53317/\u0000",
            code + "&port=443", code + "&key=secret", code.replace("v=1", "v=2"),
            code.replace("connect?", "other?"), code.replace("port=53317", "port=0"),
            code.replace("port=53317", "port=65536"), code.replace(fingerprint, "abc"),
            code.replace("192.168.1.4", "example.com"), code.replace("192.168.1.4", "8.8.8.8"),
            "x".repeat(2049)
        ).forEach { invalid ->
            assertThrows("Must reject $invalid", IllegalArgumentException::class.java) { LocalSendConnectCode.parse(invalid) }
        }
    }

    @Test fun androidIdentityAuthorizesTlsRawSignaturesAndRotatesOnlyLocalTransferIdentity() {
        val spec = LocalSendTls.identitySpec()
        assertEquals("smsforwarder.localsend.tls.v3", spec.keystoreAlias)
        assertEquals(2048, spec.keySize)
        assertEquals(KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY, spec.purposes)
        assertTrue(spec.digests.contains(KeyProperties.DIGEST_NONE))
        assertTrue(spec.digests.contains(KeyProperties.DIGEST_SHA256))
        assertTrue(spec.signaturePaddings.contains(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1))
        assertTrue(spec.signaturePaddings.contains(KeyProperties.SIGNATURE_PADDING_RSA_PSS))
        assertTrue(spec.encryptionPaddings.contains(KeyProperties.ENCRYPTION_PADDING_NONE))
        assertFalse(spec.isUserAuthenticationRequired)
    }
}
