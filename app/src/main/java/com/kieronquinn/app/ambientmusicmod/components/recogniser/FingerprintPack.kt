package com.kieronquinn.app.ambientmusicmod.components.recogniser

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 *  The fingerprints of a song, one for every [HOP_MILLIS], each [SIZE] signed bytes. The song
 *  can't be recreated from them.
 */
class FingerprintedTrack(
    val title: String,
    val artist: String,
    val licence: String,
    val fingerprints: ByteBuffer
) {

    companion object {
        const val SIZE = 128
        const val HOP_MILLIS = 500L
    }

    val count = fingerprints.remaining() / SIZE
    val durationMillis = (count + 1) * HOP_MILLIS

}

/**
 *  File format for [FingerprintedTrack]s: a header, followed by each track's title, artist, licence,
 *  fingerprint count and fingerprints.
 */
object FingerprintPack {

    private const val MAGIC = 0x414D4650 //AMFP
    private const val VERSION = 1

    fun write(file: File, title: String, artist: String, fingerprints: ByteArray) {
        //Written elsewhere first so a cancelled write can't leave half a file
        val temp = File(file.parentFile, "${file.name}.tmp")
        DataOutputStream(temp.outputStream().buffered()).use {
            it.writeInt(MAGIC)
            it.writeInt(VERSION)
            it.writeInt(1)
            it.writeUTF(title.take(1000))
            it.writeUTF(artist.take(1000))
            it.writeUTF("")
            it.writeInt(fingerprints.size / FingerprintedTrack.SIZE)
            it.write(fingerprints)
        }
        if(!temp.renameTo(file)) temp.delete()
    }

    fun read(stream: InputStream): List<FingerprintedTrack> {
        return DataInputStream(stream.buffered()).use { input ->
            check(input.readInt() == MAGIC && input.readInt() == VERSION) { "Invalid pack" }
            List(input.readInt()) {
                val title = input.readUTF()
                val artist = input.readUTF()
                val licence = input.readUTF()
                val fingerprints = ByteArray(input.readInt() * FingerprintedTrack.SIZE)
                input.readFully(fingerprints)
                FingerprintedTrack(title, artist, licence, ByteBuffer.wrap(fingerprints))
            }
        }
    }

    /**
     *  Reads a file created by [write], leaving the fingerprints on disk until they're needed
     */
    fun map(file: File): FingerprintedTrack {
        return RandomAccessFile(file, "r").use {
            check(it.readInt() == MAGIC && it.readInt() == VERSION && it.readInt() == 1) {
                "Invalid track"
            }
            val title = it.readUTF()
            val artist = it.readUTF()
            val licence = it.readUTF()
            val size = it.readInt() * FingerprintedTrack.SIZE.toLong()
            check(size in 1..(it.length() - it.filePointer)) { "Incomplete track" }
            val buffer = it.channel.map(FileChannel.MapMode.READ_ONLY, it.filePointer, size)
            FingerprintedTrack(title, artist, licence, buffer)
        }
    }

}
