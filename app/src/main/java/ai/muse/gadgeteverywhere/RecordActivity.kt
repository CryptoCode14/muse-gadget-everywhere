package ai.muse.gadgeteverywhere

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import java.io.File

/**
 * Screen recording via MediaProjection (Phase 10). Android requires a
 * visible consent prompt per session — a command can open this screen,
 * never record silently. DRM/HDMI content records black; that is the
 * platform, reported honestly in the command result.
 */
@android.annotation.SuppressLint("MissingPermission")
class RecordActivity : Activity() {
    companion object {
        @Volatile var recording: Boolean = false; private set
        @Volatile var lastFile: String? = null; private set
        private var projection: MediaProjection? = null
        private var virtualDisplay: VirtualDisplay? = null
        private var recorder: MediaRecorder? = null

        fun start(context: Context) {
            context.startActivity(Intent(context, RecordActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        @Synchronized
        fun stop() {
            try { recorder?.stop() } catch (_: Exception) {}
            try { recorder?.release() } catch (_: Exception) {}
            recorder = null
            try { virtualDisplay?.release() } catch (_: Exception) {}
            virtualDisplay = null
            try { projection?.stop() } catch (_: Exception) {}
            projection = null
            recording = false
        }

        @Synchronized
        fun begin(context: Context, data: Intent): Boolean {
            stop()
            val manager = context.getSystemService(MEDIA_PROJECTION_SERVICE)
                as MediaProjectionManager
            val proj = manager.getMediaProjection(Activity.RESULT_OK, data) ?: return false
            projection = proj
            val metrics = context.resources.displayMetrics
            val width = metrics.widthPixels; val height = metrics.heightPixels
            val file = File(context.getExternalFilesDir(null),
                "recordings/muse-${System.currentTimeMillis()}.mp4")
            file.parentFile?.mkdirs()
            @Suppress("DEPRECATION")
            val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context)
                      else MediaRecorder()
            rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            rec.setVideoSize(width, height)
            rec.setVideoFrameRate(30)
            rec.setVideoEncodingBitRate(6_000_000)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            virtualDisplay = proj.createVirtualDisplay(
                "muse-record", width, height, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                rec.surface, null, null)
            rec.start()
            recorder = rec
            lastFile = file.absolutePath
            recording = true
            return true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val manager = getSystemService(MEDIA_PROJECTION_SERVICE)
            as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(manager.createScreenCaptureIntent(), 51)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 51 && resultCode == RESULT_OK && data != null) {
            begin(this, data)
        }
        finish()
    }
}
