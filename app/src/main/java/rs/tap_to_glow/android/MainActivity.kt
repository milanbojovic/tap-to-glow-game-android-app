package rs.tap_to_glow.android

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import rs.tap_to_glow.android.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {
    private val idleHandler = Handler(Looper.getMainLooper())
    private val showScreensaverRunnable = Runnable { openScreensaver() }
    private val adminMenuRunnable = Runnable { showAdminMenu() }
    private lateinit var binding: ActivityMainBinding
    private var exoPlayer: ExoPlayer? = null
    private var isScreensaverActive = false
    private var videoItems: List<MediaItem> = emptyList()

    private val folderPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri == null) {
                return@registerForActivityResult
            }

            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            contentResolver.takePersistableUriPermission(uri, flags)
            preferences.edit()
                .putString(Keys.videoFolderUri, uri.toString())
                .putBoolean(Keys.videoFolderSelectionSkipped, false)
                .apply()
            loadVideoPlaylist()
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyFullscreenMode()

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler(
                "/assets/",
                WebViewAssetLoader.AssetsPathHandler(this)
            )
            .build()

        binding.webView.apply {
            setBackgroundColor(Color.WHITE)
            overScrollMode = WebView.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            isLongClickable = true

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = false
                allowFileAccess = false
                allowContentAccess = false
            }

            webViewClient = object : WebViewClientCompat() {
                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest
                ) = assetLoader.shouldInterceptRequest(request.url)
            }

            loadUrl(Urls.game)
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        if (!isScreensaverActive) {
                            idleHandler.postDelayed(adminMenuRunnable, Timeouts.adminLongPressDelayMs)
                        }
                    }
                    MotionEvent.ACTION_UP,
                    MotionEvent.ACTION_CANCEL -> {
                        idleHandler.removeCallbacks(adminMenuRunnable)
                    }
                }
                false
            }
        }

        binding.playerView.useController = false
        binding.playerView.controllerAutoShow = false
        binding.playerView.controllerHideOnTouch = true
        binding.playerView.setOnClickListener { openGame() }

        ensureVideoFolderSelected()
        resetIdleTimer()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (isScreensaverActive) {
                openGame()
                return true
            }
            resetIdleTimer()
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onResume() {
        super.onResume()
        applyFullscreenMode()
        resetIdleTimer()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyFullscreenMode()
        }
    }

    override fun onPause() {
        idleHandler.removeCallbacks(showScreensaverRunnable)
        idleHandler.removeCallbacks(adminMenuRunnable)
        exoPlayer?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }

    private fun openGame() {
        isScreensaverActive = false
        binding.playerView.visibility = View.GONE
        exoPlayer?.pause()
        binding.webView.loadUrl(Urls.game)
        resetIdleTimer()
    }

    private fun openScreensaver() {
        if (videoItems.isEmpty()) {
            return
        }

        isScreensaverActive = true
        binding.playerView.visibility = View.VISIBLE
        ensurePlayer()
        exoPlayer?.let { player ->
            player.setMediaItems(videoItems, /* resetPosition = */ true)
            player.prepare()
            player.playWhenReady = true
        }
    }

    private fun resetIdleTimer() {
        idleHandler.removeCallbacks(showScreensaverRunnable)
        if (!isScreensaverActive) {
            idleHandler.postDelayed(showScreensaverRunnable, getScreensaverDelayMs())
        }
    }

    private fun applyFullscreenMode() {
        window.decorView.systemUiVisibility = ViewFlags.fullscreenFlags
    }

    private fun ensureVideoFolderSelected() {
        val uriString = preferences.getString(Keys.videoFolderUri, null)
        val selectionSkipped = preferences.getBoolean(Keys.videoFolderSelectionSkipped, false)
        if (uriString.isNullOrBlank()) {
            if (!selectionSkipped) {
                showVideoFolderPickerDialog()
            }
            return
        }

        loadVideoPlaylist()
    }

    private fun loadVideoPlaylist() {
        val uriString = preferences.getString(Keys.videoFolderUri, null) ?: return
        val folderUri = Uri.parse(uriString)
        val folder = DocumentFile.fromTreeUri(this, folderUri)

        val playlist = folder
            ?.listFiles()
            ?.asSequence()
            ?.filter { it.isFile }
            ?.filter { it.name?.substringAfterLast('.', "")?.lowercase() in SupportedVideoExtensions.all }
            ?.sortedBy { it.name?.lowercase() ?: "" }
            ?.map { MediaItem.fromUri(it.uri) }
            ?.toList()
            .orEmpty()

        videoItems = playlist

        if (playlist.isEmpty()) {
            Toast.makeText(this, "Nema video fajlova u izabranom folderu.", Toast.LENGTH_LONG).show()
        }
    }

    private fun ensurePlayer() {
        if (exoPlayer != null) return

        exoPlayer = ExoPlayer.Builder(this).build().also { player ->
            player.repeatMode = Player.REPEAT_MODE_ALL
            binding.playerView.player = player
        }
    }

    private val preferences by lazy {
        getSharedPreferences("tap_to_glow_prefs", MODE_PRIVATE)
    }

    private fun showVideoFolderPickerDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.video_folder_dialog_title)
            .setMessage(R.string.video_folder_dialog_message)
            .setCancelable(false)
            .setPositiveButton(R.string.video_folder_dialog_confirm) { _, _ ->
                folderPickerLauncher.launch(null)
            }
            .setNegativeButton(R.string.video_folder_dialog_skip) { _, _ ->
                preferences.edit()
                    .putBoolean(Keys.videoFolderSelectionSkipped, true)
                    .remove(Keys.videoFolderUri)
                    .apply()
                videoItems = emptyList()
            }
            .show()
    }

    private fun showAdminMenu() {
        val screensaverEnabled = !preferences.getBoolean(Keys.videoFolderSelectionSkipped, false)
        val options = arrayOf(
            getString(R.string.admin_change_folder),
            if (screensaverEnabled) getString(R.string.admin_disable_screensaver) else getString(R.string.admin_enable_screensaver),
            getString(R.string.admin_change_timeout, getScreensaverDelayMs() / 1000)
        )

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_menu_title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        preferences.edit().putBoolean(Keys.videoFolderSelectionSkipped, false).apply()
                        showVideoFolderPickerDialog()
                    }
                    1 -> {
                        if (screensaverEnabled) {
                            preferences.edit()
                                .putBoolean(Keys.videoFolderSelectionSkipped, true)
                                .apply()
                            videoItems = emptyList()
                            openGame()
                        } else {
                            preferences.edit().putBoolean(Keys.videoFolderSelectionSkipped, false).apply()
                            ensureVideoFolderSelected()
                        }
                    }
                    2 -> showTimeoutPickerDialog()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showTimeoutPickerDialog() {
        val timeoutValuesSeconds = intArrayOf(30, 60, 120, 300, 600)
        val options = timeoutValuesSeconds.map { getString(R.string.admin_timeout_option, it) }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle(R.string.admin_timeout_title)
            .setItems(options) { _, which ->
                preferences.edit()
                    .putLong(Keys.screensaverDelayMs, timeoutValuesSeconds[which] * 1000L)
                    .apply()
                resetIdleTimer()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun getScreensaverDelayMs(): Long {
        return preferences.getLong(Keys.screensaverDelayMs, Timeouts.defaultScreensaverDelayMs)
    }
}

private object Urls {
    const val game = "https://appassets.androidplatform.net/assets/web/index.html"
}

private object Timeouts {
    const val adminLongPressDelayMs = 5_000L
    const val defaultScreensaverDelayMs = 300_000L
}

private object Keys {
    const val videoFolderUri = "video_folder_uri"
    const val videoFolderSelectionSkipped = "video_folder_selection_skipped"
    const val screensaverDelayMs = "screensaver_delay_ms"
}

private object SupportedVideoExtensions {
    val all = setOf("mp4", "mov", "m4v", "webm")
}

private object ViewFlags {
    const val fullscreenFlags =
        android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
            android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or
            android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
}
