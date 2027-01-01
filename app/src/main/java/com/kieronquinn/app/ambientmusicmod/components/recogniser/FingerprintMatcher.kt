package com.kieronquinn.app.ambientmusicmod.components.recogniser

import com.kieronquinn.app.ambientmusicmod.components.recogniser.FingerprintedTrack.Companion.SIZE

/**
 *  Finds the song, and the position in it, where consecutive fingerprints are the most similar to
 *  those of a recording.
 */
object FingerprintMatcher {

    /**
     *  Average similarity needed for a match, from -1 to 1. With 70 songs and simulated room echo
     *  and noise, 97% of recordings scored above this and none matched another artist.
     */
    const val MIN_SCORE = 0.6f

    /**
     *  How many of a track's fingerprints the recording moves on by for each of its own
     */
    const val STEP = 2

    private const val SCALE = 127f * 127f

    data class Match(
        val track: FingerprintedTrack,
        val positionMillis: Long,
        val score: Float
    )

    /**
     *  @param recording fingerprints with [STEP] * [FingerprintedTrack.HOP_MILLIS] between them
     */
    fun findBest(recording: ByteArray, tracks: List<FingerprintedTrack>): Match? {
        val length = recording.size / SIZE
        if(length == 0) return null
        var best: Match? = null
        var buffer = ByteArray(0)
        var totals = IntArray(0)
        for(track in tracks) {
            val positions = track.count - (length - 1) * STEP
            if(positions <= 0) continue
            val size = track.count * SIZE
            if(buffer.size < size) buffer = ByteArray(size)
            if(totals.size < positions) totals = IntArray(positions)
            track.fingerprints.duplicate().get(buffer, 0, size)
            totals.fill(0, 0, positions)
            for(segment in 0 until length) {
                val recordingStart = segment * SIZE
                for(position in 0 until positions) {
                    val trackStart = (position + segment * STEP) * SIZE
                    var sum = 0
                    for(i in 0 until SIZE) {
                        sum += recording[recordingStart + i] * buffer[trackStart + i]
                    }
                    totals[position] += sum
                }
            }
            for(position in 0 until positions) {
                val score = totals[position] / (SCALE * length)
                if(score > (best?.score ?: -1f)) {
                    best = Match(track, position * FingerprintedTrack.HOP_MILLIS, score)
                }
            }
        }
        return best
    }

}
