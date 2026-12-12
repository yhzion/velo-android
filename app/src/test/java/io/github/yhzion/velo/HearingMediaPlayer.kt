package io.github.yhzion.velo

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import java.io.IOException

/**
 * Android's media player as a JVM test has it: no sound is made, and each player is written down with what it was
 * asked to play and whether it was started and released, so that a test can say which sounds a stop ended (#921).
 * A player asked to prepare is prepared at once, and its listener starts it as the app's does.
 */
@Implements(MediaPlayer::class)
class HearingMediaPlayer {
    @field:RealObject lateinit var real: MediaPlayer

    /** What it was asked to play, at what gain, and how often it was started and released. */
    var source: Uri? = null
    var gain = Float.NaN
    var started = 0
    var released = 0
    private var prepared: MediaPlayer.OnPreparedListener? = null

    @Implementation fun __constructor__() { players += this }
    @Implementation fun setAudioAttributes(attributes: AudioAttributes) {}
    @Implementation fun setDataSource(context: Context, uri: Uri) {
        // A source in [unopenable] throws as it is given, as one whose file is gone does on Android.
        if (uri in unopenable) throw IOException("cannot open $uri")
        source = uri
    }
    @Implementation fun setVolume(left: Float, right: Float) { gain = left }
    @Implementation fun setOnPreparedListener(listener: MediaPlayer.OnPreparedListener) { prepared = listener }
    @Implementation fun setOnCompletionListener(listener: MediaPlayer.OnCompletionListener) {}
    @Implementation fun setOnErrorListener(listener: MediaPlayer.OnErrorListener) {}
    @Implementation fun prepareAsync() { prepared?.onPrepared(real) }
    @Implementation fun start() { started++ }
    @Implementation fun release() { released++ }
    @Implementation fun getAudioSessionId(): Int = 0

    companion object {
        /** Every player made since the list was last emptied, oldest first. */
        val players = mutableListOf<HearingMediaPlayer>()

        /** The sources that cannot be opened while they are listed: a player given one throws, and is never started. */
        val unopenable = mutableSetOf<Uri>()

        @JvmStatic @Implementation fun __staticInitializer__() {}
    }
}
