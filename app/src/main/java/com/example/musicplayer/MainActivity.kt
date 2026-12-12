package com.example.musicplayer

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.Cursor
import android.media.MediaPlayer
import android.media.audiofx.Visualizer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import kotlin.math.max

class MainActivity : Activity() {

    private lateinit var visualizerView: VisualizerView
    private lateinit var avatar: ImageView
    private lateinit var trackTitle: TextView
    private lateinit var timeText: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPause: Button
    private lateinit var videoView: VideoView
    private lateinit var toggleVideo: Button

    private var player: MediaPlayer? = null
    private var visualizer: Visualizer? = null
    private var audioUri: Uri? = null
    private var videoUri: Uri? = null
    private var videoEnabled = false
    private var prepared = false
    private var userSeeking = false
    private var savedPosition = 0
    private var resumeAfterPrepare = false
    private var avatarX = 0f
    private var avatarY = 0f

    private val prefs by lazy {
        getSharedPreferences("neo_player", MODE_PRIVATE)
    }
    private val handler = Handler(Looper.getMainLooper())

    private val progressTask = object : Runnable {
        override fun run() {
            val media = player
            if (media != null && prepared) {
                try {
                    if (!userSeeking) {
                        val duration = media.duration.coerceAtLeast(1)
                        seekBar.max = duration
                        seekBar.progress = media.currentPosition.coerceIn(0, duration)
                        timeText.text = "${formatTime(media.currentPosition)} / ${formatTime(duration)}"
                    }
                } catch (_: IllegalStateException) {
                }
            }
            handler.postDelayed(this, 400)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        chooseLayout()
        bindViews()
        setupControls()
        restorePreferences()

        val state = savedInstanceState
        val storedAudio = state?.getString("audio_uri")
            ?: prefs.getString("audio_uri", null)
        savedPosition = state?.getInt("position")
            ?: prefs.getInt("position", 0)
        resumeAfterPrepare = state?.getBoolean("was_playing")
            ?: prefs.getBoolean("was_playing", false)

        val storedVideo = state?.getString("video_uri")
            ?: prefs.getString("video_uri", null)
        if (storedVideo != null) videoUri = Uri.parse(storedVideo)

        if (storedAudio != null) {
            audioUri = Uri.parse(storedAudio)
            prepareAudio(audioUri!!, resumeAfterPrepare)
        }

        if (videoEnabled && videoUri != null) startVideo()
        requestAudioPermissionIfNeeded()
        handler.post(progressTask)
    }

    private fun chooseLayout() {
        val landscape = resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE
        setContentView(if (landscape) R.layout.horizontal else R.layout.vertical)
    }

    private fun bindViews() {
        visualizerView = findViewById(R.id.visualizer)
        avatar = findViewById(R.id.avatar)
        trackTitle = findViewById(R.id.trackTitle)
        timeText = findViewById(R.id.timeText)
        seekBar = findViewById(R.id.seekBar)
        playPause = findViewById(R.id.playPause)
        videoView = findViewById(R.id.videoView)
        toggleVideo = findViewById(R.id.toggleVideo)
    }

    private fun setupControls() {
        findViewById<Button>(R.id.chooseMusic).setOnClickListener {
            openPicker("audio/*", REQUEST_AUDIO)
        }
        findViewById<Button>(R.id.chooseVideo).setOnClickListener {
            openPicker("video/*", REQUEST_VIDEO)
        }
        playPause.setOnClickListener {
            val media = player
            if (media == null || !prepared) {
                if (audioUri == null) openPicker("audio/*", REQUEST_AUDIO)
                return@setOnClickListener
            }
            try {
                if (media.isPlaying) {
                    media.pause()
                    playPause.setText(R.string.play)
                } else {
                    media.start()
                    playPause.setText(R.string.pause)
                }
                savePlaybackState()
            } catch (_: IllegalStateException) {
            }
        }
        toggleVideo.setOnClickListener {
            videoEnabled = !videoEnabled
            prefs.edit().putBoolean("video_enabled", videoEnabled).apply()
            updateVideoVisibility()
            if (videoEnabled) startVideo() else {
                try { videoView.stopPlayback() } catch (_: IllegalStateException) { }
            }
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar?) {
                userSeeking = true
            }
            override fun onStopTrackingTouch(bar: SeekBar?) {
                if (prepared) {
                    try {
                        player?.seekTo(bar?.progress ?: 0)
                        savePlaybackState()
                    } catch (_: IllegalStateException) {
                    }
                }
                userSeeking = false
            }
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
        })
        setupAvatarDrag()
        updateVideoVisibility()
    }

    private fun openPicker(type: String, requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            setType(type)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, requestCode)
    }

    @Deprecated("Use Activity Result APIs when migrating to AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
        }
        when (requestCode) {
            REQUEST_AUDIO -> {
                audioUri = uri
                savedPosition = 0
                resumeAfterPrepare = false
                prefs.edit().putString("audio_uri", uri.toString())
                    .putInt("position", 0).putBoolean("was_playing", false).apply()
                prepareAudio(uri, false)
            }
            REQUEST_VIDEO -> {
                videoUri = uri
                prefs.edit().putString("video_uri", uri.toString()).apply()
                if (videoEnabled) startVideo()
            }
        }
    }

    private fun prepareAudio(uri: Uri, autoPlay: Boolean) {
        releaseAudio()
        prepared = false
        trackTitle.text = queryDisplayName(uri)
        timeText.text = "00:00 / 00:00"
        seekBar.progress = 0

        val media = MediaPlayer()
        player = media
        try {
            media.setDataSource(this, uri)
            media.setOnPreparedListener { ready ->
                if (player !== ready) return@setOnPreparedListener
                prepared = true
                seekBar.max = ready.duration.coerceAtLeast(1)
                ready.seekTo(savedPosition.coerceIn(0, ready.duration.coerceAtLeast(0)))
                if (autoPlay) {
                    ready.start()
                    playPause.setText(R.string.pause)
                } else {
                    playPause.setText(R.string.play)
                }
                attachVisualizer()
                savePlaybackState()
            }
            media.setOnCompletionListener { completed ->
                if (player === completed) {
                    playPause.setText(R.string.play)
                    savedPosition = 0
                    try { completed.seekTo(0) } catch (_: IllegalStateException) { }
                    savePlaybackState()
                }
            }
            media.setOnErrorListener { _, what, extra ->
                prepared = false
                playPause.setText(R.string.play)
                Toast.makeText(this, "Audio error: $what/$extra", Toast.LENGTH_LONG).show()
                true
            }
            media.prepareAsync()
        } catch (error: Exception) {
            releaseAudio()
            Toast.makeText(this, "Cannot open audio: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun attachVisualizer() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        val media = player ?: return
        if (!prepared) return
        releaseVisualizer()
        try {
            val effect = Visualizer(media.audioSessionId)
            effect.captureSize = Visualizer.getCaptureSizeRange()[1]
            effect.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) = Unit
                override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                    if (fft != null) visualizerView.onFftData(fft)
                }
            }, Visualizer.getMaxCaptureRate() / 2, false, true)
            effect.enabled = true
            visualizer = effect
        } catch (_: Exception) {
            releaseVisualizer()
        }
    }

    private fun requestAudioPermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_PERMISSION)
        } else {
            attachVisualizer()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSION &&
            grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            attachVisualizer()
        }
    }

    private fun releaseVisualizer() {
        try {
            visualizer?.enabled = false
            visualizer?.release()
        } catch (_: Exception) {
        }
        visualizer = null
    }

    private fun releaseAudio() {
        releaseVisualizer()
        try {
            player?.release()
        } catch (_: Exception) {
        }
        player = null
        prepared = false
        visualizerView.clearVisualizer()
    }

    private fun startVideo() {
        val uri = videoUri ?: return
        if (!videoEnabled) return
        updateVideoVisibility()
        try {
            videoView.setVideoURI(uri)
            videoView.setOnPreparedListener { videoPlayer ->
                videoPlayer.isLooping = true
                if (videoEnabled) videoView.start()
            }
            videoView.setOnErrorListener { _, _, _ ->
                Toast.makeText(this, "Cannot play this video", Toast.LENGTH_SHORT).show()
                true
            }
        } catch (_: Exception) {
            Toast.makeText(this, "Cannot open video", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateVideoVisibility() {
        videoView.visibility = if (videoEnabled) View.VISIBLE else View.GONE
        toggleVideo.setText(if (videoEnabled) R.string.video_on else R.string.video_off)
    }

    private fun restorePreferences() {
        videoEnabled = prefs.getBoolean("video_enabled", false)
        avatarX = prefs.getFloat("avatar_x", -1f)
        avatarY = prefs.getFloat("avatar_y", -1f)
        avatar.post {
            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
                avatarX >= 0f && avatarY >= 0f) {
                val parent = avatar.parent as? View
                if (parent != null) {
                    avatar.x = avatarX.coerceIn(0f, (parent.width - avatar.width).coerceAtLeast(0).toFloat())
                    avatar.y = avatarY.coerceIn(0f, (parent.height - avatar.height).coerceAtLeast(0).toFloat())
                }
            }
        }
        updateVideoVisibility()
    }

    private fun setupAvatarDrag() {
        if (resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return
        var downX = 0f
        var downY = 0f
        var originX = 0f
        var originY = 0f
        avatar.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    originX = view.x
                    originY = view.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val parent = view.parent as? View
                    if (parent != null) {
                        val maxX = (parent.width - view.width).coerceAtLeast(0).toFloat()
                        val maxY = (parent.height - view.height).coerceAtLeast(0).toFloat()
                        view.x = (originX + event.rawX - downX).coerceIn(0f, maxX)
                        view.y = (originY + event.rawY - downY).coerceIn(0f, maxY)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    avatarX = view.x
                    avatarY = view.y
                    prefs.edit().putFloat("avatar_x", avatarX).putFloat("avatar_y", avatarY).apply()
                    true
                }
                else -> false
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: getString(R.string.no_track)
        var cursor: Cursor? = null
        try {
            cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) name = cursor.getString(index) ?: name
            }
        } catch (_: Exception) {
        } finally {
            cursor?.close()
        }
        return name
    }

    private fun formatTime(milliseconds: Int): String {
        val seconds = milliseconds.coerceAtLeast(0) / 1000
        return "%02d:%02d".format(seconds / 60, seconds % 60)
    }

    private fun savePlaybackState() {
        val media = player
        var position = savedPosition
        var playing = resumeAfterPrepare
        if (media != null && prepared) {
            try {
                position = media.currentPosition
                playing = media.isPlaying
            } catch (_: IllegalStateException) {
            }
        }
        savedPosition = position
        resumeAfterPrepare = playing
        prefs.edit().putInt("position", position).putBoolean("was_playing", playing).apply()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        savePlaybackState()
        outState.putString("audio_uri", audioUri?.toString())
        outState.putString("video_uri", videoUri?.toString())
        outState.putInt("position", savedPosition)
        outState.putBoolean("was_playing", resumeAfterPrepare)
        super.onSaveInstanceState(outState)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        savePlaybackState()
        super.onConfigurationChanged(newConfig)
        recreate()
    }

    override fun onPause() {
        savePlaybackState()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(progressTask)
        try { videoView.stopPlayback() } catch (_: Exception) { }
        releaseAudio()
        super.onDestroy()
    }

    companion object {
        private const val REQUEST_AUDIO = 1001
        private const val REQUEST_VIDEO = 1002
        private const val REQUEST_PERMISSION = 1003
    }
}
