package app.getknit.knit.debug.ptt

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import app.getknit.knit.data.settings.PttPreferenceStore
import app.getknit.knit.data.settings.PttTarget
import app.getknit.knit.data.settings.PttTargetKind
import app.getknit.knit.di.PTT_WIRED
import app.getknit.knit.ptt.PttCue
import app.getknit.knit.ptt.PttCuePlayer
import app.getknit.knit.ptt.PttDeviceRef
import app.getknit.knit.ptt.PttService
import app.getknit.knit.ptt.PttSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

/**
 * `…debug.PTT` (GitHub #71): the hardware PTT button without a button, or with one before its picker exists. Never arms:
 * arming is a foreground start, which a broadcast is not, so a trial arms with [PttArmActivity].
 *
 * `--es op`:
 * - `state` (default): `wired`, `armed`, `link`, `battery`, `capturing`, `lastDisarm`, and the stored `paired`
 *   (profile and the address's last two octets only), `target` and `mode`.
 * - `down`, `up`, `lost`, `linkup`: as if the button had sent it (through [BridgedPttButtonLink]); `injected` says
 *   whether it was queued. The session reads it only while armed.
 * - `pair --es address <mac> [--es profile hm10] [--ei addressType <n>]`: stores the button, as the picker will.
 * - `target --es id <conversation> --es kind DM|GROUP`: pins the conversation a note goes to; `--es id ""` clears it.
 * - `cue --es cue <name>`: plays one [PttCue] as the armed button would, armed or not, and opens no microphone. `ran` is
 *   the player's answer (for START, that the speaker took the whole sound) and `ms` how long the caller was held.
 * - `forget`: clears the whole record.
 */
internal object PttBridge : KoinComponent {
    // The address's last two octets and the conversation id's first characters: enough to tell them apart, no more.
    private const val ADDRESS_TAIL = 5
    private const val ID_HEAD = 8

    // Not the session's own player, which is not in the graph: the same class on the same stream. A press does not cut
    // its cue off, so a trial never plays one just before a press. The player takes one caller at a time.
    private val cues by lazy { PttCuePlayer(get<Context>()) }
    private val cueLock = Mutex()

    suspend fun handle(intent: Intent): JSONObject {
        if (!PTT_WIRED) return JSONObject().put("status", "error").put("error", "PTT button not wired in this build")
        val store = get<PttPreferenceStore>()
        val session = get<PttSession>()
        val op = intent.getStringExtra("op") ?: "state"
        val out = JSONObject().put("status", "ok").put("op", op)
        when (op) {
            "state" -> {
                // Reads only: the reply below is the state.
            }

            "down", "up", "lost", "linkup" -> {
                // Never queued while disarmed: a press queued then would open the microphone at the next arming.
                out.put("injected", session.armed.value && BridgedPttButtonLink.current?.inject(op) == true)
            }

            "cue" -> {
                val name = intent.getStringExtra("cue").orEmpty()
                val cue = PttCue.entries.find { it.name == name } ?: return error("cue needs --es cue ${PttCue.entries.joinToString("|")}")
                val from = SystemClock.elapsedRealtime()
                out.put("ran", cueLock.withLock { withContext(Dispatchers.IO) { cues.play(cue) } })
                out.put("ms", SystemClock.elapsedRealtime() - from)
            }

            "pair" -> {
                val address = intent.getStringExtra("address") ?: return error("pair needs --es address")
                val type = if (intent.hasExtra("addressType")) intent.getIntExtra("addressType", 0) else null
                store.setDevice(PttDeviceRef(address, type, intent.getStringExtra("profile") ?: "hm10"))
            }

            "target" -> {
                val id = intent.getStringExtra("id").orEmpty()
                if (id.isEmpty()) {
                    store.setTarget(null)
                } else {
                    val kind =
                        PttTargetKind.entries.firstOrNull { it.name == intent.getStringExtra("kind") }
                            ?: return error("target needs --es kind DM|GROUP")
                    store.setTarget(PttTarget(id, kind))
                }
            }

            "forget" -> {
                store.clear()
            }

            else -> {
                return error("unknown op $op")
            }
        }
        val device = store.device.first()
        return out
            .put("wired", true)
            .put("armed", session.armed.value)
            .put("link", session.linkState.value.name)
            .put("battery", session.battery.value ?: JSONObject.NULL)
            .put("capturing", session.capturing)
            .put("lastDisarm", session.lastDisarm.value?.name ?: JSONObject.NULL)
            .put(
                "paired",
                device?.let { JSONObject().put("profile", it.profile).put("tail", it.address.takeLast(ADDRESS_TAIL)) } ?: JSONObject.NULL,
            ).put("target", store.target.first()?.let { "${it.kind}:${it.id.take(ID_HEAD)}" } ?: JSONObject.NULL)
            .put("mode", store.mode.first().name)
    }

    private fun error(message: String) = JSONObject().put("status", "error").put("error", message)
}

/**
 * Debug builds only: arms or disarms the PTT button from an activity, which is a foreground start, the way Knit's
 * settings screen will. Guarded by DUMP, so only adb's shell uid can launch it.
 *
 *   adb shell am start -n app.getknit.knit/.debug.ptt.PttArmActivity [--ez disarm true]
 */
class PttArmActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getBooleanExtra("disarm", false)) {
            PttService.disarm(this)
            Log.i("PttBridge", "disarm asked")
        } else {
            PttService.arm(this)
            Log.i("PttBridge", "arm asked (activity in foreground)")
        }
        finish()
    }
}
