package com.dji.fireops

import com.dji.fireops.domain.model.AppConfig
import com.dji.fireops.feature.flight.liveReconnectDelayMs
import com.dji.fireops.feature.media.Pcm16AudioConverter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaOptimizationTest {
    @Test
    fun `live reconnect backoff is exponential and capped`() {
        assertEquals(1_000L, liveReconnectDelayMs(0))
        assertEquals(2_000L, liveReconnectDelayMs(1))
        assertEquals(30_000L, liveReconnectDelayMs(8))
        assertEquals(30_000L, liveReconnectDelayMs(30))
    }

    @Test
    fun `media config sanitizes urls and retry bounds`() {
        val config = AppConfig.DEFAULT.copy(
            mediaGatewayUrl = " https://media.example.com/ ",
            liveKitWsUrl = " wss://media.example.com/ ",
            liveMaxReconnectAttempts = 99
        ).sanitized()
        assertEquals("https://media.example.com", config.mediaGatewayUrl)
        assertEquals("wss://media.example.com", config.liveKitWsUrl)
        assertEquals(20, config.liveMaxReconnectAttempts)
    }

    @Test
    fun `pcm converter downsamples 48khz to 16khz`() {
        val input = ShortArray(480) { it.toShort() }
        val output = Pcm16AudioConverter.toMono16k(input, sampleRate = 48_000, channels = 1)
        assertEquals(160, output.size)
        assertEquals(0.toShort(), output.first())
        assertEquals(477.toShort(), output.last())
    }

    @Test
    fun `pcm converter mixes stereo without changing sample count`() {
        val output = Pcm16AudioConverter.toMono16k(
            shortArrayOf(100, 200, 300, 500, -100, -300),
            sampleRate = 16_000,
            channels = 2
        )
        assertArrayEquals(shortArrayOf(150, 400, -200), output)
    }

    @Test
    fun `pcm bytes are little endian`() {
        assertArrayEquals(
            byteArrayOf(0x34, 0x12, 0xFF.toByte(), 0x7F),
            Pcm16AudioConverter.toLittleEndianBytes(shortArrayOf(0x1234, Short.MAX_VALUE))
        )
    }
}
