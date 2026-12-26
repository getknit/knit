package app.getknit.knit.ptt

import android.app.Activity
import android.content.Intent
import android.content.IntentSender

/*
 * The seam for choosing the hardware push-to-talk button (GitHub #71): Android's own list of nearby devices
 * (`CompanionDeviceManager`), which the system scans for and draws, so Knit asks for no permission and sees only what the
 * user picks. The Bluetooth plane implements it (mesh/bluetooth/ptt/); the settings screen launches the list.
 */

/** What asking Android for its device list came to. */
sealed interface PttChooserStart {
    /** The list is ready for the screen to launch. Its result goes to [PttButtonChooser.chosen]. */
    class Ready(
        val list: IntentSender,
    ) : PttChooserStart

    data object BluetoothOff : PttChooserStart

    /** The phone's Location switch is off, and the system's scan hears nothing without it. */
    data object LocationOff : PttChooserStart

    /** No button was heard in time. Android 10 and 11 say nothing themselves: their list opens only on the first device. */
    data object NothingFound : PttChooserStart

    /** The screen that asked went away (a rotation), and Android 10 to 12 end the search with it. */
    data object Cancelled : PttChooserStart

    /** Android refused to look, or this phone can't. */
    data object Failed : PttChooserStart
}

/** What the user did with the list. */
sealed interface PttChosen {
    data class Button(
        val device: PttDeviceRef,
    ) : PttChosen

    /** The list ran out of time with nothing in it. */
    data object NothingFound : PttChosen

    /** Closed or declined. */
    data object Cancelled : PttChosen

    /** Something was picked, and what came back names no device this phone can dial. */
    data object Failed : PttChosen
}

interface PttButtonChooser {
    /** Whether this phone has Android's device list at all. */
    val supported: Boolean

    /**
     * Asks for the list, waiting until it can be launched or something says it can't. Bounded, and safe to cancel: an
     * answer that comes later is dropped. One at a time. [from] is the screen that will launch it: Android 10 to 12 take
     * the request from an activity only, and drop it when that activity is destroyed.
     */
    suspend fun open(from: Activity): PttChooserStart

    /** Reads the launched list's result. Holds no state, so it works in a process the list outlived. */
    fun chosen(
        resultCode: Int,
        data: Intent?,
    ): PttChosen

    /**
     * Gives back Android's record of every button but [keep] (null: all of them), after the store was written. Never throws.
     * The record is only what the list leaves behind: the stored button decides what Knit listens to.
     */
    suspend fun release(keep: PttDeviceRef?)
}
