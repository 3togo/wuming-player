package com.wuming.android.tv.player.exo

import android.content.Context
import android.os.Build
import android.os.Handler
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import com.wuming.android.tv.player.exo.ac3.FfmpegAudioRenderer
import java.util.ArrayList

/** Retains extension renderers while caching exact-format video capability queries. */
internal class CapabilityRenderersFactory(
    context: Context,
) : DefaultRenderersFactory(context) {
    private val useAc3Pcm = requiresAc3Pcm(Build.MANUFACTURER, Build.MODEL, Build.DEVICE)

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean,
    ): AudioSink? {
        val sink = super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)
        return if (useAc3Pcm && sink != null) Ac3PcmSink(sink) else sink
    }

    override fun buildAudioRenderers(
        context: Context,
        mode: Int,
        selector: MediaCodecSelector,
        fallback: Boolean,
        audioSink: AudioSink,
        handler: Handler,
        listener: AudioRendererEventListener,
        renderers: ArrayList<Renderer>,
    ) {
        if (useAc3Pcm) renderers.add(FfmpegAudioRenderer(handler, listener, audioSink))
        super.buildAudioRenderers(context, mode, selector, fallback, audioSink, handler, listener, renderers)
    }

    override fun buildVideoRenderers(
        context: Context,
        mode: Int,
        selector: MediaCodecSelector,
        fallback: Boolean,
        handler: Handler,
        listener: VideoRendererEventListener,
        joiningTime: Long,
        renderers: ArrayList<Renderer>,
    ) {
        super.buildVideoRenderers(context, mode, selector, fallback, handler, listener, joiningTime, renderers)
        for (i in renderers.indices) {
            if (renderers[i].javaClass != MediaCodecVideoRenderer::class.java) continue
            renderers[i] =
                CachedVideoRenderer(
                    MediaCodecVideoRenderer
                        .Builder(context)
                        .setCodecAdapterFactory(getCodecAdapterFactory())
                        .setMediaCodecSelector(selector)
                        .setAllowedJoiningTimeMs(joiningTime)
                        .setEnableDecoderFallback(fallback)
                        .setEventHandler(handler)
                        .setEventListener(listener)
                        .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY),
                )
        }
    }

    private class CachedVideoRenderer(
        builder: MediaCodecVideoRenderer.Builder,
    ) : MediaCodecVideoRenderer(builder) {
        @Throws(MediaCodecUtil.DecoderQueryException::class)
        override fun supportsFormat(
            selector: MediaCodecSelector,
            format: Format,
        ): Int = VideoCapabilityCache.get().resolve(format) { super.supportsFormat(selector, format) }
    }

    companion object {
        // This firmware advertises AC-3 direct output but repeatedly underruns in that mode.
        fun requiresAc3Pcm(manufacturer: String, model: String, device: String): Boolean =
            manufacturer.equals("SkyworthDigitalRT", ignoreCase = true) && model == "Q601B" && device == "cupid-p2"
    }
}

internal class Ac3PcmSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    override fun supportsFormat(format: Format): Boolean =
        format.sampleMimeType != MimeTypes.AUDIO_AC3 && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (format.sampleMimeType == MimeTypes.AUDIO_AC3) AudioSink.SINK_FORMAT_UNSUPPORTED
        else super.getFormatSupport(format)

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        if (format.sampleMimeType == MimeTypes.AUDIO_AC3) AudioOffloadSupport.DEFAULT_UNSUPPORTED
        else super.getFormatOffloadSupport(format)
}
