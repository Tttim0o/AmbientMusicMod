package com.kieronquinn.app.ambientmusicmod.model.history

import com.google.gson.annotations.SerializedName

/**
 *  A song found by this app's own recogniser, which Pixel Ambient Music doesn't know about.
 */
data class LocalHistoryEntry(
    @SerializedName("timestamp")
    val timestamp: Long,
    @SerializedName("title")
    val title: String,
    @SerializedName("artist")
    val artist: String
)
