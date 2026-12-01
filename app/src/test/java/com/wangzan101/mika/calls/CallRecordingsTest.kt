package com.wangzan101.mika.calls

import com.wangzan101.mika.settings.KeyCipher
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CallRecordingsTest {
    @get:Rule val tmp = TemporaryFolder()

    /** 每块异或一下、前面加个标记:验证确实按块加密、解密能还原。 */
    private val cipher = object : KeyCipher {
        override fun encrypt(plain: ByteArray) = byteArrayOf(7) + plain.map { (it.toInt() xor 0x5A).toByte() }
        override fun decrypt(data: ByteArray) = data.drop(1).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
    }

    private fun pcm(file: File, samples: ShortArray) = file.writeBytes(
        ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { samples.forEach { putShort(it) } }.array())

    @Test fun savesStereoWavWithCallerLeftAndResampledAssistantRight() {
        val dir = tmp.newFolder("rec")
        val recordings = CallRecordings(dir, cipher)
        val caller = File(dir, "c.raw").also { pcm(it, ShortArray(4) { (100 * (it + 1)).toShort() }) }
        // 24 kHz 的 6 个样本 = 16 kHz 的 4 帧
        val ai = File(dir, "a.raw").also { pcm(it, shortArrayOf(0, 300, 600, 900, 1200, 1500)) }

        recordings.save("call-1", caller, 16_000, ai, 24_000)
        assertTrue(recordings.exists("call-1"))
        assertFalse(File(dir, "call-1.rec").readBytes().copyOfRange(4, 8).contentEquals("RIFF".toByteArray()))

        val wav = recordings.decryptTo("call-1", File(dir, "out.wav"))!!.readBytes()
        assertArrayEquals("RIFF".toByteArray(), wav.copyOfRange(0, 4))
        val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(2, b.getShort(22).toInt())          // 双声道
        assertEquals(16_000, b.getInt(24))
        assertEquals(4 * 4, b.getInt(40))                 // 4 帧
        val frames = (0 until 4).map { b.getShort(44 + it * 4).toInt() to b.getShort(46 + it * 4).toInt() }
        assertEquals(listOf(100, 200, 300, 400), frames.map { it.first })
        // 右声道按 1.5 倍步长线性插值:0, 450, 900, 1350
        assertEquals(listOf(0, 450, 900, 1350), frames.map { it.second })
    }

    @Test fun deletingAndPruningRemoveRecordings() {
        val dir = tmp.newFolder("rec")
        val recordings = CallRecordings(dir, cipher)
        val raw = File(dir, "c.raw").also { pcm(it, ShortArray(16)) }
        val empty = File(dir, "a.raw").also { it.writeBytes(ByteArray(0)) }
        listOf("a", "b", "c").forEach { recordings.save(it, raw, 16_000, empty, 24_000) }

        recordings.delete("a")
        recordings.prune(setOf("b"))
        assertFalse(recordings.exists("a"))
        assertTrue(recordings.exists("b"))
        assertFalse(recordings.exists("c"))
        assertNull(recordings.decryptTo("c", File(dir, "x.wav")))
    }
}
