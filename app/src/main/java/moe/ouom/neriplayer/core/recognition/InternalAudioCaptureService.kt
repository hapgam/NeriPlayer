package moe.ouom.neriplayer.core.recognition

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import moe.ouom.neriplayer.common.logging.NPLogger
import java.util.concurrent.atomic.AtomicBoolean
import moe.ouom.neriplayer.common.R as CoreCommonR

private const val LOG_TAG = "NERI-InternalCapture"

/** 内录识曲的结果：服务写入、ViewModel 等待。 */
sealed interface InternalAudioCaptureResult {
    class Success(val pcm: FloatArray, val sampleRate: Int) : InternalAudioCaptureResult
    class Failure(val reason: String?) : InternalAudioCaptureResult
}

/** 进程内单次内录会话的握手点：ViewModel begin()，服务 finish()。 */
object InternalAudioCaptureCoordinator {
    private val lock = Any()
    private var nextSessionId = 0L
    private var pending: Pair<Long, CompletableDeferred<InternalAudioCaptureResult>>? = null

    /** 返回本次会话的 id 与结果通道；只有携带同一 id 的 finish 才会被采纳，避免取消后重试串台。 */
    fun begin(): Pair<Long, CompletableDeferred<InternalAudioCaptureResult>> = synchronized(lock) {
        pending?.second?.complete(InternalAudioCaptureResult.Failure("新的识曲请求已开始"))
        val id = ++nextSessionId
        val deferred = CompletableDeferred<InternalAudioCaptureResult>()
        pending = id to deferred
        id to deferred
    }

    fun finish(sessionId: Long, result: InternalAudioCaptureResult) {
        val deferred = synchronized(lock) {
            val current = pending
            if (current != null && current.first == sessionId) {
                pending = null
                current.second
            } else {
                null
            }
        }
        deferred?.complete(result)
    }
}

/**
 * 系统内录识曲：MediaProjection 授权 + AudioPlaybackCapture 采集本机媒体音频。
 * 捕获发生在音频输出路由之前，所以声音走耳机/蓝牙时同样能采到。
 *
 * 每次识曲都要新的授权（Android 14+ 尤其如此），服务只负责单次采集。
 */
class InternalAudioCaptureService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var projection: MediaProjection? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        val durationSeconds = intent?.getIntExtra(EXTRA_DURATION_SECONDS, DEFAULT_DURATION_SECONDS) ?: DEFAULT_DURATION_SECONDS
        val sessionId = intent?.getLongExtra(EXTRA_SESSION_ID, -1L) ?: -1L

        val foregroundStarted = try {
            startCaptureForeground()
            true
        } catch (t: Throwable) {
            NPLogger.e(LOG_TAG, "startForeground failed", t)
            InternalAudioCaptureCoordinator.finish(sessionId, InternalAudioCaptureResult.Failure(t.message ?: "无法启动内录服务"))
            stopSelf()
            false
        }
        if (!foregroundStarted) return START_NOT_STICKY

        if (resultData == null) {
            InternalAudioCaptureCoordinator.finish(sessionId, InternalAudioCaptureResult.Failure("没有拿到系统内录授权"))
            stopCaptureForeground()
            stopSelf()
            return START_NOT_STICKY
        }

        scope.launch {
            runCapture(sessionId, resultCode, resultData, durationSeconds)
        }
        return START_NOT_STICKY
    }

    private fun startCaptureForeground() {
        ensureChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopCaptureForeground() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private suspend fun runCapture(sessionId: Long, resultCode: Int, resultData: Intent, durationSeconds: Int) {
        var record: AudioRecord? = null
        try {
            if (Build.VERSION.SDK_INT < 29) throw IllegalStateException("内录需要 Android 10 及以上")
            val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mediaProjection = manager.getMediaProjection(resultCode, resultData)
                ?: throw IllegalStateException("系统未授予内录权限")
            projection = mediaProjection
            val stopped = AtomicBoolean(false)
            mediaProjection.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopped.set(true)
                }
            }, Handler(Looper.getMainLooper()))

            val sampleRate = CAPTURE_SAMPLE_RATE
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val minBuffer = AudioRecord.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuffer * 4, sampleRate * 2))
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("内录初始化失败（设备不支持或权限被拒）")
            }
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("内录没有成功启动")
            }

            val totalSamples = durationSeconds * sampleRate
            val pcm = FloatArray(totalSamples)
            val buffer = ShortArray(sampleRate / 10)
            var received = 0
            var nonSilent = 0L
            while (received < totalSamples && !stopped.get()) {
                val want = minOf(buffer.size, totalSamples - received)
                val read = record.read(buffer, 0, want, AudioRecord.READ_BLOCKING)
                if (read > 0) {
                    for (i in 0 until read) {
                        val value = buffer[i] / 32768f
                        pcm[received + i] = value
                        if (value != 0f) nonSilent++
                    }
                    received += read
                } else if (read < 0) {
                    throw IllegalStateException("内录读取失败（$read）")
                }
            }
            if (received < sampleRate) throw IllegalStateException("内录没有采到音频")
            if (nonSilent == 0L) {
                throw IllegalStateException("没采到声音：对方 App 可能禁止内录，或当前没有在播放的媒体音频")
            }

            InternalAudioCaptureCoordinator.finish(
                sessionId,
                InternalAudioCaptureResult.Success(pcm.copyOf(received), sampleRate),
            )
        } catch (t: Throwable) {
            NPLogger.e(LOG_TAG, "internal capture failed", t)
            InternalAudioCaptureCoordinator.finish(sessionId, InternalAudioCaptureResult.Failure(t.message ?: "内录失败"))
        } finally {
            runCatching { record?.stop() }
            runCatching { record?.release() }
            runCatching { projection?.stop() }
            projection = null
            stopCaptureForeground()
            stopSelf()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "听歌识曲（内录）", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(): Notification {
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(CoreCommonR.drawable.ic_notification_small)
            .setContentTitle("正在内录识曲")
            .setContentText("正在聆听本机播放的音频…")
            .setOngoing(true)
            .build()
    }

    companion object {
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val EXTRA_DURATION_SECONDS = "extra_duration_seconds"
        const val EXTRA_SESSION_ID = "extra_session_id"
        const val DEFAULT_DURATION_SECONDS = 5
        private const val CHANNEL_ID = "neri_internal_audio_capture"
        private const val NOTIFICATION_ID = 0x4E52
        private const val CAPTURE_SAMPLE_RATE = 48000
    }
}
