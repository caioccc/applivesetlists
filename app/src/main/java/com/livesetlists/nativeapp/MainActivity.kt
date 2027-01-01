package com.livesetlists.nativeapp

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.content.res.ColorStateList
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONObject

/** Duas telas: setlists sincronizadas e player de palco. */
class MainActivity : AppCompatActivity() {
    private lateinit var db: LocalDb
    private lateinit var setlistsScreen: SetlistsScreen
    private lateinit var liveScreen: LiveScreen
    private lateinit var navigation: LinearLayout
    private lateinit var rootView: LinearLayout
    private val navigationItems = mutableListOf<TextView>()
    private var immersive = false

    private val scanLauncher = registerForActivityResult(ScanContract()) { result ->
        result.contents?.let { handlePairingPayload(it) }
    }

    override fun onCreate(state: Bundle?) {
        installSplashScreen()
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(state)
        db = LocalDb(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 4104)
        }
        buildUi()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (liveScreen.visibility == View.VISIBLE) showLive(false) else moveTaskToBack(true)
            }
        })
        val lastSetlist = preferences().getLong(KEY_SETLIST, 0L)
        if (lastSetlist > 0L) liveScreen.openSetlist(lastSetlist)
        showLive(state?.getBoolean(KEY_LIVE) == true)
    }

    private fun preferences() = getSharedPreferences("player", MODE_PRIVATE)

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
        }
        val host = FrameLayout(this)
        setlistsScreen = SetlistsScreen(this, db, onSync = { showSyncDialog() }, onOpen = { openSetlist(it.id) })
        liveScreen = LiveScreen(this, db, onExit = { showLive(false) })
        host.addView(setlistsScreen, FrameLayout.LayoutParams(-1, -1))
        host.addView(liveScreen, FrameLayout.LayoutParams(-1, -1))
        root.addView(host, LinearLayout.LayoutParams(-1, 0, 1f))

        navigation = LinearLayout(this).apply { setBackgroundColor(Palette.SURFACE) }
        listOf("≡♫\nSetlists", "((•))\nAo Vivo").forEachIndexed { index, label ->
            val item = text(label, 13f, bold = true).apply {
                gravity = Gravity.CENTER
                maxLines = 2
                clickable(this) {
                    if (index == 0) {
                        showLive(false)
                    } else {
                        val last = preferences().getLong(KEY_SETLIST, 0L)
                        openSetlist(if (last > 0L) last else db.setlists().firstOrNull()?.id ?: 0L)
                    }
                }
            }
            navigationItems += item
            navigation.addView(item, LinearLayout.LayoutParams(0, dp(60f), 1f))
        }
        root.addView(navigation)
        rootView = root
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            if (immersive) {
                view.setPadding(0, 0, 0, 0)
            } else {
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            }
            insets
        }
    }

    private fun openSetlist(id: Long) {
        if (id > 0L && liveScreen.openSetlist(id)) {
            preferences().edit().putLong(KEY_SETLIST, id).apply()
            showLive(true)
        } else {
            toast("Sincronize uma setlist com músicas para abrir o player.")
        }
    }

    private fun showLive(live: Boolean) {
        liveScreen.visibility = if (live) View.VISIBLE else View.GONE
        setlistsScreen.visibility = if (live) View.GONE else View.VISIBLE
        navigation.visibility = if (live) View.GONE else View.VISIBLE
        navigationItems.forEachIndexed { index, item ->
            item.setTextColor(if ((index == 1) == live) Palette.ACCENT else Palette.MUTED)
        }
        applyImmersive(live)
    }

    /** No Player de Palco esconde status, navegação e taskbar; um deslize na borda mostra por instantes. */
    private fun applyImmersive(enabled: Boolean) {
        val changed = immersive != enabled
        immersive = enabled
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (enabled) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
        if (changed && ::rootView.isInitialized) ViewCompat.requestApplyInsets(rootView)
    }

    override fun onResume() {
        super.onResume()
        if (::liveScreen.isInitialized) applyImmersive(liveScreen.visibility == View.VISIBLE)
    }

    // Diálogos e troca de apps podem trazer as barras de volta; ao recuperar o foco elas voltam a sumir.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && ::liveScreen.isInitialized) applyImmersive(liveScreen.visibility == View.VISIBLE)
    }

    private fun showSyncDialog() {
        val pairing = SyncPrefs.load(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(8f), dp(20f), dp(4f))
        }
        val status = TextView(this).apply {
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            text = if (pairing == null) {
                "Ainda não pareado. Escaneie o QR exibido no desktop."
            } else {
                "Pareado com ${pairing.desktop.ifBlank { "desktop" }}.\nÚltima sincronização: ${formatSyncDate(pairing.lastSync)}"
            }
        }
        val url = EditText(this).apply {
            hint = "http://192.168.x.x:8766"
            setText(pairing?.url.orEmpty())
            setTextColor(Palette.TEXT)
            setSingleLine()
        }
        val token = EditText(this).apply {
            hint = "Token do desktop"
            setText(pairing?.token.orEmpty())
            setTextColor(Palette.TEXT)
            setSingleLine()
        }
        val scan = accentButton("Escanear QR code") { }
        var dialog: AlertDialog? = null
        scan.setOnClickListener {
            dialog?.dismiss()
            scanLauncher.launch(
                ScanOptions().apply {
                    setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                    setPrompt("Aponte para o QR exibido no desktop")
                    setBeepEnabled(false)
                    setOrientationLocked(false)
                    setBarcodeImageEnabled(false)
                }
            )
        }
        val save = actionButton("Salvar pareamento") {
            if (savePairing(url.text.toString(), token.text.toString())) {
                status.text = "Pareamento salvo."
            }
        }
        layout.addView(status)
        layout.addView(scan)
        layout.addView(url)
        layout.addView(token)
        layout.addView(save)
        dialog = AlertDialog.Builder(this)
            .setTitle("Sincronizar com desktop")
            .setView(ScrollView(this).apply { addView(layout) })
            .setPositiveButton("Sincronizar") { _, _ ->
                if (savePairing(url.text.toString(), token.text.toString())) launchSync()
            }
            .setNeutralButton("Desvincular") { _, _ ->
                SyncPrefs.clear(this)
                toast("Pareamento removido")
                setlistsScreen.refresh()
            }
            .setNegativeButton("Fechar", null)
            .create()
        dialog.show()
    }

    private fun savePairing(rawUrl: String, rawToken: String): Boolean {
        var url = rawUrl.trim()
        val token = rawToken.trim()
        if (url.isBlank() || token.isBlank()) {
            toast("Informe a URL e o token do desktop.")
            return false
        }
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            url = "http://$url"
        }
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
            toast("URL inválida.")
            return false
        }
        val previous = SyncPrefs.load(this)
        SyncPrefs.save(this, url, token, previous?.desktop.orEmpty(), previous?.desktopId.orEmpty())
        return true
    }

    private fun handlePairingPayload(raw: String) {
        try {
            val payload = JSONObject(raw)
            if (payload.optInt("v", 0) != 1) throw IllegalStateException("Versão do QR incompatível.")
            val url = payload.optString("url").trim()
            val token = payload.optString("token").trim()
            if (url.isBlank() || token.isBlank()) throw IllegalStateException("QR code sem URL ou token.")
            val desktop = payload.optString("desktop", "desktop")
            val desktopId = payload.optString("id", "")
            SyncPrefs.save(this, url, token, desktop, desktopId)
            toast("Pareado com $desktop")
            showSyncDialog()
        } catch (error: Exception) {
            toast("QR code inválido: ${error.message}")
        }
    }

    private fun launchSync() {
        if (SyncPrefs.load(this) == null) {
            toast("Configure o pareamento com o desktop primeiro.")
            return
        }
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .addTag(SYNC_WORK)
            .build()
        val manager = WorkManager.getInstance(this)
        manager.enqueueUniqueWork(SYNC_WORK, ExistingWorkPolicy.REPLACE, request)
        toast("Sincronização iniciada. Acompanhe a notificação.")
        setlistsScreen.refresh(syncing = true)
        manager.getWorkInfoByIdLiveData(request.id).observe(this) { info ->
            when (info?.state) {
                WorkInfo.State.SUCCEEDED -> {
                    val songs = info.outputData.getInt(SyncWorker.KEY_SONGS, 0)
                    val setlists = info.outputData.getInt(SyncWorker.KEY_SETLISTS, 0)
                    val downloads = info.outputData.getInt(SyncWorker.KEY_DOWNLOADS, 0)
                    val withoutAudio = info.outputData.getInt(SyncWorker.KEY_WITHOUT_AUDIO, 0)
                    setlistsScreen.refresh()
                    liveScreen.refresh()
                    val extra = if (withoutAudio > 0) " • $withoutAudio sem MP3" else ""
                    toast("Sincronizado: $songs músicas, $setlists setlists, $downloads downloads$extra")
                }
                WorkInfo.State.FAILED -> {
                    val error = info.outputData.getString(SyncWorker.KEY_ERROR) ?: "erro desconhecido"
                    setlistsScreen.refresh()
                    toast("Falha na sincronização: $error")
                }
                else -> Unit
            }
        }
    }

    private fun formatSyncDate(value: Long): String {
        if (value <= 0L) return "nunca"
        return java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", java.util.Locale.getDefault()).format(java.util.Date(value))
    }

    private fun actionButton(text: String, action: (Button) -> Unit): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(Palette.TEXT)
        backgroundTintList = ColorStateList.valueOf(Palette.SURFACE_SOFT)
        setOnClickListener { action(this) }
    }

    private fun accentButton(text: String, action: (Button) -> Unit): Button = actionButton(text, action).apply {
        setTextColor(Palette.BG)
        backgroundTintList = ColorStateList.valueOf(Palette.ACCENT)
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(KEY_LIVE, liveScreen.visibility == View.VISIBLE)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        liveScreen.release()
        db.close()
        super.onDestroy()
    }

    companion object {
        private const val KEY_LIVE = "showing_live"
        private const val KEY_SETLIST = "setlist_id"
        private const val SYNC_WORK = "library-sync"
    }
}
