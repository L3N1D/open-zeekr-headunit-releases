package com.lenid.zoh.dongle

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class Cpc200ProtocolTest {
    @Test
    fun commandHeaderContainsLittleEndianLengthTypeAndComplement() {
        assertArrayEquals(
            wireBytes("aa 55 aa 55 04 03 02 01 08 00 00 00 f7 ff ff ff"),
            DongleProtocol.header(DongleProtocol.COMMAND, 0x01020304),
        )
    }

    @Test
    fun openPayloadKeepsVideoGeometryAndDongleDefaults() {
        assertArrayEquals(
            wireBytes("80 07 00 00 38 04 00 00 3c 00 00 00 05 00 00 00 00 c0 00 00 02 00 00 00 02 00 00 00"),
            DongleProtocol.open(1920, 1080, 60),
        )
    }

    @Test
    fun microphonePayloadSendsOnlyTheRecordedBytes() {
        assertArrayEquals(
            wireBytes("05 00 00 00 00 00 00 00 03 00 00 00 10 20"),
            DongleProtocol.micAudio(byteArrayOf(0x10, 0x20, 0x30), 2),
        )
    }

    private fun wireBytes(hex: String): ByteArray =
        hex.split(' ').map { it.toInt(16).toByte() }.toByteArray()
}
