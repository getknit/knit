package app.getknit.knit.debug.ptt

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.VibrationEffect
import android.os.VibratorManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.getknit.knit.R
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID
import kotlin.math.abs
import kotlin.math.sqrt

/*
 * GitHub #71 Phase 1 spike, debug builds only: can a press on a BLE PTT puck open the microphone while Knit is in the
 * background, from a microphone|connectedDevice foreground service started while Knit was on screen? Throwaway: the
 * real button client is mesh/bluetooth/ptt/ over BoardGatt and the real service is ptt/PttService, per the plan.
 *
 * Drive it from adb (shell holds DUMP, which guards the activity):
 *   adb shell am start -n app.getknit.knit/.debug.ptt.PttProbeActivity --es address F4:84:4C:41:19:D9
 *   adb shell am start -n app.getknit.knit/.debug.ptt.PttProbeActivity --ez stop true
 *   adb logcat -s PttProbe
 *
 * The oracle is the audio level, not whether AudioRecord started: Android hands an app that lost while-in-use access
 * a recorder that reads zeros rather than an error. Each take logs its peak, RMS and the share of all-zero frames, and
 * is kept as a WAV under files/ptt-probe/ to listen to.
 */

private const val TAG = "PttProbe"
private val SERVICE: UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
private val BUTTON: UUID = UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb")
private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
private const val CHANNEL = "ptt_probe"
private const val NOTIFICATION_ID = 7101
private const val RATE = 16_000
private const val CAP_MS = 30_000L

/** Starts or stops [PttProbeService]. An activity, so the start is a foreground start: Knit is on screen for it. */
class PttProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val service = Intent(this, PttProbeService::class.java)
        if (intent.getBooleanExtra("stop", false)) {
            stopService(service)
            Log.i(TAG, "stop asked")
        } else {
            service.putExtra("address", intent.getStringExtra("address"))
            service.putExtra("cue", intent.getStringExtra("cue"))
            startForegroundService(service)
            Log.i(TAG, "start asked (activity in foreground)")
        }
        finish()
    }
}

@SuppressLint("MissingPermission")
class PttProbeService : Service() {
    private val thread = HandlerThread("ptt-probe").apply { start() }
    private val handler = Handler(thread.looper)
    private var gatt: BluetoothGatt? = null
    private var take: Take? = null
    private var address: String? = null
    private var stopped = false
    private var cue = "alarm"

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "PTT probe", NotificationManager.IMPORTANCE_LOW))
        val notification =
            NotificationCompat
                .Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_mesh)
                .setContentTitle("PTT probe armed")
                .setOngoing(true)
                .build()
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
            Log.i(TAG, "foreground ok type=mic|connectedDevice")
        } catch (e: RuntimeException) {
            Log.w(TAG, "foreground refused: ${e.javaClass.simpleName} ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        intent?.getStringExtra("cue")?.let { cue = it }
        Log.i(TAG, "cue stream=$cue")
        val asked = intent?.getStringExtra("address")
        if (asked != null && asked != address) {
            address = asked
            handler.post { dial(autoConnect = false) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopped = true
        handler.post {
            take?.let { finish(it, "service destroyed") }
            take = null
            gatt?.close()
            gatt = null
            thread.quitSafely()
        }
        Log.i(TAG, "service destroyed")
        super.onDestroy()
    }

    @Suppress("DEPRECATION") // the spike dials as BoardGatt does; the four-argument overload is the one measured
    private fun dial(autoConnect: Boolean) {
        if (stopped) return
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return
        val device = adapter.getRemoteDevice(address ?: return)
        gatt?.close()
        Log.i(TAG, "dial autoConnect=$autoConnect")
        gatt = device.connectGatt(this, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
    }

    // Callbacks arrive on a binder thread: copy the value and hand it to the probe's one thread, in order.
    private val callback =
        object : BluetoothGattCallback() {
            override fun onConnectionStateChange(
                g: BluetoothGatt,
                status: Int,
                newState: Int,
            ) {
                handler.post {
                    Log.i(TAG, "link state=$newState status=$status")
                    if (newState == BluetoothProfile.STATE_CONNECTED) {
                        g.discoverServices()
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                        take?.let { finish(it, "link lost") }
                        take = null
                        dial(autoConnect = true)
                    }
                }
            }

            override fun onServicesDiscovered(
                g: BluetoothGatt,
                status: Int,
            ) {
                handler.post {
                    val ch = g.getService(SERVICE)?.getCharacteristic(BUTTON)
                    if (ch == null) {
                        Log.w(TAG, "no FFE1 (status=$status)")
                        return@post
                    }
                    g.setCharacteristicNotification(ch, true)
                    val cccd = ch.getDescriptor(CCCD)
                    val r = g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    Log.i(TAG, "subscribe write=$r")
                }
            }

            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
            ) {
                val copy = value.copyOf()
                val at = SystemClock.elapsedRealtime()
                handler.post { onButton(copy, at) }
            }
        }

    private fun onButton(
        value: ByteArray,
        at: Long,
    ) {
        val hex = value.joinToString(" ") { "%02x".format(it) }
        when {
            value.contentEquals(byteArrayOf(1, 0)) -> {
                Log.i(TAG, "down [$hex] lag=${SystemClock.elapsedRealtime() - at}ms")
                if (take == null) {
                    playCue()
                    take = begin()
                }
            }
            value.contentEquals(byteArrayOf(0, 0)) -> {
                Log.i(TAG, "up [$hex]")
                take?.let { finish(it, "released") }
                take = null
            }
            else -> Log.i(TAG, "other [$hex]")
        }
    }

    // The start cue: a vibration plus a short beep on the chosen stream, played before the mic opens so it isn't
    // recorded. Logs the stream's volume, so a muted or zero-volume stream shows in the log, not only to the ear.
    private fun playCue() {
        val stream =
            when (cue) {
                "notification" -> AudioManager.STREAM_NOTIFICATION
                "voice" -> AudioManager.STREAM_VOICE_CALL
                "music" -> AudioManager.STREAM_MUSIC
                else -> AudioManager.STREAM_ALARM
            }
        val audio = getSystemService(AudioManager::class.java)
        val vibrated =
            runCatching {
                getSystemService(VibratorManager::class.java)
                    .defaultVibrator
                    .vibrate(VibrationEffect.createOneShot(80, VibrationEffect.DEFAULT_AMPLITUDE))
            }.isSuccess
        val tone = runCatching { ToneGenerator(stream, 90) }.getOrNull()
        val started = tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 150) ?: false
        Log.i(
            TAG,
            "cue stream=$cue vol=${audio.getStreamVolume(stream)}/${audio.getStreamMaxVolume(stream)} " +
                "muted=${audio.isStreamMute(stream)} ringer=${audio.ringerMode} tone=$started vibrate=$vibrated",
        )
        SystemClock.sleep(200)
        tone?.release()
    }

    private fun begin(): Take? {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "no RECORD_AUDIO")
            return null
        }
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record =
            try {
                AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, min * 4)
            } catch (e: RuntimeException) {
                Log.w(TAG, "AudioRecord refused: ${e.message}")
                return null
            }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            Log.w(TAG, "AudioRecord not initialized")
            record.release()
            return null
        }
        record.startRecording()
        Log.i(TAG, "recording state=${record.recordingState} (3=recording)")
        val dir = File(filesDir, "ptt-probe").apply { mkdirs() }
        val t = Take(record, File(dir, "take-${System.currentTimeMillis()}.wav"), SystemClock.elapsedRealtime())
        t.reader =
            Thread {
                val buf = ShortArray(RATE / 10)
                RandomAccessFile(t.file, "rw").use { out ->
                    out.write(ByteArray(44))
                    while (!t.done) {
                        val n = record.read(buf, 0, buf.size)
                        if (n <= 0) continue
                        t.add(buf, n)
                        val bytes = ByteArray(n * 2)
                        for (i in 0 until n) {
                            bytes[2 * i] = (buf[i].toInt() and 0xff).toByte()
                            bytes[2 * i + 1] = (buf[i].toInt() shr 8).toByte()
                        }
                        out.write(bytes)
                        if (SystemClock.elapsedRealtime() - t.startedAt > CAP_MS) {
                            handler.post { if (take === t) { finish(t, "cap"); take = null } }
                            break
                        }
                    }
                    writeWavHeader(out, t.samples)
                }
            }.apply { start() }
        return t
    }

    private fun finish(
        t: Take,
        why: String,
    ) {
        t.done = true
        t.reader?.join(1_000)
        try {
            t.record.stop()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "stop: ${e.message}")
        }
        t.record.release()
        val ms = SystemClock.elapsedRealtime() - t.startedAt
        val rms = if (t.samples == 0L) 0.0 else sqrt(t.sumSquares / t.samples)
        val zeroShare = if (t.frames == 0) 0.0 else t.zeroFrames.toDouble() / t.frames
        Log.i(
            TAG,
            "take end=$why ms=$ms samples=${t.samples} peak=${t.peak} rms=${"%.1f".format(rms)} " +
                "zeroFrames=${t.zeroFrames}/${t.frames} (${"%.0f".format(zeroShare * 100)}%) file=${t.file.name}",
        )
    }

    private class Take(
        val record: AudioRecord,
        val file: File,
        val startedAt: Long,
    ) {
        @Volatile var done = false
        var reader: Thread? = null
        var samples = 0L
        var sumSquares = 0.0
        var peak = 0
        var frames = 0
        var zeroFrames = 0

        fun add(
            buf: ShortArray,
            n: Int,
        ) {
            var allZero = true
            for (i in 0 until n) {
                val s = buf[i].toInt()
                if (s != 0) allZero = false
                val a = abs(s)
                if (a > peak) peak = a
                sumSquares += s.toDouble() * s
            }
            samples += n
            frames++
            if (allZero) zeroFrames++
        }
    }
}

private fun writeWavHeader(
    out: RandomAccessFile,
    samples: Long,
) {
    val data = samples * 2
    out.seek(0)
    fun le32(v: Long) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte()))
    fun le16(v: Int) = out.write(byteArrayOf(v.toByte(), (v shr 8).toByte()))
    out.write("RIFF".toByteArray())
    le32(36 + data)
    out.write("WAVEfmt ".toByteArray())
    le32(16)
    le16(1)
    le16(1)
    le32(RATE.toLong())
    le32(RATE * 2L)
    le16(2)
    le16(16)
    out.write("data".toByteArray())
    le32(data)
}

