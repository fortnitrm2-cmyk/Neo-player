package com.example.musicplayer

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.ProgressDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.Cursor
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.RelativeSizeSpan
import android.graphics.Typeface
import android.media.MediaPlayer
import android.media.MediaMetadataRetriever
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.media.audiofx.PresetReverb
import android.media.PlaybackParams
import android.media.audiofx.Visualizer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.MotionEvent
import android.view.View
import android.widget.*
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONObject
import dev.ffmpegkit.whisper.Whisper
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class ExternalMusicLink(
    val title: String,
    val artist: String,
    val source: String,
    val url: String
)

class MainActivity : Activity() {
    private lateinit var visualizerView: VisualizerView
    private lateinit var avatar: ImageView
    private lateinit var trackTitle: TextView
    private lateinit var timeText: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPause: Button
    private lateinit var videoView: VideoView
    private lateinit var toggleVideo: Button
    private lateinit var rootLayout: View
    private lateinit var playlistPanel: LinearLayout
    private lateinit var lyricsText: TextView
    private var playerContent: View? = null
    private var libraryOverlay: View? = null
    private var libraryTrackList: LinearLayout? = null
    private var librarySearchQuery: String = ""
    private var libraryTab: String = "home"
    private val externalMusicLinks = mutableListOf<ExternalMusicLink>()
    private var player: MediaPlayer? = null
    private var visualizer: Visualizer? = null
    private var bassBoost: BassBoost? = null
    private var equalizer: Equalizer? = null
    private var virtualizer: Virtualizer? = null
    private var presetReverb: PresetReverb? = null
    private var audioUri: Uri? = null
    private var videoUri: Uri? = null
    private var artworkUri: Uri? = null
    private val playlist = mutableListOf<Uri>()
    private val favoriteUris = linkedSetOf<String>()
    private val downloadedUris = linkedSetOf<String>()
    private var libraryCollectionFilter: String = "all"
    private val userPlaylists = linkedMapOf<String, MutableList<Uri>>()
    private var activePlaylistName: String? = null
    private var repeatMode = 0
    private var shuffleEnabled = false
    private var repeatButton: TextView? = null
    private var shuffleButton: TextView? = null
    private var videoEnabled = false
    private var videoPrepared = false
    private var lyricsLines = mutableListOf<String>()
    private var lyricTimesMs = mutableListOf<Long>()
    private var lyricsAreTimed = false
    private var pendingLrc: String? = null
    private var pendingLrcName: String = "lyrics.lrc"
    private var prepared = false
    private var userSeeking = false
    private var savedPosition = 0
    private var resumeAfterPrepare = false
    private var avatarX = 0f
    private var avatarY = 0f
    private val prefs by lazy { getSharedPreferences("neo_player", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private val progressTask = object : Runnable {
        override fun run() {
            val media = player
            if (media != null && prepared) try {
                if (!userSeeking) {
                    val duration = media.duration.coerceAtLeast(1)
                    seekBar.max = duration
                    seekBar.progress = media.currentPosition.coerceIn(0, duration)
                    timeText.text = "${formatTime(media.currentPosition)}  /  -${formatTime((duration - media.currentPosition).coerceAtLeast(0))}"
                    updateLyrics(media.currentPosition, duration)
                    syncVideoPosition(media.currentPosition, media.isPlaying)
                }
            } catch (_: IllegalStateException) { }
            handler.postDelayed(this, 350)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        chooseLayout()
        bindViews()
        setupControls()
        restorePreferences()
        prefs.getStringSet("playlist_uris", emptySet())?.forEach { runCatching { playlist.add(Uri.parse(it)) } }
        favoriteUris.addAll(prefs.getStringSet("favorite_uris", emptySet()) ?: emptySet())
        downloadedUris.addAll(prefs.getStringSet("downloaded_uris", emptySet()) ?: emptySet())
        runCatching {
            val savedLinks = JSONArray(prefs.getString("external_music_links", "[]") ?: "[]")
            for (i in 0 until savedLinks.length()) {
                val item = savedLinks.optJSONObject(i) ?: continue
                externalMusicLinks.add(ExternalMusicLink(
                    item.optString("title"), item.optString("artist"),
                    item.optString("source"), item.optString("url")
                ))
            }
        }
        repeatMode = prefs.getInt("repeat_mode", 0).coerceIn(0, 2)
        shuffleEnabled = prefs.getBoolean("shuffle_enabled", false)
        runCatching {
            val stored = JSONObject(prefs.getString("user_playlists", "{}") ?: "{}")
            stored.keys().forEach { name ->
                val items = stored.optJSONArray(name) ?: JSONArray()
                userPlaylists[name] = MutableList(items.length()) { i -> Uri.parse(items.getString(i)) }
            }
        }
        val state = savedInstanceState
        val storedAudio = state?.getString("audio_uri") ?: prefs.getString("audio_uri", null)
        savedPosition = state?.getInt("position") ?: prefs.getInt("position", 0)
        resumeAfterPrepare = state?.getBoolean("was_playing") ?: prefs.getBoolean("was_playing", false)
        state?.getString("video_uri")?.let { videoUri = Uri.parse(it) }
            ?: prefs.getString("video_uri", null)?.let { videoUri = Uri.parse(it) }
        state?.getString("art_uri")?.let { artworkUri = Uri.parse(it) }
            ?: prefs.getString("art_uri", null)?.let { artworkUri = Uri.parse(it) }
        prefs.getString("lyrics_raw", null)?.let { loadLyrics(it) }
        if (storedAudio != null) {
            audioUri = Uri.parse(storedAudio)
            prepareAudio(audioUri!!, resumeAfterPrepare)
        }
        renderPlaylist()
        showLibraryScreen()
        if (videoEnabled && videoUri != null) startVideo()
        requestAudioPermissionIfNeeded()
        handler.post(progressTask)
    }

    private fun chooseLayout() {
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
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
        rootLayout = findViewById(R.id.rootLayout)
        playlistPanel = findViewById(R.id.playlistPanel)
        lyricsText = findViewById(R.id.lyricsText)
    }

    private fun setupControls() {
        findViewById<View>(R.id.menuButton).setOnClickListener { showMainMenu(it) }
        findViewById<View>(R.id.playlistButton).setOnClickListener { showLibraryScreen() }
        findViewById<Button>(R.id.chooseMusic).setOnClickListener { openPicker("audio/*", REQUEST_AUDIO) }
        findViewById<Button>(R.id.chooseVideo).setOnClickListener { openPicker("video/*", REQUEST_VIDEO) }
        findViewById<Button>(R.id.chooseLyrics).setOnClickListener { showLyricsOptions() }
        playPause.setOnClickListener {
            val media = player
            if (media == null || !prepared) {
                if (audioUri == null) openPicker("audio/*", REQUEST_AUDIO)
                return@setOnClickListener
            }
            try {
                if (media.isPlaying) { media.pause(); if (videoPrepared && videoView.isPlaying) videoView.pause(); playPause.setText(R.string.play) }
                else { media.start(); if (videoEnabled && videoPrepared) { videoView.seekTo(media.currentPosition); videoView.start() }; playPause.setText(R.string.pause) }
                savePlaybackState()
            } catch (_: IllegalStateException) { }
        }
        toggleVideo.setOnClickListener {
            videoEnabled = !videoEnabled
            prefs.edit().putBoolean("video_enabled", videoEnabled).apply()
            updateVideoVisibility()
            if (videoEnabled) startVideo() else { videoPrepared = false; try { videoView.stopPlayback() } catch (_: Exception) { } }
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar?) { userSeeking = true }
            override fun onStopTrackingTouch(bar: SeekBar?) {
                if (prepared) try { val target = bar?.progress ?: 0; player?.seekTo(target); if (videoPrepared) videoView.seekTo(target); updateLyrics(target, player?.duration ?: 1); savePlaybackState() } catch (_: IllegalStateException) { }
                userSeeking = false
            }
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) = Unit
        })
        setupAvatarDrag()
        updateVideoVisibility()
    }

    private fun neoPanel(title: String, subtitle: String): Pair<Dialog, LinearLayout> {
        val dialog = Dialog(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(23, 25, 27))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.rgb(43, 46, 48))
            }
        }
        panel.addView(TextView(this).apply {
            text = title
            setTextColor(Color.rgb(246, 239, 255))
            textSize = 20f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        })
        panel.addView(TextView(this).apply {
            text = subtitle
            setTextColor(Color.rgb(164, 144, 187))
            textSize = 10f
            letterSpacing = 0.12f
            setPadding(0, dp(4), 0, dp(14))
        })
        dialog.setContentView(panel)
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.72f }
            setLayout((resources.displayMetrics.widthPixels - dp(34)).coerceAtMost(dp(430)), android.view.WindowManager.LayoutParams.WRAP_CONTENT)
        }
        return dialog to panel
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun neoAction(panel: LinearLayout, label: String, detail: String? = null, action: () -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(34, 38, 35))
                cornerRadius = dp(15).toFloat()
                setStroke(dp(1), Color.rgb(43, 46, 48))
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }
        row.addView(TextView(this).apply {
            text = label
            setTextColor(Color.rgb(235, 220, 255))
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        if (detail != null) row.addView(TextView(this).apply {
            text = detail
            setTextColor(Color.rgb(157, 137, 181))
            textSize = 10f
            setPadding(0, dp(3), 0, 0)
        })
        val lp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) }
        panel.addView(row, lp)
    }

    private fun showMainMenu(anchor: View) {
        val (dialog, panel) = neoPanel("NEO CONTROL", "PLAYER TOOLS  /  PERSONALIZE YOUR SESSION")
        neoAction(panel, "Настройки визуализации", "Бас, чувствительность, частицы и свечение") { dialog.dismiss(); showVisualizerSettings() }
        neoAction(panel, "Изменить обложку", "Выбрать изображение для текущего трека") { dialog.dismiss(); openPicker("image/*", REQUEST_ART) }
        neoAction(panel, "Импортировать музыку", "Добавить аудио в библиотеку") { dialog.dismiss(); openPicker("audio/*", REQUEST_AUDIO) }
        neoAction(panel, "Выбрать видео", "Подключить визуальное сопровождение") { dialog.dismiss(); openPicker("video/*", REQUEST_VIDEO) }
        neoAction(panel, "Добавить текст песни", "Открыть, распознать или найти текст") { dialog.dismiss(); showLyricsOptions() }
        neoAction(panel, "Распознать песню офлайн", "Создать синхронизированный LRC через Whisper") { dialog.dismiss(); transcribeSongOffline() }
        neoAction(panel, "Найти текст онлайн", "Поиск синхронизированных текстов") { dialog.dismiss(); findLyricsOnline() }
        neoAction(panel, "Цвет фона", "Выбрать оформление рабочей области") { dialog.dismiss(); showBackgroundPicker() }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels - dp(34)).coerceAtMost(dp(430)), -2)
    }

    private fun showVisualizerSettings() {
        val (dialog, panel) = neoPanel("SOUND STUDIO", "PLAYBACK SPEED  /  EQUALIZER  /  SPATIAL AUDIO")
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(content)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, dp(520)))

        fun section(label: String) {
            content.addView(TextView(this).apply {
                text = label
                setTextColor(Color.rgb(207, 245, 105))
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(12), 0, dp(4))
            })
        }
        fun slider(label: String, key: String, maxValue: Int, default: Int, tint: Int = Color.rgb(207, 245, 105), apply: (Int) -> Unit) {
            content.addView(TextView(this).apply {
                text = label
                setTextColor(Color.rgb(235, 220, 255))
                textSize = 11f
                setPadding(dp(2), dp(5), 0, 0)
            })
            val bar = SeekBar(this).apply {
                max = maxValue
                progress = prefs.getInt(key, default).coerceIn(0, maxValue)
                progressTintList = android.content.res.ColorStateList.valueOf(tint)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(43, 46, 48))
                thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, value: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        prefs.edit().putInt(key, value).apply()
                        apply(value)
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) {}
                })
            }
            content.addView(bar, LinearLayout.LayoutParams(-1, dp(35)))
        }

        section("Скорость воспроизведения")
        slider("Скорость: ${prefs.getInt("playback_speed", 100)}%", "playback_speed", 200, 100) { value ->
            val normalized = value.coerceAtLeast(50)
            prefs.edit().putInt("playback_speed", normalized).apply()
            try { player?.playbackParams = PlaybackParams().setSpeed(normalized / 100f).setPitch(1f) } catch (_: Exception) { }
        }

        section("Эквалайзер")
        val presets = listOf("Нейтральный", "Басы", "Вокал", "Высокие частоты")
        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        presets.forEachIndexed { index, name ->
            val chip = libraryModeButton(name)
            chip.setOnClickListener {
                val eq = equalizer
                if (eq != null) {
                    try {
                        when (index) {
                            0 -> for (band in 0 until eq.numberOfBands) eq.setBandLevel(band.toShort(), 0)
                            1 -> for (band in 0 until eq.numberOfBands) eq.setBandLevel(band.toShort(), if (band < 2) 500 else if (band > 3) -150 else 100)
                            2 -> for (band in 0 until eq.numberOfBands) eq.setBandLevel(band.toShort(), if (band in 2..3) 350 else -50)
                            else -> for (band in 0 until eq.numberOfBands) eq.setBandLevel(band.toShort(), if (band > 2) 400 else -100)
                        }
                        for (band in 0 until eq.numberOfBands) prefs.edit().putInt("eq_band_$band", eq.getBandLevel(band.toShort()).toInt()).apply()
                        Toast.makeText(this, "Пресет «$name» применён", Toast.LENGTH_SHORT).show()
                    } catch (_: Exception) { Toast.makeText(this, "Эквалайзер недоступен на этом устройстве", Toast.LENGTH_SHORT).show() }
                } else Toast.makeText(this, "Эквалайзер появится после запуска локального трека", Toast.LENGTH_SHORT).show()
            }
            presetRow.addView(chip, LinearLayout.LayoutParams(0, dp(40), 1f).apply { rightMargin = dp(4) })
        }
        content.addView(presetRow)
        val eq = equalizer
        if (eq != null) {
            val range = eq.bandLevelRange
            for (band in 0 until eq.numberOfBands) {
                val center = runCatching { eq.getCenterFreq(band.toShort()) / 1000 }.getOrDefault(0)
                val label = if (center >= 1000) "${center / 1000}k Hz" else "$center Hz"
                slider(label, "eq_band_$band", 1000,
                    ((prefs.getInt("eq_band_$band", 0) - range[0]) * 1000 / (range[1] - range[0]).coerceAtLeast(1)) .coerceIn(0, 1000)) { value ->
                    try {
                        val level = range[0] + ((range[1] - range[0]) * value / 1000)
                        eq.setBandLevel(band.toShort(), level.toShort())
                        prefs.edit().putInt("eq_band_$band", level).apply()
                    } catch (_: Exception) { }
                }
            }
        } else {
            content.addView(TextView(this).apply {
                text = "Полосы эквалайзера станут доступны после запуска локального аудио."
                setTextColor(Color.rgb(143, 148, 149))
                textSize = 10f
            })
        }

        section("Низкие частоты и эффекты")
        slider("Усиление баса", "bass_boost", 1000, prefs.getInt("bass_boost", 0)) { setBassBoost(it) }
        slider("Пространственный звук", "spatial_strength", 1000, prefs.getInt("spatial_strength", 0)) { value ->
            try {
                if (virtualizer == null && prepared) attachSpatialEffects()
                virtualizer?.setStrength(value.toShort())
                virtualizer?.enabled = value > 0
            } catch (_: Exception) { }
        }
        slider("Реверберация", "reverb_level", 1000, prefs.getInt("reverb_level", 0)) { value ->
            try {
                if (presetReverb == null && prepared) attachSpatialEffects()
                presetReverb?.preset = when {
                    value < 100 -> PresetReverb.PRESET_NONE
                    value < 300 -> PresetReverb.PRESET_SMALLROOM
                    value < 500 -> PresetReverb.PRESET_MEDIUMROOM
                    value < 700 -> PresetReverb.PRESET_LARGEROOM
                    value < 850 -> PresetReverb.PRESET_MEDIUMHALL
                    else -> PresetReverb.PRESET_LARGEHALL
                }
                presetReverb?.enabled = value > 0
            } catch (_: Exception) { }
        }

        section("Визуализатор")
        slider("Чувствительность спектра", "bass_sensitivity", 200, prefs.getInt("bass_sensitivity", 100)) {
            visualizerView.setSensitivity(it / 100f)
        }
        slider("Интенсивность свечения", "glow", 200, prefs.getInt("glow", 100)) {
            visualizerView.setGlow(it / 100f)
        }
        neoAction(panel, "ГОТОВО", "Настройки сохраняются автоматически") { dialog.dismiss() }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels - dp(34)).coerceAtMost(dp(430)), dp(690))
    }

    private fun showBackgroundPicker() {
        val names = arrayOf("Ночной синий", "Чёрный", "Фиолетовый", "Бордовый", "Изумрудный")
        val colors = intArrayOf(0xFF080D1B.toInt(), Color.BLACK, 0xFF180D2B.toInt(), 0xFF260B18.toInt(), 0xFF06251F.toInt())
        val (dialog, panel) = neoPanel("ATMOSPHERE", "CHOOSE YOUR PLAYER BACKGROUND")
        names.forEachIndexed { index, name ->
            neoAction(panel, name) {
                prefs.edit().putInt("background", colors[index]).apply()
                rootLayout.setBackgroundColor(colors[index])
                visualizerView.setBackgroundTint(colors[index])
                dialog.dismiss()
            }
        }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels - dp(34)).coerceAtMost(dp(430)), -2)
    }

    private fun openPicker(type: String, requestCode: Int) {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); setType(type)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, requestCode == REQUEST_AUDIO)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, requestCode)
    }

    @Deprecated("Legacy picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQUEST_SAVE_LRC) {
            val target = data.data ?: return
            val content = pendingLrc ?: return
            try {
                contentResolver.openOutputStream(target)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(content) }
                prefs.edit().putString("lyrics_raw", content).apply()
                loadLyrics(content)
                Toast.makeText(this, "LRC сохранён", Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
                Toast.makeText(this, "Не удалось сохранить LRC", Toast.LENGTH_LONG).show()
            }
            return
        }
        val uris = mutableListOf<Uri>()
        data.clipData?.let { clip -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) }
        data.data?.let { if (uris.isEmpty()) uris.add(it) }
        if (uris.isEmpty()) return
        uris.forEach { uri -> try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: SecurityException) { } }
        when (requestCode) {
            REQUEST_AUDIO -> {
                playlist.addAll(uris.filterNot { playlist.contains(it) })
                prefs.edit().putStringSet("playlist_uris", playlist.map { it.toString() }.toSet()).putString("audio_uri", uris.first().toString()).putInt("position", 0).putBoolean("was_playing", false).apply()
                audioUri = uris.first(); savedPosition = 0; resumeAfterPrepare = false
                prepareAudio(audioUri!!, false); renderPlaylist(); renderLibraryTracks(); showLibraryScreen()
            }
            REQUEST_VIDEO -> { videoUri = uris.first(); videoEnabled = true; prefs.edit().putString("video_uri", videoUri.toString()).putBoolean("video_enabled", true).apply(); updateVideoVisibility(); startVideo() }
            REQUEST_ART -> { artworkUri = uris.first(); prefs.edit().putString("art_uri", artworkUri.toString()).apply(); avatar.setImageURI(artworkUri) }
            REQUEST_LYRICS -> try {
                contentResolver.openInputStream(uris.first())?.bufferedReader()?.use { raw -> val text = raw.readText(); prefs.edit().putString("lyrics_raw", text).apply(); loadLyrics(text) }
            } catch (_: Exception) { Toast.makeText(this, "Не удалось открыть текст", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun showLyricsOptions() {
        AlertDialog.Builder(this)
            .setTitle("Текст песни")
            .setItems(arrayOf("Распознать выбранную песню офлайн (Whisper)", "Открыть файл .LRC / .TXT", "Найти синхронизированный текст онлайн")) { _, which ->
                when (which) {
                    0 -> transcribeSongOffline()
                    1 -> openPicker("text/*", REQUEST_LYRICS)
                    else -> findLyricsOnline()
                }
            }
            .show()
    }

    private fun transcribeSongOffline() {
        val uri = audioUri
        if (uri == null) {
            Toast.makeText(this, "Сначала выбери MP3", Toast.LENGTH_SHORT).show()
            return
        }
        val displayName = queryDisplayName(uri)
        val extension = displayName.substringAfterLast('.', "").lowercase()
        if (extension !in setOf("mp3", "wav", "flac")) {
            Toast.makeText(this, "Для распознавания выбери MP3, WAV или FLAC", Toast.LENGTH_LONG).show()
            return
        }

        val modelDir = File(getExternalFilesDir(null), "models").apply { mkdirs() }
        val modelFile = File(modelDir, "ggml-base.bin")
        val progress = ProgressDialog(this).apply {
            setTitle("Офлайн-распознавание")
            setMessage(if (modelFile.exists()) "Подготовка Whisper…" else "Загрузка модели Whisper (около 142 МБ)…")
            setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            setCancelable(false)
            max = 100
            show()
        }

        Thread {
            var loadedModel: dev.ffmpegkit.whisper.WhisperModel? = null
            try {
                if (!modelFile.exists() || modelFile.length() < 100_000_000L) {
                    val tempModel = File(modelDir, "ggml-base.bin.download")
                    val connection = URL("https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin").openConnection()
                    connection.connectTimeout = 20000
                    connection.readTimeout = 60000
                    connection.getInputStream().use { input ->
                        BufferedInputStream(input).use { source ->
                            BufferedOutputStream(tempModel.outputStream()).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var total = 0L
                                val expected = connection.contentLengthLong
                                while (true) {
                                    val count = source.read(buffer)
                                    if (count < 0) break
                                    output.write(buffer, 0, count)
                                    total += count
                                    if (expected > 0) {
                                        val percent = ((total * 100) / expected).toInt().coerceIn(0, 100)
                                        runOnUiThread { if (!isFinishing) progress.progress = percent }
                                    }
                                }
                            }
                        }
                    }
                    if (tempModel.length() < 100_000_000L) throw IllegalStateException("Файл модели загрузился не полностью")
                    if (modelFile.exists()) modelFile.delete()
                    if (!tempModel.renameTo(modelFile)) throw IllegalStateException("Не удалось сохранить модель")
                }

                val audioFile = File(cacheDir, "neo_transcribe_input.$extension")
                contentResolver.openInputStream(uri)?.use { input ->
                    audioFile.outputStream().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("Не удалось прочитать аудиофайл")

                runOnUiThread {
                    if (!isFinishing) {
                        progress.progress = 0
                        progress.setMessage("Распознаём вокал на устройстве. Это может занять несколько минут…")
                        progress.isIndeterminate = true
                    }
                }

                val result = runBlocking {
                    loadedModel = Whisper.loadModel(this@MainActivity, modelFile.absolutePath)
                    Whisper.transcribe(loadedModel!!, audioFile.absolutePath)
                }
                val lrc = StringBuilder()
                lrc.append("[ti:").append(displayName.substringBeforeLast('.')).append("]\n")
                result.segments.forEach { segment ->
                    val line = segment.text.trim()
                    if (line.isNotEmpty()) {
                        val centiseconds = (segment.startMs.coerceAtLeast(0L) / 10L)
                        val minutes = centiseconds / 6000L
                        val seconds = (centiseconds / 100L) % 60L
                        val fraction = centiseconds % 100L
                        lrc.append("[%02d:%02d.%02d]".format(minutes, seconds, fraction))
                            .append(line).append("\n")
                    }
                }
                if (lrc.isBlank()) throw IllegalStateException("Whisper не распознал текст в этой записи")
                val outputLrc = lrc.toString()
                runOnUiThread {
                    if (!isFinishing) {
                        progress.dismiss()
                        pendingLrc = outputLrc
                        pendingLrcName = displayName.substringBeforeLast('.').replace("/", "_") + ".lrc"
                        prefs.edit().putString("lyrics_raw", outputLrc).apply()
                        loadLyrics(outputLrc)
                        AlertDialog.Builder(this)
                            .setTitle("Распознавание завершено")
                            .setMessage("Whisper создал черновик LRC с временными метками сегментов. Для песен распознавание вокала может ошибаться — проверь текст и синхронизацию перед сохранением.")
                            .setPositiveButton("Сохранить .LRC") { _, _ -> savePendingLrc() }
                            .setNegativeButton("Оставить в плеере", null)
                            .show()
                    }
                }
                audioFile.delete()
            } catch (error: Exception) {
                runOnUiThread {
                    if (!isFinishing) {
                        progress.dismiss()
                        Toast.makeText(this, "Не удалось распознать аудио: ${error.localizedMessage ?: "ошибка модели"}", Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                try { if (loadedModel != null) Whisper.releaseModel(loadedModel!!) } catch (_: Exception) { }
            }
        }.start()
    }

    private fun findLyricsOnline() {
        val uri = audioUri
        if (uri == null) {
            Toast.makeText(this, "Сначала выбери трек", Toast.LENGTH_SHORT).show()
            return
        }
        val retriever = MediaMetadataRetriever()
        var title = queryDisplayName(uri).substringBeforeLast('.').trim()
        var artist = ""
        try {
            retriever.setDataSource(this, uri)
            title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: title
            artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
        } catch (_: Exception) {
        } finally {
            runCatching { retriever.release() }
        }
        if (title.isBlank()) {
            Toast.makeText(this, "Не удалось определить название трека", Toast.LENGTH_LONG).show()
            return
        }
        val searchTitle = title
        val searchArtist = artist
        val durationSeconds = if (prepared) runCatching { (player?.duration ?: 0) / 1000 }.getOrDefault(0) else 0
        val progress = AlertDialog.Builder(this).setTitle("Поиск текста")
            .setMessage("Ищем синхронизированный текст для «$searchTitle»…")
            .setNegativeButton("Скрыть", null).create()
        progress.show()
        Thread {
            var foundLrc: String? = null
            var foundBy = ""
            var errorMessage: String? = null
            try {
                val params = StringBuilder()
                params.append("track_name=").append(URLEncoder.encode(searchTitle, "UTF-8"))
                params.append("&q=").append(URLEncoder.encode(searchTitle, "UTF-8"))
                if (searchArtist.isNotBlank()) params.append("&artist_name=").append(URLEncoder.encode(searchArtist, "UTF-8"))
                val connection = URL("https://lrclib.net/api/search?$params").openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = 10000
                connection.readTimeout = 15000
                connection.setRequestProperty("User-Agent", "NeoPlayer/1.0 (https://github.com/fortnitrm2-cmyk/Neo-player)")
                try {
                    val status = connection.responseCode
                    if (status == 200) {
                        val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        val records = JSONArray(body)
                        var bestScore = Double.MAX_VALUE
                        for (i in 0 until records.length()) {
                            val item = records.optJSONObject(i) ?: continue
                            val synced = item.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" } ?: continue
                            val candidateTitle = item.optString("trackName", searchTitle)
                            val candidateArtist = item.optString("artistName", "")
                            val candidateDuration = item.optInt("duration", 0)
                            val durationPenalty = if (durationSeconds > 0 && candidateDuration > 0) kotlin.math.abs(candidateDuration - durationSeconds).toDouble() else 0.0
                            val artistPenalty = if (searchArtist.isNotBlank() && !candidateArtist.equals(searchArtist, true)) 10000.0 else 0.0
                            val titlePenalty = if (!candidateTitle.equals(searchTitle, true)) 5000.0 else 0.0
                            val score = durationPenalty + artistPenalty + titlePenalty
                            if (score < bestScore) {
                                bestScore = score
                                foundLrc = synced
                                foundBy = if (candidateArtist.isBlank()) candidateTitle else "$candidateArtist — $candidateTitle"
                            }
                        }
                        if (foundLrc == null) errorMessage = "Синхронизированный текст не найден."
                    } else if (status == 429) {
                        errorMessage = "Сервис временно ограничил запросы. Попробуй позже."
                    } else {
                        errorMessage = "Сервис текстов временно недоступен (HTTP $status)."
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (_: Exception) {
                errorMessage = "Не удалось подключиться. Проверь интернет и попробуй ещё раз."
            }
            runOnUiThread {
                progress.dismiss()
                val result = foundLrc
                if (result != null) {
                    pendingLrc = result.trimEnd() + "\n"
                    pendingLrcName = searchTitle.replace("/", "_").replace(":", "_").replace("?", "_") + ".lrc"
                    prefs.edit().putString("lyrics_raw", pendingLrc).apply()
                    loadLyrics(pendingLrc!!)
                    AlertDialog.Builder(this)
                        .setTitle("Текст найден")
                        .setMessage("Найден синхронизированный текст: $foundBy. Сохранить файл .lrc?")
                        .setPositiveButton("Сохранить .lrc") { _, _ -> savePendingLrc() }
                        .setNegativeButton("Позже", null)
                        .show()
                } else {
                    Toast.makeText(this, errorMessage ?: "Текст не найден", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun savePendingLrc() {
        if (pendingLrc == null) return
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, pendingLrcName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_SAVE_LRC)
    }

    private fun renderPlaylist() {
        playlistPanel.removeAllViews()
        if (playlist.isEmpty() && audioUri != null) { playlist.add(audioUri!!); prefs.edit().putStringSet("playlist_uris", playlist.map { it.toString() }.toSet()).apply() }
        if (playlist.isEmpty()) {
            playlistPanel.addView(TextView(this).apply { text = "Плейлист пуст — импортируй музыку"; setTextColor(Color.WHITE) })
        } else playlist.forEachIndexed { index, uri ->
            val item = TextView(this).apply {
                text = "♪  ${queryDisplayName(uri)}"
                setTextColor(Color.WHITE); textSize = 13f; setPadding(12, 10, 12, 10)
                setBackgroundColor(if (uri == audioUri) 0x4436E8FF else Color.TRANSPARENT)
                setTextColor(if (uri == audioUri) 0xFF8EF5FF.toInt() else Color.WHITE)
                setOnClickListener {
                    audioUri = uri; savedPosition = 0
                    prefs.edit().putString("audio_uri", uri.toString()).putInt("position", 0).apply()
                    prepareAudio(uri, true)
                    renderPlaylist()
                }
            }
            playlistPanel.addView(item)
        }
    }

    private fun showLibraryScreen() {
        val content = rootLayout as? android.widget.FrameLayout ?: return
        if (playerContent == null) playerContent = content.getChildAt(0)
        playerContent?.visibility = View.GONE
        if (libraryOverlay == null) {
            libraryOverlay = buildLibraryScreen()
            content.addView(libraryOverlay, android.widget.FrameLayout.LayoutParams(-1, -1))
        } else {
            libraryOverlay?.visibility = View.VISIBLE
            renderLibraryTracks()
        }
        renderLibraryTracks()
    }

    private fun openMusicSourceSearch(source: String) {
        val query = librarySearchQuery.trim()
        if (query.isBlank()) {
            Toast.makeText(this, "Сначала введи название трека или исполнителя в поиск", Toast.LENGTH_SHORT).show()
            return
        }
        val encoded = Uri.encode(query)
        val packageName: String?
        val appUri: Uri
        val webUri: Uri
        when (source) {
            "spotify" -> {
                packageName = "com.spotify.music"
                appUri = Uri.parse("spotify:search:$encoded")
                webUri = Uri.parse("https://open.spotify.com/search/$encoded")
            }
            "youtube_music" -> {
                packageName = "com.google.android.apps.youtube.music"
                appUri = Uri.parse("https://music.youtube.com/search?q=$encoded")
                webUri = appUri
            }
            "deezer" -> {
                packageName = "deezer.android.app"
                appUri = Uri.parse("deezer://www.deezer.com/search/$encoded")
                webUri = Uri.parse("https://www.deezer.com/search/$encoded")
            }
            "soundcloud" -> {
                packageName = "com.soundcloud.android"
                appUri = Uri.parse("soundcloud://search?q=$encoded")
                webUri = Uri.parse("https://soundcloud.com/search?q=$encoded")
            }
            else -> {
                packageName = null
                appUri = Uri.parse("https://music.apple.com/search?term=$encoded")
                webUri = appUri
            }
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW, appUri)
            if (packageName != null) intent.setPackage(packageName)
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, webUri))
            } catch (_: Exception) {
                Toast.makeText(this, "Не удалось открыть музыкальный сервис", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun persistExternalMusicLinks() {
        val array = JSONArray()
        externalMusicLinks.forEach { item ->
            array.put(JSONObject().put("title", item.title).put("artist", item.artist)
                .put("source", item.source).put("url", item.url))
        }
        prefs.edit().putString("external_music_links", array.toString()).apply()
    }

    private fun showAddExternalMusicLink() {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), 0)
        }
        fun field(hintText: String): EditText {
            return EditText(this).apply {
                hint = hintText
                setSingleLine(true)
                setTextColor(Color.WHITE)
                setHintTextColor(Color.rgb(150, 132, 171))
                textSize = 14f
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.rgb(23, 25, 27))
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), Color.rgb(69, 49, 91))
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
                fields.addView(this, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(9) })
            }
        }
        val titleInput = field("Название трека")
        val artistInput = field("Исполнитель")
        val urlInput = field("Ссылка на трек в сервисе")
        val sourcePicker = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                arrayOf("Spotify", "YouTube Music", "YouTube", "Deezer", "SoundCloud", "Apple Music", "Другой сервис"))
        }
        fields.addView(sourcePicker, LinearLayout.LayoutParams(-1, dp(48)))
        AlertDialog.Builder(this).setTitle("Добавить трек из сервиса")
            .setView(fields)
            .setPositiveButton("Сохранить") { _, _ ->
                val title = titleInput.text.toString().trim()
                val url = urlInput.text.toString().trim()
                val parsed = runCatching { Uri.parse(url) }.getOrNull()
                if (title.isBlank() || parsed?.scheme !in setOf("https", "http")) {
                    Toast.makeText(this, "Укажи название и корректную веб-ссылку", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val sources = arrayOf("Spotify", "YouTube Music", "YouTube", "Deezer", "SoundCloud", "Apple Music", "Другой сервис")
                externalMusicLinks.add(0, ExternalMusicLink(title, artistInput.text.toString().trim(),
                    sources[sourcePicker.selectedItemPosition], url))
                persistExternalMusicLinks()
                renderLibraryTracks()
                Toast.makeText(this, "Ссылка добавлена в коллекцию", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Отмена", null).show()
    }

    private fun openExternalMusicLink(item: ExternalMusicLink) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(item.url)))
        } catch (_: Exception) {
            Toast.makeText(this, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showPlayerScreen() {
        libraryOverlay?.visibility = View.GONE
        playerContent?.visibility = View.VISIBLE
    }

    private fun buildLibraryScreen(): View {
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(12))
            setBackgroundColor(Color.rgb(8, 9, 11))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(TextView(this).apply {
            text = "neo"
            setTextColor(Color.rgb(248, 243, 255))
            textSize = 26f
            letterSpacing = 0.16f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        })
        brand.addView(TextView(this).apply {
            text = "MUSIC, WITHOUT LIMITS"
            setTextColor(Color.rgb(207, 245, 105))
            textSize = 9f
            letterSpacing = 0.14f
        })
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        val importButton = TextView(this).apply {
            text = "＋  ДОБАВИТЬ"
            setTextColor(Color.rgb(10, 12, 9))
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setPadding(dp(14), dp(11), dp(14), dp(11))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(207, 245, 105))
                cornerRadius = dp(14).toFloat()
            }
            setOnClickListener { openPicker("audio/*", REQUEST_AUDIO) }
        }
        header.addView(importButton)
        screen.addView(header, LinearLayout.LayoutParams(-1, dp(54)))

        val search = EditText(this).apply {
            hint = "Поиск треков, альбомов и артистов"
            setHintTextColor(Color.rgb(112, 116, 120)); setTextColor(Color.WHITE)
            textSize = 13f; setSingleLine(true); setPadding(dp(16), 0, dp(16), 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(24, 26, 29)); cornerRadius = dp(15).toFloat()
                setStroke(dp(1), Color.rgb(42, 45, 49))
            }
            setText(librarySearchQuery); tag = "neo_library_search"
            setOnFocusChangeListener { _, focused ->
                if (focused && libraryTab == "home") { libraryTab = "search"; renderLibraryTracks() }
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    librarySearchQuery = s?.toString().orEmpty(); renderLibraryTracks()
                }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
        }
        screen.addView(search, LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(14); bottomMargin = dp(5) })

        val scroll = ScrollView(this).apply { isFillViewport = true }
        libraryTrackList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        scroll.addView(libraryTrackList, LinearLayout.LayoutParams(-1, -2))
        screen.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val nowPlaying = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(13), dp(9), dp(13), dp(9))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.rgb(23, 25, 27))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.rgb(74, 91, 53))
            }
            setOnClickListener { if (audioUri != null) showPlayerScreen() }
        }
        nowPlaying.tag = "library_now_playing"
        nowPlaying.addView(TextView(this).apply {
            text = "♫"
            textSize = 23f
            setTextColor(Color.rgb(207, 245, 105))
        })
        val nowText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
        nowText.addView(TextView(this).apply {
            text = "СЕЙЧАС ИГРАЕТ"
            textSize = 8f
            letterSpacing = 0.12f
            setTextColor(Color.rgb(216, 174, 255))
        })
        nowText.addView(TextView(this).apply {
            text = audioUri?.let { queryDisplayName(it) } ?: "Выбери свой первый трек"
            textSize = 12f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(Color.rgb(246, 239, 255))
            tag = "now_playing_title"
        })
        nowPlaying.addView(nowText, LinearLayout.LayoutParams(0, -2, 1f))
        nowPlaying.addView(TextView(this).apply {
            text = "ОТКРЫТЬ  ›"
            textSize = 9f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(190, 112, 255))
        })
        val miniPlay = TextView(this).apply {
            text = if (prepared && player?.isPlaying == true) "Ⅱ" else "▶"
            textSize = 17f
            gravity = android.view.Gravity.CENTER
            setTextColor(Color.rgb(216, 174, 255))
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener {
                val media = player
                if (media == null || !prepared) {
                    if (audioUri == null) openPicker("audio/*", REQUEST_AUDIO)
                } else try {
                    if (media.isPlaying) {
                        media.pause()
                        if (videoPrepared && videoView.isPlaying) videoView.pause()
                        playPause.setText(R.string.play); text = "▶"
                    } else {
                        media.start()
                        if (videoEnabled && videoPrepared) { videoView.seekTo(media.currentPosition); videoView.start() }
                        playPause.setText(R.string.pause); text = "Ⅱ"
                    }
                    savePlaybackState()
                } catch (_: IllegalStateException) { }
            }
        }
        nowPlaying.addView(miniPlay, LinearLayout.LayoutParams(dp(38), dp(42)))
        val miniNext = TextView(this).apply {
            text = "»"
            textSize = 22f
            gravity = android.view.Gravity.CENTER
            setTextColor(Color.rgb(190, 112, 255))
            setPadding(dp(4), 0, dp(4), 0)
            setOnClickListener { playNextTrack(); text = "»" }
        }
        nowPlaying.addView(miniNext, LinearLayout.LayoutParams(dp(30), dp(42)))
        screen.addView(nowPlaying, LinearLayout.LayoutParams(-1, dp(62)).apply { topMargin = dp(8) })

        val bottomNav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        }
        listOf("home" to "⌂\nГлавная", "search" to "⌕\nПоиск", "library" to "▤\nКоллекция", "profile" to "◉\nПрофиль").forEach { (tab, label) ->
            val item = TextView(this).apply {
                text = label
                gravity = android.view.Gravity.CENTER
                textSize = 9f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(5), 0, dp(5))
                setOnClickListener {
                    libraryTab = tab
                    if (tab == "search") {
                        librarySearchQuery = ""
                        (screen.findViewWithTag<EditText>("neo_library_search"))?.setText("")
                    }
                    renderLibraryTracks()
                    for (index in 0 until bottomNav.childCount) {
                        val child = bottomNav.getChildAt(index)
                        (child as? TextView)?.setTextColor(if (child.tag == libraryTab) Color.rgb(216, 174, 255) else Color.rgb(117, 121, 126))
                    }
                }
                tag = tab
                setTextColor(if (tab == libraryTab) Color.rgb(216, 174, 255) else Color.rgb(132, 115, 157))
            }
            bottomNav.addView(item, LinearLayout.LayoutParams(0, dp(52), 1f))
        }
        screen.addView(bottomNav, LinearLayout.LayoutParams(-1, dp(54)))
        return screen
    }

    private fun libraryModeButton(label: String): TextView = TextView(this).apply {
        text = label; gravity = android.view.Gravity.CENTER; setTextColor(Color.rgb(190, 112, 255))
        textSize = 10f; typeface = Typeface.DEFAULT_BOLD
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(Color.rgb(31, 21, 45)); cornerRadius = dp(13).toFloat(); setStroke(dp(1), Color.rgb(43, 46, 48))
        }
    }

    private fun updateModeButtons() {
        repeatButton?.text = when (repeatMode) { 1 -> "↻  ПОВТОР ТРЕКА"; 2 -> "↻  ПОВТОР СПИСКА"; else -> "↻  ПОВТОР: ВЫКЛ" }
        shuffleButton?.text = if (shuffleEnabled) "⤨  SHUFFLE: ON" else "⤨  SHUFFLE: OFF"
        repeatButton?.setTextColor(if (repeatMode == 0) Color.rgb(150, 132, 171) else Color.rgb(190, 112, 255))
        shuffleButton?.setTextColor(if (shuffleEnabled) Color.rgb(216, 174, 255) else Color.rgb(150, 132, 171))
    }

    private fun persistFavorites() {
        prefs.edit().putStringSet("favorite_uris", favoriteUris.toSet()).apply()
    }

    private fun persistDownloads() {
        prefs.edit().putStringSet("downloaded_uris", downloadedUris.toSet()).apply()
    }

    private fun saveTrackOffline(uri: Uri) {
        if (downloadedUris.contains(uri.toString())) {
            Toast.makeText(this, "Трек уже сохранён офлайн", Toast.LENGTH_SHORT).show()
            return
        }
        val progress = ProgressDialog(this).apply {
            setMessage("Сохраняем трек для офлайн-прослушивания…")
            setCancelable(false)
            show()
        }
        Thread {
            var saved: Uri? = null
            var error: String? = null
            try {
                val folder = File(filesDir, "offline_music").apply { mkdirs() }
                val originalName = queryDisplayName(uri)
                val rawName = originalName.substringBeforeLast('.')
                    .replace(Regex("[^a-zA-Z0-9а-яА-ЯёЁ _-]"), "_").take(70).ifBlank { "track" }
                val extension = originalName.substringAfterLast('.', "audio").lowercase()
                    .replace(Regex("[^a-z0-9]"), "").take(8).ifBlank { "audio" }
                var target = File(folder, "$rawName.$extension")
                var index = 2
                while (target.exists()) { target = File(folder, "$rawName ($index).$extension"); index++ }
                val input = contentResolver.openInputStream(uri) ?: throw IllegalStateException("Не удалось открыть исходный файл")
                input.use { source -> target.outputStream().buffered().use { destination -> source.copyTo(destination) } }
                saved = Uri.fromFile(target)
            } catch (e: Exception) { error = e.localizedMessage ?: "Не удалось сохранить трек" }
            runOnUiThread {
                progress.dismiss()
                val result = saved
                if (result != null) {
                    if (!playlist.contains(result)) playlist.add(result)
                    downloadedUris.add(result.toString())
                    persistDownloads()
                    prefs.edit().putStringSet("playlist_uris", playlist.map { it.toString() }.toSet()).apply()
                    Toast.makeText(this, "Сохранено офлайн", Toast.LENGTH_SHORT).show()
                    libraryCollectionFilter = "downloads"; libraryTab = "library"; renderLibraryTracks()
                } else Toast.makeText(this, error ?: "Ошибка сохранения", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun showTrackActions(uri: Uri) {
        val isFavorite = favoriteUris.contains(uri.toString())
        val isDownloaded = downloadedUris.contains(uri.toString())
        val actions = arrayOf(
            if (isFavorite) "Убрать из избранного" else "Добавить в избранное",
            if (isDownloaded) "Уже сохранён офлайн" else "Сохранить офлайн",
            "Добавить в плейлист"
        )
        AlertDialog.Builder(this).setTitle(queryDisplayName(uri).substringBeforeLast('.'))
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> {
                        if (isFavorite) favoriteUris.remove(uri.toString()) else favoriteUris.add(uri.toString())
                        persistFavorites(); renderLibraryTracks()
                        Toast.makeText(this, if (isFavorite) "Удалено из избранного" else "Добавлено в избранное", Toast.LENGTH_SHORT).show()
                    }
                    1 -> if (!isDownloaded) saveTrackOffline(uri)
                    2 -> showAddToPlaylistDialog(uri)
                }
            }.show()
    }

    private fun persistUserPlaylists() {
        val json = JSONObject()
        userPlaylists.forEach { (name, tracks) ->
            val values = JSONArray(); tracks.forEach { values.put(it.toString()) }; json.put(name, values)
        }
        prefs.edit().putString("user_playlists", json.toString()).apply()
    }

    private fun promptCreatePlaylist() {
        val field = EditText(this).apply { hint = "Название плейлиста"; setSingleLine(true) }
        AlertDialog.Builder(this).setTitle("Новый плейлист").setMessage("Создай свою подборку").setView(field)
            .setNegativeButton("Отмена", null).setPositiveButton("Создать") { _, _ ->
                val name = field.text.toString().trim()
                if (name.isBlank()) return@setPositiveButton
                if (userPlaylists.containsKey(name)) { Toast.makeText(this, "Такой плейлист уже есть", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                userPlaylists[name] = mutableListOf(); activePlaylistName = name
                persistUserPlaylists(); showPlaylistPicker()
            }.show()
    }

    private fun showPlaylistPicker() {
        if (userPlaylists.isEmpty()) return
        val names = userPlaylists.keys.toTypedArray()
        AlertDialog.Builder(this).setTitle("ТВОИ ПЛЕЙЛИСТЫ").setItems(names) { _, which ->
            activePlaylistName = names[which]; renderLibraryTracks()
            Toast.makeText(this, "Открыт: ${names[which]}", Toast.LENGTH_SHORT).show()
        }.setNegativeButton("Закрыть", null).show()
    }

    private fun showAddToPlaylistDialog(uri: Uri) {
        if (userPlaylists.isEmpty()) {
            AlertDialog.Builder(this).setMessage("Сначала создай плейлист кнопкой «ПЛЕЙЛИСТ».")
                .setPositiveButton("Создать") { _, _ -> promptCreatePlaylist() }.setNegativeButton("Отмена", null).show()
            return
        }
        val names = userPlaylists.keys.toTypedArray()
        AlertDialog.Builder(this).setTitle("Добавить «${queryDisplayName(uri)}»").setItems(names) { _, which ->
            val target = userPlaylists[names[which]] ?: return@setItems
            if (!target.contains(uri)) { target.add(uri); persistUserPlaylists() }
            activePlaylistName = names[which]
            Toast.makeText(this, "Добавлено в ${names[which]}", Toast.LENGTH_SHORT).show()
        }.show()
    }

    private fun playbackQueue(): List<Uri> =
        activePlaylistName?.let { userPlaylists[it] }?.takeIf { it.isNotEmpty() } ?: playlist

    private fun playNextTrack() {
        val queue = playbackQueue()
        if (queue.isEmpty()) { playPause.setText(R.string.play); return }
        val current = audioUri
        val next = if (shuffleEnabled && queue.size > 1) queue.filter { it != current }.random() else {
            val index = queue.indexOf(current)
            if (index < 0) queue.first() else if (index < queue.lastIndex) queue[index + 1]
            else if (repeatMode == 2) queue.first() else { playPause.setText(R.string.play); savedPosition = 0; return }
        }
        audioUri = next; savedPosition = 0
        prefs.edit().putString("audio_uri", next.toString()).putInt("position", 0).putBoolean("was_playing", true).apply()
        prepareAudio(next, true); renderPlaylist(); renderLibraryTracks()
    }

    private fun renderLibraryTracks() {
        val list = libraryTrackList ?: return
        list.removeAllViews()
        if (libraryTab == "home") {
            fun heading(value: String) {
                list.addView(TextView(this).apply {
                    text = value; setTextColor(Color.rgb(151, 157, 145))
                    textSize = 10f; typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.16f
                    setPadding(dp(2), dp(19), 0, dp(9))
                })
            }
            fun card(title: String, subtitle: String, action: () -> Unit) {
                val view = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(15), dp(14), dp(15), dp(14))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.rgb(23, 25, 27)); cornerRadius = dp(17).toFloat()
                        setStroke(dp(1), Color.rgb(43, 46, 48))
                    }
                    isClickable = true; isFocusable = true; setOnClickListener { action() }
                }
                view.addView(TextView(this).apply {
                    text = title; setTextColor(Color.WHITE); textSize = 15f; typeface = Typeface.DEFAULT_BOLD
                })
                view.addView(TextView(this).apply {
                    text = subtitle; setTextColor(Color.rgb(145, 150, 151)); textSize = 10f; setPadding(0, dp(5), 0, 0)
                })
                list.addView(view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
            }
            list.addView(TextView(this).apply {
                text = "Слушай то, что\\nчувствуешь."
                setTextColor(Color.WHITE); textSize = 31f
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                setPadding(dp(1), dp(16), dp(1), dp(7))
            })
            list.addView(TextView(this).apply {
                text = "Твоя музыка — твои правила."
                setTextColor(Color.rgb(143, 148, 149)); textSize = 12f
                setPadding(dp(1), 0, 0, dp(12))
            })
            val featured = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(18))
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Color.rgb(48, 57, 37), Color.rgb(24, 29, 22))
                ).apply { cornerRadius = dp(20).toFloat() }
                isClickable = true
                setOnClickListener { if (audioUri != null) showPlayerScreen() else openPicker("audio/*", REQUEST_AUDIO) }
            }
            featured.addView(TextView(this).apply {
                text = "ТВОЯ МУЗЫКА"; setTextColor(Color.rgb(207, 245, 105))
                textSize = 9f; letterSpacing = 0.18f; typeface = Typeface.DEFAULT_BOLD
            })
            featured.addView(TextView(this).apply {
                text = audioUri?.let { queryDisplayName(it) } ?: "Начни со своего первого трека"
                setTextColor(Color.WHITE); textSize = 21f; typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(9), 0, dp(5)); maxLines = 2
            })
            featured.addView(TextView(this).apply {
                text = if (audioUri != null) "ПРОДОЛЖИТЬ СЛУШАТЬ  →" else "ИМПОРТИРОВАТЬ МУЗЫКУ  →"
                setTextColor(Color.rgb(207, 245, 105)); textSize = 10f; typeface = Typeface.DEFAULT_BOLD
            })
            list.addView(featured, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
            heading("ТВОЯ КОЛЛЕКЦИЯ")
            val quick = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val quickItems = listOf(
                "Избранное" to "${favoriteUris.size} треков",
                "Скачанные" to "${downloadedUris.size} офлайн",
                "Плейлисты" to "${userPlaylists.size} подборок"
            )
            quickItems.forEachIndexed { index, item ->
                val box = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(13), dp(14), dp(10), dp(14))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.rgb(23, 25, 27)); cornerRadius = dp(16).toFloat()
                        setStroke(dp(1), Color.rgb(43, 46, 48))
                    }
                    setOnClickListener {
                        when (index) {
                            0 -> { libraryTab = "library"; libraryCollectionFilter = "favorites"; renderLibraryTracks() }
                            1 -> { libraryTab = "library"; libraryCollectionFilter = "downloads"; renderLibraryTracks() }
                            else -> showPlaylistPicker()
                        }
                    }
                }
                box.addView(TextView(this).apply { text = item.first; setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD })
                box.addView(TextView(this).apply { text = item.second; setTextColor(Color.rgb(143, 148, 149)); textSize = 10f; setPadding(0, dp(4), 0, 0) })
                quick.addView(box, LinearLayout.LayoutParams(0, dp(78), 1f).apply { if (index == 0) rightMargin = dp(7) })
            }
            list.addView(quick)
            heading("НЕДАВНО ДОБАВЛЕНО")
            if (playlist.isEmpty() && externalMusicLinks.isEmpty()) {
                list.addView(TextView(this).apply {
                    text = "Здесь появятся твои треки. Добавь музыку с устройства, чтобы собрать коллекцию."
                    setTextColor(Color.rgb(143, 148, 149)); textSize = 12f
                    setPadding(dp(3), dp(5), dp(3), dp(20))
                })
            } else {
                playlist.takeLast(4).asReversed().forEach { uri ->
                    card(queryDisplayName(uri), "ЛОКАЛЬНЫЙ ТРЕК  ·  Нажми для воспроизведения") {
                        activePlaylistName = null; audioUri = uri; savedPosition = 0
                        prepareAudio(uri, true); showPlayerScreen()
                    }
                }
                externalMusicLinks.take(3).forEach { item ->
                    card(item.title, "${item.artist}  ·  ${item.source}") { openExternalMusicLink(item) }
                }
            }
            heading("ОТКРЫТЬ МУЗЫКУ")
            card("Поиск на музыкальных платформах", "Spotify · YouTube Music · Deezer · SoundCloud") {
                libraryTab = "search"; renderLibraryTracks()
            }
            return
        }
        if (libraryTab == "search") {
            list.addView(TextView(this).apply {
                text = "НАЙДИ СВОЙ СЛЕДУЮЩИЙ ТРЕК"; setTextColor(Color.WHITE); textSize = 22f
                typeface = Typeface.DEFAULT_BOLD; setPadding(dp(1), dp(18), 0, dp(8))
            })
            list.addView(TextView(this).apply {
                text = "Поиск откроется в выбранном музыкальном сервисе."
                setTextColor(Color.rgb(143, 148, 149)); textSize = 11f
            })
            val services = listOf("spotify" to "Spotify", "youtube_music" to "YouTube Music",
                "deezer" to "Deezer", "soundcloud" to "SoundCloud", "apple" to "Apple Music")
            services.forEach { (key, name) ->
                val row = TextView(this).apply {
                    text = "$name     ↗"; gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(16), 0, dp(16), 0); setTextColor(Color.WHITE)
                    textSize = 14f; typeface = Typeface.DEFAULT_BOLD
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.rgb(23, 25, 27)); cornerRadius = dp(15).toFloat()
                        setStroke(dp(1), Color.rgb(43, 46, 48))
                    }
                    setOnClickListener { openMusicSourceSearch(key) }
                }
                list.addView(row, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(8) })
            }
            val add = TextView(this).apply {
                text = "＋  Сохранить ссылку на трек"; gravity = android.view.Gravity.CENTER
                setTextColor(Color.rgb(207, 245, 105)); textSize = 12f
                typeface = Typeface.DEFAULT_BOLD; setPadding(dp(10), dp(14), dp(10), dp(14))
                setOnClickListener { showAddExternalMusicLink() }
            }
            list.addView(add)
            if (externalMusicLinks.isNotEmpty()) {
                list.addView(TextView(this).apply {
                    text = "СОХРАНЁННЫЕ ССЫЛКИ"; setTextColor(Color.rgb(151, 157, 145))
                    textSize = 10f; typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(2), dp(18), 0, dp(8))
                })
                externalMusicLinks.filter { (it.title + it.artist).contains(librarySearchQuery, true) }.forEach { item ->
                    val row = TextView(this).apply {
                        text = "${item.title}\n${item.artist} · ${item.source}"
                        setTextColor(Color.WHITE); textSize = 13f; setPadding(dp(14), dp(12), dp(14), dp(12))
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(Color.rgb(23, 25, 27)); cornerRadius = dp(14).toFloat()
                        }
                        setOnClickListener { openExternalMusicLink(item) }
                    }
                    list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
                }
            }
            return
        }
        if (libraryTab == "profile") {
            fun profileRow(title: String, detail: String, action: () -> Unit) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(15), dp(13), dp(15), dp(13))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.rgb(30, 20, 43)); cornerRadius = dp(15).toFloat()
                        setStroke(dp(1), Color.rgb(69, 49, 91))
                    }
                    setOnClickListener { action() }
                }
                row.addView(TextView(this).apply { text = title; setTextColor(Color.WHITE); textSize = 14f; typeface = Typeface.DEFAULT_BOLD })
                row.addView(TextView(this).apply { text = detail; setTextColor(Color.rgb(174, 158, 192)); textSize = 10f; setPadding(0, dp(3), 0, 0) })
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
            list.addView(TextView(this).apply {
                text = "ТВОЙ NEO"
                setTextColor(Color.WHITE); textSize = 25f; typeface = Typeface.DEFAULT_BOLD
                setPadding(0, dp(18), 0, dp(5))
            })
            list.addView(TextView(this).apply {
                text = "Личная музыкальная коллекция"
                setTextColor(Color.rgb(174, 158, 192)); textSize = 12f
            })
            profileRow("Звуковая студия", "Эквалайзер, бас, эффекты и скорость") { showVisualizerSettings() }
            profileRow("Управление плейлистами", "${userPlaylists.size} пользовательских списков") { showPlaylistPicker() }
            profileRow("Добавить музыку", "Импорт аудио с устройства") { openPicker("audio/*", REQUEST_AUDIO) }
            profileRow("Подключённые площадки", "Spotify, YouTube Music и другие") { libraryTab = "search"; renderLibraryTracks() }
            profileRow("Настройки плеера", "Обложка, тексты песен, визуализация") { showMainMenu(findViewById(R.id.menuButton)) }
            return
        }
        val sourceTracks = activePlaylistName?.let { userPlaylists[it] } ?: playlist
        val collectionTracks = when (libraryCollectionFilter) {
            "favorites" -> sourceTracks.filter { favoriteUris.contains(it.toString()) }
            "downloads" -> sourceTracks.filter { downloadedUris.contains(it.toString()) }
            else -> sourceTracks
        }
        val filtered = collectionTracks.filter { queryDisplayName(it).contains(librarySearchQuery, ignoreCase = true) }
        if (libraryTab == "library") {
            val filters = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            listOf("all" to "Все", "favorites" to "♥ Избранное", "downloads" to "↓ Скачанные").forEach { (key, label) ->
                val chip = libraryModeButton(label).apply {
                    setTextColor(if (libraryCollectionFilter == key) Color.rgb(207, 245, 105) else Color.rgb(150, 155, 150))
                    setOnClickListener { libraryCollectionFilter = key; activePlaylistName = null; renderLibraryTracks() }
                }
                filters.addView(chip, LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(5) })
            }
            list.addView(filters, LinearLayout.LayoutParams(-1, dp(42)).apply { bottomMargin = dp(10) })
            list.addView(TextView(this).apply {
                text = when (libraryCollectionFilter) { "favorites" -> "ИЗБРАННЫЕ ТРЕКИ"; "downloads" -> "СКАЧАННЫЕ ДЛЯ ОФЛАЙНА"; else -> "ВСЯ КОЛЛЕКЦИЯ" }
                setTextColor(Color.WHITE); textSize = 20f; typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(2), dp(8), 0, dp(10))
            })
        }
        val stats = (libraryOverlay as? LinearLayout)?.let { root ->
            (root.getChildAt(1) as? LinearLayout)?.let { hero -> hero.findViewWithTag<TextView>("library_stats") }
        }
        stats?.text = "LOCAL COLLECTION  •  ${playlist.size} TRACKS"
        val currentTitle = (libraryOverlay as? LinearLayout)?.findViewWithTag<TextView>("now_playing_title")
        currentTitle?.text = audioUri?.let { queryDisplayName(it) } ?: "Выбери свой первый трек"
        if (filtered.isEmpty() && externalMusicLinks.isEmpty()) {
            if (libraryTab == "library" && libraryCollectionFilter == "favorites") {
                list.addView(TextView(this).apply {
                    text = "Пока нет избранных треков.\nНажми ♥ рядом с треком или зажми его для действий."
                    gravity = android.view.Gravity.CENTER; setTextColor(Color.rgb(150, 155, 150))
                    textSize = 13f; setPadding(dp(20), dp(34), dp(20), dp(34))
                })
                return
            }
            if (libraryTab == "library" && libraryCollectionFilter == "downloads") {
                list.addView(TextView(this).apply {
                    text = "Здесь будут треки, сохранённые офлайн.\nЗажми трек и выбери «Сохранить офлайн»."
                    gravity = android.view.Gravity.CENTER; setTextColor(Color.rgb(150, 155, 150))
                    textSize = 13f; setPadding(dp(20), dp(34), dp(20), dp(34))
                })
                return
            }
            list.addView(TextView(this).apply {
                text = if (playlist.isEmpty()) "Твоя библиотека пока пуста\nДобавь музыку с устройства или ссылку из музыкального сервиса." else "По запросу ничего не найдено."
                gravity = android.view.Gravity.CENTER
                setTextColor(Color.rgb(150, 132, 171))
                textSize = 13f
                setPadding(dp(20), dp(34), dp(20), dp(34))
            })
            return
        }
        if (externalMusicLinks.isNotEmpty()) {
            list.addView(TextView(this).apply {
                text = "МУЗЫКА ИЗ СЕРВИСОВ  •  ${externalMusicLinks.size}"
                setTextColor(Color.rgb(190, 112, 255))
                textSize = 10f
                typeface = Typeface.DEFAULT_BOLD
                letterSpacing = 0.1f
                setPadding(dp(3), dp(12), 0, dp(7))
            })
            externalMusicLinks.filter {
                (it.title + " " + it.artist + " " + it.source).contains(librarySearchQuery, ignoreCase = true)
            }.forEach { item ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(13), dp(10), dp(13), dp(10))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.rgb(27, 18, 40))
                        cornerRadius = dp(15).toFloat()
                        setStroke(dp(1), Color.rgb(69, 49, 91))
                    }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { openExternalMusicLink(item) }
                    setOnLongClickListener {
                        AlertDialog.Builder(this@MainActivity)
                            .setItems(arrayOf("Открыть в сервисе", "Удалить из коллекции")) { _, which ->
                                if (which == 0) openExternalMusicLink(item)
                                else {
                                    externalMusicLinks.remove(item)
                                    persistExternalMusicLinks()
                                    renderLibraryTracks()
                                }
                            }.show()
                        true
                    }
                }
                row.addView(TextView(this).apply {
                    text = when (item.source) {
                        "Spotify" -> "♫"
                        "YouTube Music", "YouTube" -> "▶"
                        "Deezer" -> "D"
                        "SoundCloud" -> "☁"
                        "Apple Music" -> "♪"
                        else -> "↗"
                    }
                    gravity = android.view.Gravity.CENTER
                    textSize = 20f
                    setTextColor(Color.rgb(216, 174, 255))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(Color.rgb(42, 29, 58))
                        cornerRadius = dp(11).toFloat()
                    }
                }, LinearLayout.LayoutParams(dp(44), dp(44)))
                val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
                labels.addView(TextView(this).apply {
                    text = item.title
                    setTextColor(Color.rgb(248, 243, 255))
                    textSize = 13f
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                labels.addView(TextView(this).apply {
                    text = listOf(item.artist, item.source).filter { it.isNotBlank() }.joinToString("  •  ")
                    setTextColor(Color.rgb(174, 158, 192))
                    textSize = 10f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(TextView(this).apply {
                    text = "↗"
                    textSize = 18f
                    setTextColor(Color.rgb(190, 112, 255))
                })
                list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
            }
        }
        filtered.forEachIndexed { index, uri ->
            val selected = uri == audioUri
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(13), dp(10), dp(13), dp(10))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (selected) Color.rgb(24, 39, 35) else Color.rgb(24, 16, 35))
                    cornerRadius = dp(15).toFloat()
                    setStroke(dp(1), if (selected) Color.rgb(112, 145, 83) else Color.rgb(35, 47, 45))
                }
                isClickable = true
                isFocusable = true
                setOnLongClickListener { showTrackActions(uri); true }
                setOnClickListener {
                    activePlaylistName?.let { name -> if (userPlaylists[name]?.contains(uri) != true) activePlaylistName = null }
                    audioUri = uri
                    savedPosition = 0
                    resumeAfterPrepare = false
                    prefs.edit().putString("audio_uri", uri.toString()).putInt("position", 0).putBoolean("was_playing", false).apply()
                    prepareAudio(uri, true)
                    renderPlaylist()
                    renderLibraryTracks()
                    showPlayerScreen()
                }
            }
            val cover = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.rgb(34, 42, 29)); cornerRadius = dp(11).toFloat()
                }
                val artwork = loadTrackArtwork(uri)
                if (artwork != null) setImageBitmap(artwork)
                else setImageResource(android.R.drawable.ic_media_play)
                clipToOutline = true
            }
            row.addView(cover, LinearLayout.LayoutParams(dp(50), dp(50)))
            val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, dp(8), 0) }
            labels.addView(TextView(this).apply {
                text = queryDisplayName(uri).substringBeforeLast('.', queryDisplayName(uri))
                setTextColor(Color.rgb(241, 246, 239))
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            labels.addView(TextView(this).apply {
                text = if (selected) "СЕЙЧАС ИГРАЕТ" else trackArtist(uri)
                setTextColor(if (selected) Color.rgb(216, 174, 255) else Color.rgb(117, 137, 128))
                textSize = 8f
                letterSpacing = 0.06f
                setPadding(0, dp(3), 0, 0)
            })
            row.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(TextView(this).apply {
                text = if (favoriteUris.contains(uri.toString())) "♥" else "♡"
                textSize = 18f
                setTextColor(if (favoriteUris.contains(uri.toString())) Color.rgb(207, 245, 105) else Color.rgb(117, 121, 126))
                setPadding(dp(6), dp(4), dp(8), dp(4))
                setOnClickListener {
                    if (!favoriteUris.add(uri.toString())) favoriteUris.remove(uri.toString())
                    persistFavorites(); renderLibraryTracks()
                }
            })
            row.addView(TextView(this).apply {
                text = if (selected && player?.isPlaying == true) "Ⅱ" else "▶"
                textSize = 16f
                setTextColor(Color.rgb(190, 112, 255))
            })
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        }
    }

    private fun loadTrackArtwork(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            val bytes = retriever.embeddedPicture ?: return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun trackArtist(uri: Uri): String {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() } ?: "Локальная музыка"
        } catch (_: Exception) {
            "Локальная музыка"
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun prepareAudio(uri: Uri, autoPlay: Boolean) {
        releaseAudio(); prepared = false
        trackTitle.text = queryDisplayName(uri); timeText.text = "00:00 / -00:00"; seekBar.progress = 0
        val media = MediaPlayer(); player = media
        try {
            media.setDataSource(this, uri)
            media.setOnPreparedListener { ready ->
                if (player !== ready) return@setOnPreparedListener
                prepared = true; seekBar.max = ready.duration.coerceAtLeast(1)
                ready.seekTo(savedPosition.coerceIn(0, ready.duration.coerceAtLeast(0)))
                if (autoPlay) { ready.start(); playPause.setText(R.string.pause) } else playPause.setText(R.string.play)
                if (videoEnabled && videoUri != null) startVideo()
                attachBassBoost(); attachEqualizer(); attachSpatialEffects(); applyPlaybackSpeed(); attachVisualizer(); updateLyrics(ready.currentPosition, ready.duration); savePlaybackState()
            }
            media.setOnCompletionListener { completed ->
                if (player === completed) {
                    if (repeatMode == 1) { completed.seekTo(0); completed.start(); playPause.setText(R.string.pause) }
                    else playNextTrack()
                }
            }
            media.setOnErrorListener { _, what, extra -> prepared = false; playPause.setText(R.string.play); Toast.makeText(this, "Audio error: $what/$extra", Toast.LENGTH_LONG).show(); true }
            media.prepareAsync()
        } catch (error: Exception) {
            releaseAudio(); Toast.makeText(this, "Cannot open audio: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun attachBassBoost() {
        val media = player ?: return
        try {
            bassBoost?.release()
            bassBoost = BassBoost(0, media.audioSessionId).also {
                it.setStrength(prefs.getInt("bass_boost", 0).coerceIn(0, 1000).toShort())
                it.enabled = prefs.getInt("bass_boost", 0) > 0
            }
        } catch (_: Exception) { bassBoost = null }
    }

    private fun setBassBoost(value: Int) {
        prefs.edit().putInt("bass_boost", value).apply()
        try {
            if (bassBoost == null && prepared) attachBassBoost()
            bassBoost?.setStrength(value.coerceIn(0, 1000).toShort())
            bassBoost?.enabled = value > 0
        } catch (_: Exception) { }
    }

    private fun attachEqualizer() {
        val media = player ?: return
        try {
            equalizer?.release()
            equalizer = Equalizer(0, media.audioSessionId).also { eq ->
                eq.enabled = true
                for (band in 0 until eq.numberOfBands) {
                    val key = "eq_band_$band"
                    if (prefs.contains(key)) {
                        val range = eq.bandLevelRange
                        eq.setBandLevel(band.toShort(), (prefs.getInt(key, 0)
                            .coerceIn(range[0].toInt(), range[1].toInt())).toShort())
                    }
                }
            }
        } catch (_: Exception) { equalizer = null }
    }

    private fun attachSpatialEffects() {
        val media = player ?: return
        try {
            virtualizer?.release()
            virtualizer = Virtualizer(0, media.audioSessionId).also {
                it.setStrength(prefs.getInt("spatial_strength", 0).coerceIn(0, 1000).toShort())
                it.enabled = prefs.getInt("spatial_strength", 0) > 0
            }
        } catch (_: Exception) { virtualizer = null }
        try {
            presetReverb?.release()
            presetReverb = PresetReverb(0, media.audioSessionId).also {
                val level = prefs.getInt("reverb_level", 0).coerceIn(0, 1000)
                it.preset = when {
                    level < 100 -> PresetReverb.PRESET_NONE
                    level < 300 -> PresetReverb.PRESET_SMALLROOM
                    level < 500 -> PresetReverb.PRESET_MEDIUMROOM
                    level < 700 -> PresetReverb.PRESET_LARGEROOM
                    level < 850 -> PresetReverb.PRESET_MEDIUMHALL
                    else -> PresetReverb.PRESET_LARGEHALL
                }
                it.enabled = level > 0
            }
        } catch (_: Exception) { presetReverb = null }
    }

    private fun applyPlaybackSpeed() {
        val speed = (prefs.getInt("playback_speed", 100).coerceIn(50, 200) / 100f)
        try {
            player?.playbackParams = PlaybackParams().setSpeed(speed).setPitch(1f)
        } catch (_: Exception) { }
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
                override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) { if (fft != null) visualizerView.onFftData(fft) }
            }, Visualizer.getMaxCaptureRate() / 2, false, true)
            effect.enabled = true; visualizer = effect
        } catch (_: Exception) { releaseVisualizer() }
    }

    private fun requestAudioPermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_PERMISSION)
        else attachVisualizer()
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSION && grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) attachVisualizer()
    }
    private fun releaseVisualizer() { try { visualizer?.enabled = false; visualizer?.release() } catch (_: Exception) { }; visualizer = null }
    private fun releaseAudio() { releaseVisualizer(); try { bassBoost?.release() } catch (_: Exception) { }; bassBoost = null; try { equalizer?.release() } catch (_: Exception) { }; equalizer = null; try { virtualizer?.release() } catch (_: Exception) { }; virtualizer = null; try { presetReverb?.release() } catch (_: Exception) { }; presetReverb = null; try { player?.release() } catch (_: Exception) { }; player = null; prepared = false; visualizerView.clearVisualizer() }

    private fun startVideo() {
        val uri = videoUri ?: return
        if (!videoEnabled) return
        updateVideoVisibility()
        videoPrepared = false
        try {
            videoView.setVideoURI(uri)
            videoView.setOnPreparedListener { videoPlayer ->
                videoPrepared = true
                videoPlayer.isLooping = true
                videoPlayer.setVolume(0f, 0f)
                val audio = player
                if (prepared && audio != null) {
                    val position = runCatching { audio.currentPosition }.getOrDefault(0)
                    videoView.seekTo(position)
                    if (runCatching { audio.isPlaying }.getOrDefault(false)) videoView.start()
                }
            }
            videoView.setOnErrorListener { _, _, _ -> videoPrepared = false; Toast.makeText(this, "Не удалось открыть видео", Toast.LENGTH_SHORT).show(); true }
        } catch (_: Exception) { videoPrepared = false; Toast.makeText(this, "Не удалось открыть видео", Toast.LENGTH_SHORT).show() }
    }

    private fun syncVideoPosition(position: Int, audioPlaying: Boolean) {
        if (!videoEnabled || !videoPrepared) return
        if (audioPlaying && !videoView.isPlaying) videoView.start()
        if (!audioPlaying && videoView.isPlaying) videoView.pause()
        if (kotlin.math.abs(videoView.currentPosition - position) > 900) videoView.seekTo(position)
    }

    private fun loadLyrics(raw: String) {
        lyricsLines.clear()
        lyricTimesMs.clear()
        val timed = mutableListOf<Pair<Long, String>>()
        val pattern = Regex("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?]")
        raw.lineSequence().forEach { line ->
            val matches = pattern.findAll(line).toList()
            if (matches.isNotEmpty()) {
                val lyric = pattern.replace(line, "").trim()
                if (lyric.isNotEmpty()) matches.forEach { match ->
                    val minutes = match.groupValues[1].toLong()
                    val seconds = match.groupValues[2].toLong()
                    val fraction = match.groupValues[3].padEnd(3, '0').take(3).toLongOrNull() ?: 0L
                    timed.add((minutes * 60_000L + seconds * 1000L + fraction) to lyric)
                }
            } else if (line.isNotBlank() && !line.trim().startsWith("[")) {
                timed.add(-1L to line.trim())
            }
        }
        lyricsAreTimed = timed.isNotEmpty() && timed.all { it.first >= 0L }
        if (lyricsAreTimed) {
            timed.sortedBy { it.first }.forEach { lyricTimesMs.add(it.first); lyricsLines.add(it.second) }
        } else {
            lyricsLines.addAll(raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("[") })
        }
        updateLyrics(player?.currentPosition ?: 0, player?.duration ?: 0)
    }

    private fun updateLyrics(position: Int, duration: Int) {
        if (lyricsLines.isEmpty()) {
            lyricsText.gravity = android.view.Gravity.CENTER
            lyricsText.text = "Добавь текст песни (.lrc для точной синхронизации)"
            return
        }
        var current = 0
        if (lyricsAreTimed) {
            for (i in lyricTimesMs.indices) if (position.toLong() >= lyricTimesMs[i]) current = i else break
        } else if (duration > 0) {
            current = ((position.toLong().coerceAtLeast(0) * lyricsLines.size) / duration)
                .toInt().coerceIn(0, lyricsLines.lastIndex)
        }
        lyricsText.gravity = android.view.Gravity.CENTER
        val display = SpannableStringBuilder()
        fun appendLine(index: Int, color: Int, active: Boolean) {
            if (index !in lyricsLines.indices) return
            val start = display.length
            display.append(lyricsLines[index])
            val end = display.length
            display.setSpan(ForegroundColorSpan(color), start, end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
            display.setSpan(RelativeSizeSpan(if (active) 1.18f else 0.88f), start, end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (active) display.setSpan(StyleSpan(Typeface.BOLD), start, end, SpannableStringBuilder.SPAN_EXCLUSIVE_EXCLUSIVE)
            display.append("\n\n")
        }
        appendLine(current - 1, 0x667F718B, false)
        appendLine(current, Color.WHITE, true)
        appendLine(current + 1, 0x667F718B, false)
        lyricsText.text = display
    }
    private fun updateVideoVisibility() { videoView.visibility = if (videoEnabled) View.VISIBLE else View.GONE; toggleVideo.setText(if (videoEnabled) R.string.video_on else R.string.video_off) }

    private fun restorePreferences() {
        videoEnabled = prefs.getBoolean("video_enabled", false)
        val bg = prefs.getInt("background", 0xFF080D1B.toInt())
        rootLayout.setBackgroundColor(bg); visualizerView.setBackgroundTint(bg)
        visualizerView.setSensitivity(prefs.getInt("bass_sensitivity", 100) / 100f)
        visualizerView.setGlow(prefs.getInt("glow", 100) / 100f)
        artworkUri = prefs.getString("art_uri", null)?.let { Uri.parse(it) }
        artworkUri?.let { avatar.setImageURI(it) }
        avatarX = prefs.getFloat("avatar_x", -1f); avatarY = prefs.getFloat("avatar_y", -1f)
        avatar.post {
            if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && avatarX >= 0f && avatarY >= 0f) {
                val parent = avatar.parent as? View
                if (parent != null) { avatar.x = avatarX.coerceIn(0f, (parent.width - avatar.width).coerceAtLeast(0).toFloat()); avatar.y = avatarY.coerceIn(0f, (parent.height - avatar.height).coerceAtLeast(0).toFloat()) }
            }
        }
        updateVideoVisibility()
    }

    private fun setupAvatarDrag() {
        if (resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return
        var downX = 0f; var downY = 0f; var originX = 0f; var originY = 0f
        avatar.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { downX = event.rawX; downY = event.rawY; originX = view.x; originY = view.y; true }
                MotionEvent.ACTION_MOVE -> { val p = view.parent as? View; if (p != null) { view.x = (originX + event.rawX - downX).coerceIn(0f, (p.width-view.width).coerceAtLeast(0).toFloat()); view.y = (originY + event.rawY - downY).coerceIn(0f, (p.height-view.height).coerceAtLeast(0).toFloat()) }; true }
                MotionEvent.ACTION_UP -> { avatarX=view.x; avatarY=view.y; prefs.edit().putFloat("avatar_x",avatarX).putFloat("avatar_y",avatarY).apply(); true }
                else -> false
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        var name = uri.lastPathSegment ?: getString(R.string.no_track); var cursor: Cursor? = null
        try { cursor = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null); if (cursor != null && cursor.moveToFirst()) { val i=cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i>=0) name=cursor.getString(i) ?: name } }
        catch (_: Exception) { } finally { cursor?.close() }
        return name
    }
    private fun formatTime(ms: Int): String { val s=ms.coerceAtLeast(0)/1000; return "%02d:%02d".format(s/60,s%60) }
    private fun savePlaybackState() {
        val media=player; var pos=savedPosition; var playing=resumeAfterPrepare
        if (media != null && prepared) try { pos=media.currentPosition; playing=media.isPlaying } catch (_: IllegalStateException) { }
        savedPosition=pos; resumeAfterPrepare=playing
        prefs.edit().putInt("position",pos).putBoolean("was_playing",playing).apply()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        savePlaybackState(); outState.putString("audio_uri",audioUri?.toString()); outState.putString("video_uri",videoUri?.toString()); outState.putString("art_uri",artworkUri?.toString()); outState.putInt("position",savedPosition); outState.putBoolean("was_playing",resumeAfterPrepare); super.onSaveInstanceState(outState)
    }
    override fun onBackPressed() {
        if (libraryOverlay?.visibility != View.VISIBLE) { showLibraryScreen(); return }
        super.onBackPressed()
    }
    override fun onConfigurationChanged(newConfig: Configuration) { savePlaybackState(); super.onConfigurationChanged(newConfig); recreate() }
    override fun onPause() { savePlaybackState(); super.onPause() }
    override fun onDestroy() { handler.removeCallbacks(progressTask); try { videoView.stopPlayback(); videoPrepared = false } catch (_: Exception) { }; releaseAudio(); super.onDestroy() }

    companion object {
        private const val REQUEST_AUDIO=1001; private const val REQUEST_VIDEO=1002; private const val REQUEST_PERMISSION=1003; private const val REQUEST_ART=1004; private const val REQUEST_LYRICS=1005; private const val REQUEST_SAVE_LRC=1006
    }
}
