package de.kleinabersmart.earloft.core.playback

import android.content.Context
import android.content.Intent

/**
 * The app on this device fixes what a hint in the car asks for (Android Automotive, concept 18.3): the hint ([PhoneActionPresenter])
 * opens [intent] and says "in the settings" instead of "on your phone". Bound only by the car app; without a binding the hint opens
 * the phone app via its launch intent (Android Auto).
 */
interface CarHintTarget {
    /** The activity for settings and sign-in. */
    fun intent(context: Context): Intent
}
