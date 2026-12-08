package be.bendardenne.jellyfin.aaos

object SharkMarmaladeConstants {
    const val LOG_MARKER = "SharkMarmalade"
    const val USER_AGENT = "SharkMarmalade/${BuildConfig.VERSION_NAME}"

    const val PREF_BITRATE = "bitrate"
    // See arrays.xml
    const val DIRECT_STREAM = "Direct stream"

    const val PREF_TRANSCODE = "transcode"
    // See arrays.xml
    const val TRANSCODE_AAC = "AAC"
    const val TRANSCODE_OPUS = "Opus"

    const val PREF_ALBUM_BEHAVIOUR = "album_behaviour"

    const val EXPAND = "Expand"
    const val PLAY = "Play"
}
