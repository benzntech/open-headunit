package com.andrerinas.openheadunit.connection.carplaybox

import android.app.Application
import android.media.AudioManager
import com.andrerinas.openheadunit.aap.protocol.AudioConfigs
import com.andrerinas.openheadunit.aap.protocol.Channel
import com.andrerinas.openheadunit.decoder.audio.AudioDecoder
import com.andrerinas.openheadunit.decoder.audio.AudioRoutingPolicy
import com.andrerinas.openheadunit.decoder.audio.PcmConverter
import com.andrerinas.openheadunit.decoder.audio.PcmInputFormat
import com.andrerinas.openheadunit.utils.Settings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [28])
class AudioDecoderBoxSinkTest {

    private class FakeFocus : BoxAudioFocus {
        val requests = mutableListOf<Pair<Int, Int>>()
        val usages = mutableListOf<AudioRoutingPolicy.CarUsage?>()
        var abandons = 0
        override fun request(stream: Int, focusGain: Int, carUsage: AudioRoutingPolicy.CarUsage?) {
            requests += stream to focusGain
            usages += carUsage
        }
        override fun abandon() {
            abandons++
        }
    }

    @Test
    fun focusGainMatchesChannelRole() {
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, AudioDecoderBoxSink.focusGainFor(Channel.ID_AUD))
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, AudioDecoderBoxSink.focusGainFor(Channel.ID_AU1))
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT, AudioDecoderBoxSink.focusGainFor(Channel.ID_AU2))
    }

    @Test
    fun configureRequestsFocusAndCloseAbandonsItWhenAudioSinkEnabled() {
        val context = RuntimeEnvironment.getApplication()
        val settings = Settings(context).apply { enableAudioSink = true }
        val decoder = mock(AudioDecoder::class.java)
        val session = AudioDecoder().captureSession()
        `when`(decoder.openSession(org.mockito.ArgumentMatchers.any() ?: AudioDecoder.PlaybackCallbacks())).thenReturn(session)
        val focus = FakeFocus()
        val sink = AudioDecoderBoxSink(decoder, settings, focus)

        sink.open()
        sink.configure(Channel.ID_AUD, CarPlayBoxAudioFormat.Format(48_000, 2))
        sink.configure(Channel.ID_AU1, CarPlayBoxAudioFormat.Format(16_000, 1))
        sink.close()

        assertEquals(
            listOf(
                AudioConfigs.stream(Channel.ID_AUD, settings) to AudioManager.AUDIOFOCUS_GAIN,
                AudioConfigs.stream(Channel.ID_AU1, settings) to AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            ),
            focus.requests,
        )
        // Android streams, the default off an automotive device: no usage replaces the streams.
        assertEquals(listOf(null, null), focus.usages)
        assertEquals(1, focus.abandons)
    }

    @Test
    fun carAudioUsagesRequestFocusWithEachChannelsUsage() {
        val context = RuntimeEnvironment.getApplication()
        val settings = Settings(context).apply {
            enableAudioSink = true
            separateAudioStreams = true
            audioRouting = AudioRoutingPolicy.Mode.CAR_USAGES
        }
        val decoder = mock(AudioDecoder::class.java)
        val session = AudioDecoder().captureSession()
        `when`(decoder.openSession(org.mockito.ArgumentMatchers.any() ?: AudioDecoder.PlaybackCallbacks())).thenReturn(session)
        val focus = FakeFocus()
        val sink = AudioDecoderBoxSink(decoder, settings, focus)

        sink.open()
        sink.configure(Channel.ID_AUD, CarPlayBoxAudioFormat.Format(48_000, 2))
        sink.configure(Channel.ID_AU1, CarPlayBoxAudioFormat.Format(16_000, 1))
        sink.close()

        assertEquals(
            listOf(
                AudioManager.STREAM_MUSIC to AudioManager.AUDIOFOCUS_GAIN,
                AudioManager.STREAM_MUSIC to AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
            ),
            focus.requests,
        )
        assertEquals(
            listOf(AudioRoutingPolicy.carOutput(Channel.ID_AUD), AudioRoutingPolicy.carOutput(Channel.ID_AU1)),
            focus.usages,
        )
    }

    @Test
    fun disabledAudioSinkNeverRequestsFocusOrOpensSession() {
        val context = RuntimeEnvironment.getApplication()
        val settings = Settings(context).apply { enableAudioSink = false }
        val decoder = mock(AudioDecoder::class.java)
        val focus = FakeFocus()
        val sink = AudioDecoderBoxSink(decoder, settings, focus)

        sink.open()
        sink.configure(Channel.ID_AUD, CarPlayBoxAudioFormat.Format(48_000, 2))
        sink.write(Channel.ID_AUD, ByteArray(16), 0, 16)
        sink.close()

        assertTrue(focus.requests.isEmpty())
        assertEquals(1, focus.abandons)
        verify(decoder, never()).openSession(org.mockito.ArgumentMatchers.any() ?: AudioDecoder.PlaybackCallbacks())
    }

    private fun <T> anyNonNull(fallback: T): T {
        org.mockito.ArgumentMatchers.any<T>()
        return fallback
    }

    private fun <T> eqNonNull(value: T): T {
        org.mockito.ArgumentMatchers.eq(value)
        return value
    }

    private fun stubDecode(decoder: AudioDecoder, session: AudioDecoder.PlaybackSession, onDecode: (ByteArray, Int, Int) -> Unit) {
        doAnswer { inv ->
            val buf = inv.getArgument<ByteArray>(1)
            val off = inv.getArgument<Int>(2)
            val len = inv.getArgument<Int>(3)
            onDecode(buf, off, len)
            null
        }.`when`(decoder).decode(
            org.mockito.ArgumentMatchers.eq(Channel.ID_AUD),
            anyNonNull(ByteArray(0)),
            org.mockito.ArgumentMatchers.anyInt(),
            org.mockito.ArgumentMatchers.anyInt(),
            eqNonNull(session),
            org.mockito.ArgumentMatchers.anyLong(),
        )
    }

    @Test
    fun unalignedStereoPcmWritesBufferPartialBytesUntilFullFrames() {
        val context = RuntimeEnvironment.getApplication()
        val settings = Settings(context).apply { enableAudioSink = true }
        val decoder = mock(AudioDecoder::class.java)
        val session = AudioDecoder().captureSession()
        `when`(decoder.openSession(anyNonNull(AudioDecoder.PlaybackCallbacks()))).thenReturn(session)
        val emitted = mutableListOf<ByteArray>()
        val converter = PcmConverter()
        stubDecode(decoder, session) { buf, off, len ->
            converter.convert(buf, off, len, PcmInputFormat(44_100, 2))
            emitted += buf.copyOfRange(off, off + len)
        }

        val sink = AudioDecoderBoxSink(decoder, settings, FakeFocus())
        sink.open()
        sink.configure(Channel.ID_AUD, CarPlayBoxAudioFormat.Format(44_100, 2))
        sink.write(Channel.ID_AUD, byteArrayOf(1, 2, 3, 4, 5), 0, 5)
        sink.write(Channel.ID_AUD, byteArrayOf(6, 7, 8), 0, 3)
        sink.write(Channel.ID_AUD, byteArrayOf(9), 0, 1)
        sink.write(Channel.ID_AUD, byteArrayOf(0), 0, 0)
        sink.write(Channel.ID_AUD, byteArrayOf(10, 11, 12), 0, 3)
        sink.close()

        assertEquals(3, emitted.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), emitted[0])
        assertArrayEquals(byteArrayOf(5, 6, 7, 8), emitted[1])
        assertArrayEquals(byteArrayOf(9, 10, 11, 12), emitted[2])
    }

    @Test
    fun reconfigureAndCloseDiscardTrailingPartialBytesAndAacPassesThrough() {
        val context = RuntimeEnvironment.getApplication()
        val settings = Settings(context).apply { enableAudioSink = true }
        val decoder = mock(AudioDecoder::class.java)
        val session = AudioDecoder().captureSession()
        `when`(decoder.openSession(anyNonNull(AudioDecoder.PlaybackCallbacks()))).thenReturn(session)
        val emitted = mutableListOf<ByteArray>()
        stubDecode(decoder, session) { buf, off, len ->
            emitted += buf.copyOfRange(off, off + len)
        }

        val sink = AudioDecoderBoxSink(decoder, settings, FakeFocus())
        sink.open()
        sink.configure(Channel.ID_AUD, CarPlayBoxAudioFormat.Format(44_100, 2))
        sink.write(Channel.ID_AUD, byteArrayOf(1, 2, 3, 4, 5), 0, 5)
        // Switching to mono must drop the dangling stereo byte 5.
        sink.configure(Channel.ID_AUD, CarPlayBoxAudioFormat.Format(16_000, 1))
        sink.write(Channel.ID_AUD, byteArrayOf(10), 0, 1)
        sink.write(Channel.ID_AUD, byteArrayOf(11, 12), 0, 2)
        // Switching to AAC must drop dangling mono byte 12 and pass unaligned payloads through.
        sink.configure(Channel.ID_AUD, CarPlayBoxAudioFormat.Format(48_000, 2, isAac = true))
        sink.write(Channel.ID_AUD, byteArrayOf(21, 22, 23, 24, 25), 0, 5)
        // Closing must drop any dangling bytes from a subsequent PCM stream.
        sink.configure(Channel.ID_AUD, CarPlayBoxAudioFormat.Format(44_100, 2))
        sink.write(Channel.ID_AUD, byteArrayOf(30, 31), 0, 2)
        sink.close()
        sink.open()
        sink.configure(Channel.ID_AUD, CarPlayBoxAudioFormat.Format(44_100, 2))
        sink.write(Channel.ID_AUD, byteArrayOf(41, 42, 43, 44), 0, 4)

        assertEquals(4, emitted.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), emitted[0])
        assertArrayEquals(byteArrayOf(10, 11), emitted[1])
        assertArrayEquals(byteArrayOf(21, 22, 23, 24, 25), emitted[2])
        assertArrayEquals(byteArrayOf(41, 42, 43, 44), emitted[3])
    }

    @Test
    fun pcmFrameAlignerHandlesOffsetsAndZeroCopyAlignedChunks() {
        val aligner = PcmFrameAligner(4)
        val aligned = byteArrayOf(99, 1, 2, 3, 4, 99)
        var seenBuf: ByteArray? = null
        var seenOff = -1
        var seenLen = -1
        aligner.align(aligned, 1, 4) { buf, off, len ->
            seenBuf = buf; seenOff = off; seenLen = len
        }
        assertSame(aligned, seenBuf)
        assertEquals(1, seenOff)
        assertEquals(4, seenLen)

        val chunks = mutableListOf<ByteArray>()
        aligner.align(byteArrayOf(99, 5, 6, 7, 8, 9, 10, 99), 1, 6) { buf, off, len ->
            chunks += buf.copyOfRange(off, off + len)
        }
        aligner.align(byteArrayOf(99, 11, 99), 1, 1) { buf, off, len ->
            chunks += buf.copyOfRange(off, off + len)
        }
        aligner.align(byteArrayOf(99, 12, 13, 14, 15, 16, 99), 1, 5) { buf, off, len ->
            chunks += buf.copyOfRange(off, off + len)
        }
        assertEquals(2, chunks.size)
        assertArrayEquals(byteArrayOf(5, 6, 7, 8), chunks[0])
        assertArrayEquals(byteArrayOf(9, 10, 11, 12, 13, 14, 15, 16), chunks[1])
    }
}
