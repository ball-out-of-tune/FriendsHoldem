package com.friendholdem.lan.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.friendholdem.lan.R

/** Small, low-latency table cue player. Call [release] when its screen leaves composition. */
class TableSoundPlayer(context: Context) {
    private val soundPool = SoundPool.Builder()
        .setMaxStreams(3)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build(),
        )
        .build()
    private val loadedSoundIds = mutableSetOf<Int>()
    private var checkSoundId = 0
    private var actionSoundId = 0
    private var dealSoundId = 0
    private var chipsSoundId = 0
    private var winSoundId = 0
    private var released = false

    init {
        soundPool.setOnLoadCompleteListener { _, soundId, status ->
            if (status == 0) synchronized(loadedSoundIds) { loadedSoundIds += soundId }
        }
        val app = context.applicationContext
        checkSoundId = soundPool.load(app, R.raw.table_check_knock, 1)
        actionSoundId = soundPool.load(app, R.raw.table_action, 1)
        dealSoundId = soundPool.load(app, R.raw.table_deal, 1)
        chipsSoundId = soundPool.load(app, R.raw.table_chips, 1)
        winSoundId = soundPool.load(app, R.raw.table_win, 1)
    }

    fun playCheck() = play(checkSoundId, 0.72f)
    fun playAction() = play(actionSoundId, 0.50f)
    fun playDeal() = play(dealSoundId, 0.54f)
    fun playChips() = play(chipsSoundId, 0.56f)
    fun playWin() = play(winSoundId, 0.58f)

    private fun play(soundId: Int, volume: Float) {
        val loaded = synchronized(loadedSoundIds) { soundId in loadedSoundIds }
        if (!released && loaded) soundPool.play(soundId, volume, volume, 1, 0, 1f)
    }

    fun release() {
        if (released) return
        released = true
        soundPool.release()
    }
}
