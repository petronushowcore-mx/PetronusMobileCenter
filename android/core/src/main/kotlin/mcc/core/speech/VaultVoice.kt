package mcc.core.speech

import mcc.core.mcc.RecordMode

/** Dictation in the vault requires on-device recognition. Explain any refusal and keep typed input available. */
object VaultVoice {
    /** SpeechRecognizer.createOnDeviceSpeechRecognizer exists from Android 12 (API 31); below it only the cloud one */
    const val MIN_SDK = 31

    /** the mode a vault dictation is routed by (RecordRouter): always the idea, whatever the home screen's mode */
    val SNAPSHOT = RecordMode.IDEA

    sealed class Decision {
        data object Start : Decision()
        /** [canDownload] indicates Android offers an English speech pack. */
        data class Refuse(val reason: String, val canDownload: Boolean = false) : Decision()
    }

    private const val TEXT_INSTEAD = " The vault never uses cloud recognition. You can type your idea instead."

    fun decide(sdk: Int, info: RecognizerInfo?): Decision = when {
        sdk < MIN_SDK -> Decision.Refuse("On-device recognition requires Android 12 or later.$TEXT_INSTEAD")
        info == null -> Decision.Refuse("On-device recognition did not respond to the check.$TEXT_INSTEAD")
        !info.onDevice -> Decision.Refuse("No offline recogniser is available on this phone.$TEXT_INSTEAD")
        info.ruPack == RuPack.INSTALLED || info.ruPack == RuPack.UNKNOWN -> Decision.Start
        info.ruPack == RuPack.AVAILABLE -> Decision.Refuse("Download the English language pack on this phone.$TEXT_INSTEAD", canDownload = true)
        info.ruPack == RuPack.DOWNLOADING -> Decision.Refuse("The English language pack is still downloading.$TEXT_INSTEAD")
        else -> Decision.Refuse("On-device recognition does not support English.$TEXT_INSTEAD")
    }
}
