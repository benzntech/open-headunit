package com.andrerinas.openheadunit.connection.carplaynative.airplay

import com.andrerinas.openheadunit.aap.protocol.Channel
import com.andrerinas.openheadunit.connection.carplaybox.BoxAudioSink
import com.andrerinas.openheadunit.connection.carplaybox.CarPlayBoxAudioFormat
import com.andrerinas.openheadunit.connection.carplaynative.crypto.CarPlayCrypto
import com.andrerinas.openheadunit.connection.carplaynative.crypto.Nonces
import com.andrerinas.openheadunit.connection.carplaynative.net.AirPlayDatagram
import com.andrerinas.openheadunit.connection.carplaynative.net.AirPlaySocketFactory
import com.andrerinas.openheadunit.connection.carplaynative.net.AirPlayTcpListener
import com.andrerinas.openheadunit.connection.carplaynative.net.AirPlayUdpEndpoint
import com.andrerinas.openheadunit.decoder.audio.PcmConverter
import com.andrerinas.openheadunit.decoder.audio.PcmInputFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AudioReceiverTest {

    private val key = ByteArray(32) { 7 }
    private val peer = InetAddress.getLoopbackAddress()

    private fun sealPacket(counter: Long, plain: ByteArray): ByteArray {
        val header = byteArrayOf(
            0x80.toByte(), 0x60, 0, counter.toByte(),
            0, 0, 0, counter.toByte(),
            1, 2, 3, 4,
        )
        val sealed = CarPlayCrypto.chachaSeal(key, Nonces.counter(counter), plain, header.copyOfRange(4, 12))
        val tail = ByteArray(8) { (counter shr (8 * it)).toByte() }
        return header + sealed + tail
    }

    private fun receiveAll(format: AirPlayAudioRouting.Format, payloads: List<ByteArray>): List<ByteArray> {
        val packets = ArrayDeque(payloads.mapIndexed { i, p -> sealPacket(i.toLong(), p) })
        val done = CountDownLatch(1)
        val dataEndpoint = object : AirPlayUdpEndpoint {
            override val localPort: Int = 10001
            override fun receive(buffer: ByteArray): AirPlayDatagram {
                val next = packets.poll()
                if (next == null) {
                    done.countDown()
                    throw IOException("eof")
                }
                System.arraycopy(next, 0, buffer, 0, next.size)
                return AirPlayDatagram(next.size, peer, 20001)
            }
            override fun send(data: ByteArray, length: Int, address: InetAddress, port: Int) = Unit
            override fun close() = Unit
        }
        val controlEndpoint = object : AirPlayUdpEndpoint {
            override val localPort: Int = 10002
            override fun receive(buffer: ByteArray): AirPlayDatagram = throw IOException("eof")
            override fun send(data: ByteArray, length: Int, address: InetAddress, port: Int) = Unit
            override fun close() = Unit
        }
        val endpoints = ArrayDeque(listOf(dataEndpoint, controlEndpoint))
        val factory = object : AirPlaySocketFactory {
            override val localAddress: InetAddress = peer
            override fun bindTcp(port: Int, backlog: Int): AirPlayTcpListener = error("unused")
            override fun bindUdp(port: Int, receiveBufferBytes: Int): AirPlayUdpEndpoint = endpoints.removeFirst()
            override fun close() = Unit
        }
        val written = mutableListOf<ByteArray>()
        val sink = object : BoxAudioSink {
            override fun open() = Unit
            override fun configure(channel: Int, format: CarPlayBoxAudioFormat.Format) = Unit
            override fun write(channel: Int, buf: ByteArray, off: Int, len: Int) {
                written += buf.copyOfRange(off, off + len)
            }
            override fun close() = Unit
        }
        Resources().use { resources ->
            AudioReceiver(
                key, factory, peer,
                AirPlayAudioRouting.STREAM_TYPE_AUDIO, "speechRecognition", format,
                Channel.ID_AUD, AudioChannelFormats(), sink, resources,
            ).listen()
            check(done.await(5, TimeUnit.SECONDS)) { "AudioReceiver did not finish packets" }
        }
        return written
    }

    @Test
    fun oddAndUnalignedLpcmPacketsAreFramedBeforeEndianSwap() {
        val written = receiveAll(
            AirPlayAudioRouting.Format(AirPlayAudioRouting.Codec.LPCM, 44_100, 2),
            listOf(
                byteArrayOf(1, 2, 3, 4, 5),
                byteArrayOf(6),
                byteArrayOf(7, 8),
            ),
        )
        assertEquals(2, written.size)
        assertArrayEquals(byteArrayOf(2, 1, 4, 3), written[0])
        assertArrayEquals(byteArrayOf(6, 5, 8, 7), written[1])

        val converter = PcmConverter()
        val format = PcmInputFormat(44_100, 2)
        for (chunk in written) converter.convert(chunk, 0, chunk.size, format)
    }

    @Test
    fun aacPacketsPassThroughWithoutFramingOrByteSwap() {
        val raw = byteArrayOf(1, 2, 3, 4, 5)
        val written = receiveAll(
            AirPlayAudioRouting.Format(AirPlayAudioRouting.Codec.AAC_LC, 48_000, 2),
            listOf(raw),
        )
        assertEquals(1, written.size)
        assertArrayEquals(raw, written[0])
    }
}
