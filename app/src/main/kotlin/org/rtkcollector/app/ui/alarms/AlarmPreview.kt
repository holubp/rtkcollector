package org.rtkcollector.app.ui.alarms

import org.rtkcollector.app.alarms.AlarmCategory
import org.rtkcollector.app.alarms.AlarmSoundChoice

sealed interface AlarmPreview {
    data class Sound(val category: AlarmCategory, val sound: AlarmSoundChoice) : AlarmPreview {
        override fun toString() = "Alarm sound preview"
    }
    data class Phrase(val text: String, val voiceId: String?, val rate: Float) : AlarmPreview {
        override fun toString() = "Offline alarm phrase preview"
    }
}
