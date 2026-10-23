package com.livesetlists.nativeapp

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    private lateinit var db: LocalDb
    private val executor = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val tabs = mutableMapOf<String, LinearLayout>()
    private lateinit var contentHost: FrameLayout
    private lateinit var navigation: BottomNavigationView
    private var liveScreen: LiveScreen? = null
    private var syncingNavigation = false
    private var currentTab = "Buscar"

    private val importRequest = 4101
    private val exportMarkersRequest = 4102
    private val importMarkersRequest = 4103
    private val notificationRequest = 4104

    private val scanLauncher = registerForActivityResult(ScanContract()) { result ->
        result.contents?.let { handlePairingPayload(it) }
    }

    override fun onCreate(state: Bundle?) {
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        super.onCreate(state)
        currentTab = state?.getString(KEY_TAB) ?: "Buscar"
        db = LocalDb(this)
        try {
            YoutubeDL.getInstance().init(this)
            FFmpeg.getInstance().init(this)
        } catch (error: Exception) {
            toast("Inicialização do downloader falhou: ${error.message}")
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        requestNotificationPermission()
        showApp()
    }

    private fun showApp() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Palette.BG)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(8f), dp(16f), dp(6f))
        }
        val brandColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brandColumn.addView(TextView(this).apply {
            text = "LIVE SETLISTS"
            setTextColor(Palette.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            letterSpacing = 0.12f
            includeFontPadding = false
        })
        brandColumn.addView(TextView(this).apply {
            text = "CONTROLE DE PALCO • MD"
            setTextColor(Palette.MUTED)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            letterSpacing = 0.16f
            includeFontPadding = false
        })
        header.addView(brandColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        contentHost = FrameLayout(this)
        root.addView(contentHost, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        navigation = BottomNavigationView(this).apply {
            inflateMenu(R.menu.bottom_nav)
            setBackgroundColor(Palette.SURFACE)
            itemIconTintList = stateList(Palette.ACCENT, Palette.MUTED)
            itemTextColor = stateList(Palette.ACCENT, Palette.MUTED)
            itemRippleColor = ColorStateList.valueOf(0x3300BFA5)
            labelVisibilityMode = BottomNavigationView.LABEL_VISIBILITY_LABELED
            isSaveEnabled = false
            isSaveFromParentEnabled = false
        }
        root.addView(navigation, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }

        val names = listOf("Buscar", "Biblioteca", "Marcadores", "Setlists", "Ao Vivo")
        names.forEach { name ->
            val panel = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            }
            tabs[name] = panel
            contentHost.addView(panel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        buildSearch(tabs.getValue("Buscar"))
        buildLibrary(tabs.getValue("Biblioteca"))
        buildMarkers(tabs.getValue("Marcadores"))
        buildSetlists(tabs.getValue("Setlists"))

        val livePanel = tabs.getValue("Ao Vivo")
        livePanel.setPadding(0, 0, 0, 0)
        val screen = LiveScreen(this, db)
        liveScreen = screen
        livePanel.addView(screen, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))

        navigation.setOnItemSelectedListener { item ->
            val name = when (item.itemId) {
                R.id.nav_search -> "Buscar"
                R.id.nav_library -> "Biblioteca"
                R.id.nav_markers -> "Marcadores"
                R.id.nav_setlists -> "Setlists"
                else -> "Ao Vivo"
            }
            if (!syncingNavigation) selectTab(name)
            true
        }
        selectTab(currentTab)
    }

    private fun selectTab(name: String) {
        currentTab = name
        tabs.forEach { (key, view) -> view.visibility = if (key == name) View.VISIBLE else View.GONE }
        when (name) {
            "Biblioteca" -> buildLibrary(tabs.getValue(name))
            "Marcadores" -> buildMarkers(tabs.getValue(name))
            "Setlists" -> buildSetlists(tabs.getValue(name))
            "Ao Vivo" -> liveScreen?.refresh()
        }
        val id = when (name) {
            "Buscar" -> R.id.nav_search
            "Biblioteca" -> R.id.nav_library
            "Marcadores" -> R.id.nav_markers
            "Setlists" -> R.id.nav_setlists
            else -> R.id.nav_live
        }
        if (navigation.selectedItemId != id) {
            syncingNavigation = true
            navigation.selectedItemId = id
            syncingNavigation = false
        }
    }

    private fun buildSearch(panel: LinearLayout) {
        panel.removeAllViews()
        panel.addView(sectionTitle("Buscar músicas"))
        val query = EditText(this).apply {
            hint = "Artista ou música"
            setSingleLine(true)
            setTextColor(Palette.TEXT)
            setHintTextColor(Palette.MUTED)
        }
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val button = accentButton("Buscar 50 resultados") {
            if (query.text.length < 2) return@accentButton
            it.isEnabled = false
            executor.execute {
                try {
                    val found = YouTubeSearch().search(query.text.toString())
                    main.post { renderSearchResults(results, found); it.isEnabled = true }
                } catch (error: Exception) {
                    main.post { it.isEnabled = true; toast("Busca falhou: ${error.message}") }
                }
            }
        }
        panel.addView(query)
        panel.addView(button)
        panel.addView(ScrollView(this).apply { addView(results) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun renderSearchResults(container: LinearLayout, items: List<SearchItem>) {
        container.removeAllViews()
        val selected = mutableSetOf<SearchItem>()
        items.forEach { item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8f), dp(7f), dp(8f), dp(7f))
                background = rounded(Palette.SURFACE, 12f, Palette.BORDER, 1f)
            }
            val check = CheckBox(this).apply {
                buttonTintList = stateList(Palette.ACCENT, Palette.MUTED)
                setOnCheckedChangeListener { _, checked -> if (checked) selected.add(item) else selected.remove(item) }
            }
            val info = TextView(this).apply {
                text = "${item.title}\n${item.channel}  ${item.duration?.let { formatMs(it * 1000L) } ?: "--:--"}"
                setTextColor(Palette.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            }
            row.addView(check)
            row.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            container.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(6f)
            })
        }
        val download = accentButton("Baixar selecionados") { button ->
            if (selected.isEmpty()) return@accentButton
            button.isEnabled = false
            enqueueNativeDownload(selected.toList(), button)
        }
        container.addView(download, 0)
    }

    private fun enqueueNativeDownload(items: List<SearchItem>, button: Button) {
        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setConstraints(DownloadWorker.constraints())
            .setInputData(workDataOf(DownloadWorker.KEY_ITEMS to DownloadWorker.encodeItems(items)))
            .build()
        val manager = WorkManager.getInstance(this)
        manager.enqueue(request)
        manager.getWorkInfoByIdLiveData(request.id).observe(this) { info ->
            when (info?.state) {
                WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING -> {
                    val completed = info.progress.getInt(DownloadWorker.KEY_COMPLETED, 0)
                    val total = info.progress.getInt(DownloadWorker.KEY_TOTAL, items.size)
                    button.text = "Download: $completed/$total"
                }
                WorkInfo.State.SUCCEEDED -> {
                    importDownloadedItems(items)
                    button.text = "Baixar selecionados"
                    button.isEnabled = true
                    toast("Músicas adicionadas à biblioteca")
                    liveScreen?.refresh()
                }
                WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> {
                    button.text = "Baixar selecionados"
                    button.isEnabled = true
                    toast(info.outputData.getString(DownloadWorker.KEY_ERROR) ?: "Download não concluído.")
                }
                else -> Unit
            }
        }
    }

    private fun importDownloadedItems(items: List<SearchItem>) {
        val directory = File(getExternalFilesDir(null), "music")
        items.forEach { item ->
            directory.listFiles()
                ?.filter { it.isFile && it.name.contains("[${item.id}]") && it.extension.equals("mp3", true) }
                ?.maxByOrNull { it.lastModified() }
                ?.let { db.importSong(it.absolutePath, item.title, item.duration?.times(1000L) ?: durationOf(it.absolutePath)) }
        }
    }

    private fun buildLibrary(panel: LinearLayout) {
        panel.removeAllViews()
        panel.addView(sectionTitle("Biblioteca local"))
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(actionButton("Importar MP3") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "audio/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                addCategory(Intent.CATEGORY_OPENABLE)
            }, importRequest)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(actionButton("Exportar JSON") {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "live-setlists-markers.json")
                addCategory(Intent.CATEGORY_OPENABLE)
            }, exportMarkersRequest)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8f) })
        actions.addView(actionButton("Importar JSON") {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "application/json"
                addCategory(Intent.CATEGORY_OPENABLE)
            }, importMarkersRequest)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8f) })
        panel.addView(actions)
        panel.addView(accentButton("Sincronizar com desktop") { showSyncDialog() })
        val pairing = SyncPrefs.load(this)
        panel.addView(
            hint(
                if (pairing == null) "Conecte ao mesmo Wi-Fi do desktop e escaneie o QR code."
                else "Pareado com ${pairing.desktop.ifBlank { "desktop" }} • conteúdo sincronizado é somente leitura."
            )
        )

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val songs = db.songs()
        if (songs.isEmpty()) {
            list.addView(hint("Baixe ou importe uma música para começar."))
        }
        songs.forEach { song ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
                background = rounded(Palette.SURFACE, 14f, Palette.BORDER, 1f)
            }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            info.addView(TextView(this).apply {
                text = song.title
                setTextColor(Palette.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            info.addView(TextView(this).apply {
                text = "${song.artist.ifBlank { "Artista não informado" }}  •  Tom ${song.musicalKey.ifBlank { song.originalKey }.ifBlank { "—" }}  •  ${song.bpm} BPM"
                setTextColor(Palette.MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (song.syncId.isBlank()) {
                row.addView(actionButton("Editar") { editSong(song) })
            } else {
                row.addView(TextView(this).apply {
                    text = "Sincronizada"
                    setTextColor(Palette.ACCENT)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setPadding(dp(8f), 0, dp(8f), 0)
                })
            }
            row.addView(actionButton("Palco") {
                liveScreen?.selectSongById(song.id)
                selectTab("Ao Vivo")
            })
            list.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(7f)
            })
        }
        panel.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun editSong(song: Song) {
        if (song.syncId.isNotBlank()) {
            toast("Música sincronizada. Edite no desktop.")
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(4f), dp(20f), dp(4f))
        }
        val title = EditText(this).apply { setText(song.title); hint = "Título"; setTextColor(Palette.TEXT) }
        val artist = EditText(this).apply { setText(song.artist); hint = "Artista"; setTextColor(Palette.TEXT) }
        val bpm = EditText(this).apply { setText(song.bpm.toString()); hint = "BPM"; inputType = InputType.TYPE_CLASS_NUMBER; setTextColor(Palette.TEXT) }
        val key = EditText(this).apply { setText(song.musicalKey); hint = "Tom"; setTextColor(Palette.TEXT) }
        val notes = EditText(this).apply {
            setText(song.stageNotes)
            hint = "Notas de palco (ex: entrada com toda banda)"
            setTextColor(Palette.GOLD)
            minLines = 2
            gravity = Gravity.TOP
        }
        listOf(title, artist, bpm, key, notes).forEach { layout.addView(it) }
        AlertDialog.Builder(this).setTitle("Editar música").setView(layout).setPositiveButton("Salvar") { _, _ ->
            db.updateSong(
                song.id,
                title.text.toString(),
                artist.text.toString(),
                bpm.text.toString().toIntOrNull() ?: 120,
                key.text.toString(),
                notes.text.toString()
            )
            buildLibrary(tabs.getValue("Biblioteca"))
            liveScreen?.refresh()
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun buildMarkers(panel: LinearLayout) {
        panel.removeAllViews()
        panel.addView(sectionTitle("Marcadores de seções"))
        val songs = db.songs()
        if (songs.isEmpty()) {
            panel.addView(hint("Baixe ou importe uma música primeiro."))
            return
        }
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, songs.map { it.title })
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val add = accentButton("Adicionar seção") { addSection(songs[spinner.selectedItemPosition], 0, ::refreshMarkers) }
        panel.addView(spinner)
        panel.addView(add)
        panel.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        fun refresh() {
            list.removeAllViews()
            val selectedSong = songs[spinner.selectedItemPosition]
            val locked = selectedSong.syncId.isNotBlank()
            add.isEnabled = !locked
            add.text = if (locked) "Somente leitura — edite no desktop" else "Adicionar seção"
            db.sections(selectedSong.id).forEach { section ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(10f), dp(11f), dp(10f), dp(11f))
                    background = rounded(Palette.SURFACE, 12f, Palette.BORDER, 1f)
                    setOnClickListener {
                        if (locked) toast("Seções sincronizadas. Edite no desktop.")
                        else editSection(selectedSong, section)
                    }
                }
                val dot = View(this).apply { background = rounded(sectionColorCompat(section.name), 50f) }
                row.addView(dot, LinearLayout.LayoutParams(dp(10f), dp(10f)).apply { marginEnd = dp(10f) })
                row.addView(TextView(this).apply {
                    text = section.name
                    setTextColor(Palette.TEXT)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(TextView(this).apply {
                    text = formatMs(section.startMs)
                    setTextColor(Palette.ACCENT)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                })
                list.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6f)
                })
            }
        }
        spinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) = refresh()
        }
        refresh()
    }

    private fun refreshMarkers() {
        buildMarkers(tabs.getValue("Marcadores"))
        liveScreen?.refresh()
    }

    private fun addSection(song: Song, start: Long, refresh: () -> Unit) {
        if (song.syncId.isNotBlank()) {
            toast("Música sincronizada. Edite as seções no desktop.")
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(4f), dp(20f), dp(4f))
        }
        val name = EditText(this).apply {
            hint = "Intro, Verso, Refrão..."
            setTextColor(Palette.TEXT)
        }
        val time = EditText(this).apply {
            hint = "Início (mm:ss)"
            setText(formatMs(start))
            setTextColor(Palette.ACCENT)
            inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        }
        layout.addView(name)
        layout.addView(time)
        AlertDialog.Builder(this).setTitle("Nova seção").setView(layout).setPositiveButton("Salvar") { _, _ ->
            val ms = parseTimeMs(time.text.toString())
            if (ms == null) toast("Tempo inválido. Use mm:ss.")
            else db.addSection(song.id, name.text.toString().ifBlank { "Seção" }, ms, null)
            refresh()
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun editSection(song: Song, section: Section) {
        if (song.syncId.isNotBlank()) {
            toast("Música sincronizada. Edite as seções no desktop.")
            return
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(4f), dp(20f), dp(4f))
        }
        val name = EditText(this).apply {
            setText(section.name)
            hint = "Nome da seção"
            setTextColor(Palette.TEXT)
        }
        val time = EditText(this).apply {
            setText(formatMs(section.startMs))
            hint = "Início (mm:ss)"
            setTextColor(Palette.ACCENT)
            inputType = InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_TIME
        }
        layout.addView(name)
        layout.addView(time)
        AlertDialog.Builder(this).setTitle("Editar seção").setView(layout).setPositiveButton("Salvar") { _, _ ->
            val ms = parseTimeMs(time.text.toString())
            if (ms == null) {
                toast("Tempo inválido. Use mm:ss.")
            } else {
                db.updateSection(section.id, name.text.toString(), ms, section.endMs)
            }
            refreshMarkers()
        }.setNeutralButton("Excluir") { _, _ ->
            db.deleteSection(section.id)
            refreshMarkers()
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun parseTimeMs(value: String): Long? {
        val parts = value.trim().split(":")
        if (parts.isEmpty() || parts.size > 3) return null
        var total = 0L
        for (part in parts) {
            val number = part.trim().toLongOrNull() ?: return null
            if (number < 0) return null
            total = total * 60 + number
        }
        return total * 1000
    }

    private fun buildSetlists(panel: LinearLayout) {
        panel.removeAllViews()
        panel.addView(sectionTitle("Setlists"))
        panel.addView(accentButton("Criar setlist") {
            val input = EditText(this).apply { hint = "Nome do repertório"; setTextColor(Palette.TEXT) }
            AlertDialog.Builder(this).setTitle("Nova setlist").setView(input).setPositiveButton("Criar") { _, _ ->
                db.createSetlist(input.text.toString().ifBlank { "Novo repertório" })
                buildSetlists(panel)
                liveScreen?.refresh()
            }.setNegativeButton("Cancelar", null).show()
        })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val setlists = db.setlists()
        if (setlists.isEmpty()) list.addView(hint("Crie um repertório e escolha as músicas da apresentação."))
        setlists.forEach { setlist ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), dp(9f), dp(10f), dp(9f))
                background = rounded(Palette.SURFACE, 14f, Palette.BORDER, 1f)
            }
            val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            info.addView(TextView(this).apply {
                text = setlist.name
                setTextColor(Palette.TEXT)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            })
            info.addView(TextView(this).apply {
                text = "${db.setlistSongs(setlist.id).size} músicas  •  ${formatMs(db.setlistDurationMs(setlist.id))}"
                setTextColor(Palette.MUTED)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            })
            row.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(accentButton("Ao Vivo") { openSetlistLive(setlist) })
            if (setlist.syncId.isBlank()) {
                row.addView(actionButton("Notas") { editSetlistNotes(setlist) })
                row.addView(actionButton("Abrir") { editSetlist(setlist) })
                row.addView(actionButton("Excluir") {
                    db.deleteSetlist(setlist.id)
                    buildSetlists(panel)
                    liveScreen?.refresh()
                })
            } else {
                row.addView(actionButton("Ver") { viewSetlist(setlist) })
                row.addView(TextView(this).apply {
                    text = "Sincronizada"
                    setTextColor(Palette.ACCENT)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setPadding(dp(8f), 0, 0, 0)
                })
            }
            list.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(7f)
            })
        }
        panel.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun openSetlistLive(setlist: Setlist) {
        if (liveScreen?.openSetlist(setlist.id) == true) {
            selectTab("Ao Vivo")
        } else {
            toast("Adicione músicas a esta setlist.")
        }
    }

    private fun viewSetlist(setlist: Setlist) {
        val names = db.setlistSongs(setlist.id).map { "• ${it.title}" }
        AlertDialog.Builder(this)
            .setTitle(setlist.name)
            .setMessage(if (names.isEmpty()) "Nenhuma música." else names.joinToString("\n"))
            .setPositiveButton("Fechar", null)
            .show()
    }

    private fun editSetlistNotes(setlist: Setlist) {
        if (setlist.syncId.isNotBlank()) {
            toast("Setlist sincronizada. Edite no desktop.")
            return
        }
        val input = EditText(this).apply {
            setText(setlist.notes)
            hint = "Notas gerais do repertório"
            setTextColor(Palette.GOLD)
            minLines = 2
            gravity = Gravity.TOP
        }
        AlertDialog.Builder(this).setTitle(setlist.name).setView(input).setPositiveButton("Salvar") { _, _ ->
            db.updateSetlistNotes(setlist.id, input.text.toString())
            liveScreen?.refresh()
        }.setNegativeButton("Cancelar", null).show()
    }

    private fun editSetlist(setlist: Setlist) {
        if (setlist.syncId.isNotBlank()) {
            toast("Setlist sincronizada. Edite no desktop.")
            return
        }
        val songs = db.songs()
        val selected = BooleanArray(songs.size) { song -> db.setlistSongs(setlist.id).any { it.id == songs[song].id } }
        AlertDialog.Builder(this).setTitle(setlist.name)
            .setMultiChoiceItems(songs.map { it.title }.toTypedArray(), selected) { _, which, checked -> selected[which] = checked }
            .setPositiveButton("Salvar") { _, _ ->
                songs.forEachIndexed { index, song ->
                    if (selected[index]) db.addToSetlist(setlist.id, song.id) else db.removeFromSetlist(setlist.id, song.id)
                }
                toast("Setlist atualizada")
                buildSetlists(tabs.getValue("Setlists"))
                liveScreen?.refresh()
            }.setNegativeButton("Cancelar", null).show()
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
                buildLibrary(tabs.getValue("Biblioteca"))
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
            buildLibrary(tabs.getValue("Biblioteca"))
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
        manager.getWorkInfoByIdLiveData(request.id).observe(this) { info ->
            when (info?.state) {
                WorkInfo.State.SUCCEEDED -> {
                    val songs = info.outputData.getInt(SyncWorker.KEY_SONGS, 0)
                    val setlists = info.outputData.getInt(SyncWorker.KEY_SETLISTS, 0)
                    val downloads = info.outputData.getInt(SyncWorker.KEY_DOWNLOADS, 0)
                    val skipped = info.outputData.getInt(SyncWorker.KEY_SKIPPED, 0)
                    buildLibrary(tabs.getValue("Biblioteca"))
                    buildMarkers(tabs.getValue("Marcadores"))
                    buildSetlists(tabs.getValue("Setlists"))
                    liveScreen?.refresh()
                    val extra = if (skipped > 0) " • $skipped sem áudio" else ""
                    toast("Sincronizado: $songs músicas, $setlists setlists, $downloads downloads$extra")
                }
                WorkInfo.State.FAILED -> {
                    val error = info.outputData.getString(SyncWorker.KEY_ERROR) ?: "erro desconhecido"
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

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == exportMarkersRequest) {
            executor.execute {
                try {
                    val json = MarkerTransfer.export(this, db)
                    contentResolver.openOutputStream(data.data!!)?.use { it.write(json.toByteArray()) }
                    main.post { toast("Marcadores exportados") }
                } catch (error: Exception) {
                    main.post { toast("Falha ao exportar: ${error.message}") }
                }
            }
            return
        }
        if (requestCode == importMarkersRequest) {
            executor.execute {
                try {
                    val json = contentResolver.openInputStream(data.data!!)?.bufferedReader()?.use { it.readText() }
                        ?: throw IllegalStateException("Não foi possível ler o arquivo.")
                    val count = MarkerTransfer.import(this, db, json)
                    main.post {
                        buildLibrary(tabs.getValue("Biblioteca"))
                        buildMarkers(tabs.getValue("Marcadores"))
                        liveScreen?.refresh()
                        toast("$count música(s) atualizada(s)")
                    }
                } catch (error: Exception) {
                    main.post { toast("Falha ao importar: ${error.message}") }
                }
            }
            return
        }
        if (requestCode == importRequest) {
            val uris = mutableListOf<Uri>()
            data.data?.let { uris.add(it) }
            data.clipData?.let { clip -> for (index in 0 until clip.itemCount) uris.add(clip.getItemAt(index).uri) }
            val directory = File(getExternalFilesDir(null), "music").apply { mkdirs() }
            uris.distinct().forEach { uri ->
                executor.execute {
                    try {
                        val name = queryDisplayName(uri) ?: "import-${System.currentTimeMillis()}.mp3"
                        val target = File(directory, name)
                        contentResolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
                        db.importSong(target.absolutePath, durationMs = durationOf(target.absolutePath))
                        main.post {
                            buildLibrary(tabs.getValue("Biblioteca"))
                            liveScreen?.refresh()
                            toast("Importado: $name")
                        }
                    } catch (error: Exception) {
                        main.post { toast("Falha ao importar: ${error.message}") }
                    }
                }
            }
        }
    }

    private fun durationOf(path: String): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } catch (error: Exception) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) return cursor.getString(0)
        }
        return null
    }

    private fun requestNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notificationRequest)
        }
    }

    private fun sectionTitle(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Palette.TEXT)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setPadding(0, dp(2f), 0, dp(8f))
    }

    private fun hint(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(Palette.MUTED)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding(0, dp(10f), 0, dp(10f))
    }

    private fun actionButton(text: String, action: (Button) -> Unit): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(Palette.TEXT)
        backgroundTintList = ColorStateList.valueOf(Palette.SURFACE_SOFT)
        minHeight = 0
        minWidth = 0
        setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
        setOnClickListener { action(this) }
    }

    private fun accentButton(text: String, action: (Button) -> Unit): Button = actionButton(text, action).apply {
        setTextColor(Palette.BG)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        backgroundTintList = ColorStateList.valueOf(Palette.ACCENT)
        setPadding(dp(14f), dp(9f), dp(14f), dp(9f))
    }

    private fun sectionColorCompat(name: String): Int = android.graphics.Color.parseColor(
        when {
            name.lowercase().contains("intro") -> "#2563EB"
            name.lowercase().contains("verso") -> "#16A34A"
            name.lowercase().contains("refrão") || name.lowercase().contains("refrao") -> "#DC2626"
            name.lowercase().contains("pré") || name.lowercase().contains("pre") -> "#CA8A04"
            name.lowercase().contains("ponte") -> "#9333EA"
            name.lowercase().contains("interl") -> "#0891B2"
            name.lowercase().contains("solo") -> "#EA580C"
            name.lowercase().contains("final") || name.lowercase().contains("outro") -> "#475569"
            else -> "#64748B"
        }
    )

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        selectTab(currentTab)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(KEY_TAB, currentTab)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        executor.shutdownNow()
        db.close()
        super.onDestroy()
    }

    companion object {
        private const val KEY_TAB = "selected_tab"
        private const val SYNC_WORK = "library-sync"
    }
}
