package com.wuming.android.tv.player.exo

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class Ac3PcmFallbackTest {
    @Test
    fun selectsOnlyTheAffectedFirmwareIdentity() {
        fun matches(manufacturer: String, model: String, device: String) =
            CapabilityRenderersFactory.requiresAc3Pcm(manufacturer, model, device)

        assertTrue(matches("SkyworthDigitalRT", "Q601B", "cupid-p2"))
        assertFalse(matches("SkyworthDigitalRT", "Q601B", "other"))
        assertFalse(matches("SkyworthDigitalRT", "another-model", "cupid-p2"))
        assertFalse(matches("other", "Q601B", "cupid-p2"))
    }

    @Test
    fun rejectsDirectAndOffloadedAc3WhileKeepingOtherSinkCapabilities() {
        val offload = AudioOffloadSupport.Builder().setIsFormatSupported(true).build()
        val delegate = Proxy.newProxyInstance(AudioSink::class.java.classLoader, arrayOf(AudioSink::class.java)) { _, method, args ->
            val format = args!!.single() as Format
            assertTrue(format.sampleMimeType != MimeTypes.AUDIO_AC3)
            when (method.name) {
                "supportsFormat" -> true
                "getFormatSupport" -> AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
                "getFormatOffloadSupport" -> offload
                else -> error("Unexpected call: " + method.name)
            }
        } as AudioSink
        val sink = Ac3PcmSink(delegate)
        fun format(mimeType: String) = Format.Builder().setSampleMimeType(mimeType).build()

        val ac3 = format(MimeTypes.AUDIO_AC3)
        assertFalse(sink.supportsFormat(ac3))
        assertEquals(AudioSink.SINK_FORMAT_UNSUPPORTED, sink.getFormatSupport(ac3))
        assertSame(AudioOffloadSupport.DEFAULT_UNSUPPORTED, sink.getFormatOffloadSupport(ac3))

        for (mime in listOf(MimeTypes.AUDIO_RAW, MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_E_AC3)) {
            val audio = format(mime)
            assertTrue(sink.supportsFormat(audio))
            assertEquals(AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY, sink.getFormatSupport(audio))
            assertSame(offload, sink.getFormatOffloadSupport(audio))
        }
    }
}
