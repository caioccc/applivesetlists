package com.livesetlists.nativeapp

import android.app.Dialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.bottomsheet.BottomSheetDialog

class LiveScreen(context: Context, private val db: LocalDb) : LinearLayout(context) {
    private val stagePreferences = context.getSharedPreferences("stage_mix_preferences", Context.MODE_PRIVATE)
    private val handler = Handler(Looper.getMainLooper())
    private var service: LiveAudioService? = null
    private var bound = false

    private var songs: List<Song> = emptyList()
    private var setlists: List<Setlist> = emptyList()
    private var selectedSong: Song? = null
    private var sections: List<Section> = emptyList()
    private var activeSetlistId = 0L
    private var bpm = 120

    private var musicMuted = true
    private var clickMuted = false
    private var padMuted = false
    private var loopEnabled = false
    private var countInEnabled = true

    private var activeSectionId: Long? = null
    private var selectedSectionId: Long? = null
    private var lastSectionTouchAt = 0L
    private var lastDuration = 0L
    private var lastPlaying: Boolean? = null
    private var beatToken = 0
    private var pendingSeekTargetMs: Long? = null
    private var pendingSeekStartedAt = 0L

    private lateinit var content: LinearLayout
    private lateinit var leftColumn: LinearLayout
    private lateinit var rightColumn: LinearLayout
    private lateinit var rightContent: LinearLayout
    private var padsLoopsPanel: PadsLoopsScreen? = null
    private var sectionScroll: ScrollView? = null
    private val isLandscape: Boolean
        get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private lateinit var setlistName: TextView
    private lateinit var songTitle: TextView
    private lateinit var songSubtitle: TextView
    private lateinit var stageNotes: TextView
    private lateinit var metaCount: TextView
    private lateinit var metaDuration: TextView

    private lateinit var sectionsList: LinearLayout
    private lateinit var sectionsInfo: TextView
    private val sectionViews = mutableMapOf<Long, View>()
    private lateinit var bpmValue: TextView
    private lateinit var timeline: SectionTimelineView
    private lateinit var elapsed: TextView
    private lateinit var totalTime: TextView

    private lateinit var musicSeek: SeekBar
    private lateinit var clickSeek: SeekBar
    private lateinit var padSeek: SeekBar
    private lateinit var musicMute: TextView
    private lateinit var clickMute: TextView
    private lateinit var padMute: TextView
    private lateinit var padKeyValue: TextView
    private val padLayerSeeks = mutableMapOf<String, SeekBar>()
    private val padLayerMutes = mutableMapOf<String, TextView>()
    private lateinit var beatDot: View
    private lateinit var loopSwitch: SwitchCompat
    private lateinit var countSwitch: SwitchCompat

    private lateinit var playButton: TextView
    private var syncingControls = false

    private val serviceListener = object : LiveAudioService.Listener {
        override fun onBeat(strong: Boolean) {
            flashBeat(strong)
        }

        override fun onPlaybackChanged(playing: Boolean) {
            renderPlayState(playing)
        }

        override fun onError(message: String) {
            toast(message)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val live = (binder as? LiveAudioService.LocalBinder)?.service() ?: return
            service = live
            live.setListener(serviceListener)
            live.setMusicVolume(stagePreferences.getInt("music_volume", 100) / 100f)
            live.setClickVolume(stagePreferences.getInt("click_volume", 100) / 100f)
            live.setPadVolume(stagePreferences.getInt("pad_volume", 50) / 100f)
            listOf("shimmer", "guitar", "custom").forEach { layer ->
                live.setPadLayerVolume(layer, stagePreferences.getInt("pad_${layer}_volume", 85) / 100f)
                live.setPadLayerMuted(layer, stagePreferences.getBoolean("pad_${layer}_muted", false))
            }
            live.setMusicMuted(stagePreferences.getBoolean("music_muted", true))
            live.setClickMuted(stagePreferences.getBoolean("click_muted", false))
            live.setPadMuted(stagePreferences.getBoolean("pad_muted", false))
            listOf("shimmer", "guitar", "custom").forEach { layer ->
                live.setPadLayerVolume(layer, stagePreferences.getInt("pad_${layer}_volume", 85) / 100f)
                live.setPadLayerMuted(layer, stagePreferences.getBoolean("pad_${layer}_muted", false))
            }
            val serviceSong = live.song()
            if (serviceSong != null) {
                val local = db.song(serviceSong.id) ?: serviceSong
                applySong(local, loadService = false)
            } else {
                selectedSong?.let { live.loadSession(it, sections) }
            }
            live.setMusicVolume(stagePreferences.getInt("music_volume", 100) / 100f)
            live.setClickVolume(stagePreferences.getInt("click_volume", 100) / 100f)
            live.setPadVolume(stagePreferences.getInt("pad_volume", 50) / 100f)
            live.setMusicMuted(stagePreferences.getBoolean("music_muted", true))
            live.setClickMuted(stagePreferences.getBoolean("click_muted", false))
            live.setPadMuted(stagePreferences.getBoolean("pad_muted", false))
            syncControlsFromService()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            renderPlayState(false)
        }
    }

    private val poller = object : Runnable {
        override fun run() {
            refreshPlaybackUi()
            handler.postDelayed(this, 100L)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(Palette.BG)
        setPadding(context.dp(16f), context.dp(8f), context.dp(16f), 0)
        buildTop()
        buildContent()
        buildTimeline()
        buildTransport()
        refreshLibrary(selectFirst = true)
        val intent = Intent(context, LiveAudioService::class.java)
        runCatching { context.startService(intent) }
        runCatching { context.bindService(intent, connection, Context.BIND_AUTO_CREATE) }
        bound = true
        handler.post(poller)
    }

    fun refresh() {
        refreshLibrary(selectFirst = false)
        syncControlsFromService()
    }

    fun selectSongById(id: Long) {
        if (songs.none { it.id == id }) {
            activeSetlistId = 0L
            songs = db.songs()
        }
        db.song(id)?.let { applySong(it, loadService = true, autoplay = service?.isPlaying() == true) }
    }

    fun openSetlist(id: Long): Boolean {
        val setlistSongs = db.setlistSongs(id)
        if (setlistSongs.isEmpty()) return false
        service?.stop()
        activeSetlistId = id
        setlists = db.setlists()
        songs = setlistSongs
        applySong(setlistSongs.first(), loadService = true)
        return true
    }

    fun stopPlayback() {
        service?.stop()
        padsLoopsPanel?.stopAll()
    }

    private fun buildTop() {
        if (isLandscape) {
            buildTopLandscape()
            return
        }
        val top = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(context).apply { orientation = VERTICAL }
        val live = label("● AO VIVO", 12f, Palette.ACCENT, bold = true).apply { letterSpacing = 0.14f }
        setlistName = label("TODAS AS MÚSICAS", 12f, Palette.MUTED).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titles.addView(live)
        titles.addView(setlistName)
        top.addView(titles, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val songsButton = label("Músicas", 14f, Palette.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(context.dp(16f), context.dp(9f), context.dp(16f), context.dp(9f))
            background = context.rounded(Palette.SURFACE_RAISED, 50f, Palette.BORDER, 1f)
            clickable(this) { openSongSheet() }
        }
        top.addView(songsButton)
        addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        songTitle = label("Selecione uma música", 27f, Palette.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
            setSingleLine(true)
            setHorizontallyScrolling(true)
            setPadding(0, context.dp(10f), 0, 0)
        }
        addView(songTitle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        songSubtitle = label("", 13f, Palette.TEXT_DIM).apply { maxLines = 1 }
        addView(songSubtitle)

        val meta = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(8f), 0, context.dp(4f))
        }
        metaCount = context.pill("0 músicas")
        metaDuration = context.pill("0:00", Palette.SURFACE_SOFT, Palette.ACCENT)
        meta.addView(metaCount)
        meta.addView(spaceView(8f))
        meta.addView(metaDuration)
        addView(meta)

        stageNotes = label("", 13f, Palette.GOLD).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(4f), 0, context.dp(4f))
        }
        addView(stageNotes)
    }

    private fun buildTopLandscape() {
        songTitle = label("Selecione uma música", 21f, Palette.TEXT, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MARQUEE
            marqueeRepeatLimit = -1
            isSelected = true
            setSingleLine(true)
            setHorizontallyScrolling(true)
            setPadding(0, context.dp(2f), 0, 0)
        }
        val songsButton = label("Músicas", 13f, Palette.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(context.dp(14f), context.dp(5f), context.dp(14f), context.dp(5f))
            background = context.rounded(Palette.SURFACE_RAISED, 50f, Palette.BORDER, 1f)
            clickable(this) { openSongSheet() }
        }
        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(songTitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(12f)
        })
        titleRow.addView(songsButton)
        addView(titleRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        songSubtitle = label("", 12f, Palette.TEXT_DIM).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        setlistName = label("TODAS AS MÚSICAS", 10f, Palette.MUTED, bold = true).apply {
            letterSpacing = 0.08f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val infoRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        infoRow.addView(songSubtitle, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(12f)
        })
        infoRow.addView(setlistName, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.55f))
        addView(infoRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        metaCount = context.pill("0 músicas")
        metaDuration = context.pill("0:00", Palette.SURFACE_SOFT, Palette.ACCENT)

        stageNotes = label("", 12f, Palette.GOLD).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, context.dp(2f), 0, context.dp(2f))
        }
        addView(stageNotes)
    }

    private fun buildContent() {
        if (isLandscape) {
            val columns = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.TOP
                isBaselineAligned = false
            }
            leftColumn = LinearLayout(context).apply { orientation = VERTICAL }
            rightColumn = LinearLayout(context).apply { orientation = VERTICAL }
            columns.addView(
                leftColumn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1.1f)
            )
            columns.addView(
                rightColumn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.9f).apply {
                    marginStart = context.dp(12f)
                }
            )
            addView(columns, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

            buildSectionPanel(leftColumn, scrollable = true)

            rightContent = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(0, context.dp(2f), 0, context.dp(4f))
            }
            val rightScroll = ScrollView(context).apply {
                isFillViewport = true
                clipToPadding = false
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            rightScroll.addView(rightContent)
            rightColumn.addView(
                rightScroll,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            )
            buildRightPanel(rightContent)
        } else {
            val scroll = ScrollView(context).apply {
                isFillViewport = true
                clipToPadding = false
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            content = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(0, context.dp(4f), 0, context.dp(8f))
            }
            scroll.addView(content)
            leftColumn = content
            rightContent = content
            buildSectionPanel(content, scrollable = false)
            buildRightPanel(content)
            addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    private fun buildSectionPanel(container: LinearLayout, scrollable: Boolean) {
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(2f), 0, 0)
        }
        header.addView(label("SEÇÕES", 12f, Palette.MUTED, bold = true).apply { letterSpacing = 0.14f })
        header.addView(horizontalSpace())
        sectionsInfo = label("Sem seções", 12f, Palette.ACCENT, bold = true)
        header.addView(sectionsInfo)
        container.addView(
            header,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val hint = label("Toque para selecionar  •  duplo toque para buscar", 11f, Palette.MUTED).apply {
            setPadding(0, context.dp(if (isLandscape) 2f else 4f), 0, context.dp(if (isLandscape) 5f else 8f))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        container.addView(hint)

        sectionsList = LinearLayout(context).apply { orientation = VERTICAL }
        if (scrollable) {
            val listScroll = ScrollView(context).apply {
                isFillViewport = true
                clipToPadding = false
                overScrollMode = View.OVER_SCROLL_NEVER
            }
            listScroll.addView(sectionsList)
            sectionScroll = listScroll
            container.addView(
                listScroll,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            )
        } else {
            sectionScroll = null
            container.addView(
                sectionsList,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            )
        }
    }

    private fun buildRightPanel(container: LinearLayout) {
        addBlock(buildMixCard(), 0f, container)
        addBlock(buildOptionsCard(), if (isLandscape) 6f else 12f, container)
        padsLoopsPanel = PadsLoopsScreen(context)
        addBlock(padsLoopsPanel!!, if (isLandscape) 6f else 12f, container)
    }

    private fun buildTimeline() {
        val timelineCard = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(
                context.dp(16f),
                context.dp(if (isLandscape) 7f else 10f),
                context.dp(16f),
                context.dp(if (isLandscape) 6f else 8f)
            )
        }
        timelineCard.asCard()
        val timelineHeader = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        elapsed = label("0:00", 18f, Palette.TEXT, bold = true)
        totalTime = label("0:00", 18f, Palette.MUTED, bold = true)
        timelineHeader.addView(elapsed)
        timelineHeader.addView(horizontalSpace())
        timelineHeader.addView(label("LINHA DO TEMPO", 10f, Palette.MUTED, bold = true).apply { letterSpacing = 0.12f })
        timelineHeader.addView(horizontalSpace())
        timelineHeader.addView(totalTime)
        timelineCard.addView(timelineHeader)

        timeline = SectionTimelineView(context).apply {
            emphasized = true
            onSeek = { position ->
                service?.seekTo(position)
                elapsed.text = formatMs(position)
            }
        }
        timelineCard.addView(
            timeline,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(if (isLandscape) 52f else 72f)).apply {
                topMargin = context.dp(2f)
            }
        )
        if (!isLandscape) {
            timelineCard.addView(label("Arraste para ajustar o andamento  •  bolinhas = seções", 10f, Palette.MUTED).apply {
                setPadding(0, context.dp(2f), 0, 0)
            })
        }
        addView(
            timelineCard,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(if (isLandscape) 2f else 6f)
            }
        )
    }

    private fun buildMixCard(): LinearLayout {
        val mix = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(
                context.dp(14f),
                context.dp(if (isLandscape) 8f else 12f),
                context.dp(14f),
                context.dp(if (isLandscape) 8f else 10f)
            )
        }
        mix.asCard()
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label("MIX DE PALCO", 11f, Palette.MUTED, bold = true).apply {
            letterSpacing = 0.12f
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(pillButton("⚙") { showStageMixSettings() })
        mix.addView(header)

        val musicRow = volumeRow("Música", (stagePreferences.getInt("music_volume", 100)), false,
            onVolume = {
                stagePreferences.edit().putInt("music_volume", (it * 100).toInt()).apply()
                service?.setMusicVolume(it)
            },
            onMute = { muted ->
                musicMuted = muted
                stagePreferences.edit().putBoolean("music_muted", muted).apply()
                service?.setMusicMuted(muted)
                renderMute(musicMute, muted)
            })
        musicSeek = musicRow.first
        musicMute = musicRow.second
        renderMute(musicMute, stagePreferences.getBoolean("music_muted", true))
        mix.addView(musicRow.third)

        val clickRow = volumeRow("Click", stagePreferences.getInt("click_volume", 100), true,
            onVolume = {
                stagePreferences.edit().putInt("click_volume", (it * 100).toInt()).apply()
                service?.setClickVolume(it)
            },
            onMute = { muted ->
                clickMuted = muted
                stagePreferences.edit().putBoolean("click_muted", muted).apply()
                service?.setClickMuted(muted)
                renderMute(clickMute, muted)
                renderBeatDot()
            })
        clickSeek = clickRow.first
        clickMute = clickRow.second
        mix.addView(clickRow.third)

        val padRow = volumeRow("Pad", stagePreferences.getInt("pad_volume", 50), false,
            onVolume = {
                stagePreferences.edit().putInt("pad_volume", (it * 100).toInt()).apply()
                service?.setPadVolume(it)
            },
            onMute = { muted ->
                padMuted = muted
                stagePreferences.edit().putBoolean("pad_muted", muted).apply()
                service?.setPadMuted(muted)
                renderMute(padMute, muted)
            })
        padSeek = padRow.first
        padMute = padRow.second
        mix.addView(padRow.third)
        mix.addView(
            buildPadLayersCard(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(if (isLandscape) 5f else 8f)
            }
        )
        return mix
    }

    private fun buildPadLayersCard(): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(10f), context.dp(6f), context.dp(10f), context.dp(6f))
            background = context.rounded(Palette.SURFACE_RAISED, 14f, Palette.BORDER, 1f)
        }
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label("PAD • 3 CAMADAS", 9f, Palette.MUTED, bold = true).apply {
            letterSpacing = 0.12f
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(padToneButton("Trocar tom") { showPadToneSelection() },
            LinearLayout.LayoutParams(context.dp(112f), context.dp(42f)))
        card.addView(header)

        val layers = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf("Shimmer", "Guitar", "Custom").forEach { name ->
            layers.addView(label(name, 12f, Palette.TEXT, bold = true).apply {
                gravity = Gravity.CENTER
                background = context.rounded(Palette.SURFACE_SOFT, 12f, Palette.BORDER, 1f)
                setPadding(context.dp(4f), context.dp(7f), context.dp(4f), context.dp(7f))
            }, LinearLayout.LayoutParams(0, context.dp(38f), 1f).apply {
                marginStart = context.dp(3f)
                marginEnd = context.dp(3f)
                topMargin = context.dp(5f)
            })
        }
        card.addView(layers)
        listOf("shimmer" to "Shimmer", "guitar" to "Guitar", "custom" to "Custom").forEach { (key, title) ->
            val row = volumeRow(
                title,
                stagePreferences.getInt("pad_${key}_volume", 85),
                false,
                onVolume = {
                    stagePreferences.edit().putInt("pad_${key}_volume", (it * 100).toInt()).apply()
                    service?.setPadLayerVolume(key, it)
                },
                onMute = { muted ->
                    stagePreferences.edit().putBoolean("pad_${key}_muted", muted).apply()
                    service?.setPadLayerMuted(key, muted)
                    padLayerMutes[key]?.let { renderMute(it, muted) }
                }
            )
            padLayerSeeks[key] = row.first
            padLayerMutes[key] = row.second
            renderMute(row.second, stagePreferences.getBoolean("pad_${key}_muted", false))
            card.addView(row.third)
        }
        padKeyValue = label("Tom: ${service?.padKeyValue() ?: "C"}", 14f, Palette.ACCENT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, context.dp(4f), 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        card.addView(padKeyValue)
        return card
    }

    private fun showPadToneSelection() {
        val dialog = Dialog(context)
        val sheet = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(18f), context.dp(16f), context.dp(18f), context.dp(18f))
            background = context.rounded(Palette.SURFACE, 22f, Palette.BORDER)
        }
        sheet.addView(label("Selecionar tom do Pad", 21f, Palette.TEXT, bold = true))
        val keys = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        val grid = LinearLayout(context).apply { orientation = VERTICAL }
        keys.chunked(3).forEach { group ->
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            group.forEach { key ->
                val item = label(key, 18f, Palette.TEXT, bold = true).apply {
                    gravity = Gravity.CENTER
                    background = context.rounded(
                        if (key == service?.padKeyValue()) Palette.ACCENT_DARK else Palette.SURFACE_SOFT,
                        14f, if (key == service?.padKeyValue()) Palette.ACCENT else Palette.BORDER, 1f
                    )
                    clickable(this) {
                        service?.setPadKey(key)
                        padKeyValue.text = "Tom: $key"
                        dialog.dismiss()
                    }
                }
                row.addView(item, LinearLayout.LayoutParams(0, context.dp(64f), 1f).apply {
                    setMargins(context.dp(5f), context.dp(5f), context.dp(5f), context.dp(5f))
                })
            }
            grid.addView(row)
        }
        sheet.addView(grid)
        dialog.setContentView(sheet)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.72f }
            setLayout((context.resources.displayMetrics.widthPixels * 0.72f).toInt(),
                android.view.WindowManager.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun showStageMixSettings() {
        val dialog = Dialog(context)
        val sheet = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(18f), context.dp(16f), context.dp(18f), context.dp(18f))
            background = context.rounded(Palette.SURFACE, 22f, Palette.BORDER)
        }
        sheet.addView(label("Configuração do Mix de Palco", 21f, Palette.TEXT, bold = true))
        sheet.addView(label("Defina volume e estado inicial de Música, Click e Pad.", 12f, Palette.TEXT_DIM))
        fun addTrack(name: String, volumeKey: String, mutedKey: String, setter: (Float) -> Unit, muteSetter: (Boolean) -> Unit) {
            val row = volumeRow(
                name,
                stagePreferences.getInt(volumeKey, if (name == "Pad") 50 else 100),
                name == "Click",
                onVolume = {
                    stagePreferences.edit().putInt(volumeKey, (it * 100).toInt()).apply()
                    setter(it)
                },
                onMute = {
                    stagePreferences.edit().putBoolean(mutedKey, it).apply()
                    muteSetter(it)
                }
            )
            renderMute(row.second, stagePreferences.getBoolean(mutedKey, name == "Música"))
            sheet.addView(row.third)
        }
        addTrack("Música", "music_volume", "music_muted", { service?.setMusicVolume(it) }, { service?.setMusicMuted(it) })
        addTrack("Click", "click_volume", "click_muted", { service?.setClickVolume(it) }, { service?.setClickMuted(it) })
        addTrack("Pad", "pad_volume", "pad_muted", { service?.setPadVolume(it) }, { service?.setPadMuted(it) })
        sheet.addView(pillButton("CONCLUIR") { dialog.dismiss() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(52f)).apply {
                topMargin = context.dp(10f)
            })
        dialog.setContentView(sheet)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.72f }
            setLayout((context.resources.displayMetrics.widthPixels * 0.84f).toInt(),
                (context.resources.displayMetrics.heightPixels * 0.82f).toInt())
        }
    }

    private fun padToneButton(textValue: String, action: () -> Unit): TextView =
        label(textValue, 16f, Palette.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            minimumHeight = context.dp(48f)
            setPadding(context.dp(8f), context.dp(8f), context.dp(8f), context.dp(8f))
            background = context.rounded(Palette.SURFACE_SOFT, 14f, Palette.BORDER, 1f)
            isFocusable = true
            clickable(this) {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                action()
            }
        }

    private fun volumeRow(
        title: String,
        progress: Int,
        withDot: Boolean,
        onVolume: (Float) -> Unit,
        onMute: (Boolean) -> Unit
    ): Triple<SeekBar, TextView, LinearLayout> {
        val wrapper = LinearLayout(context).apply {
            orientation = if (isLandscape) HORIZONTAL else VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(if (isLandscape) 2f else 12f), 0, 0)
        }
        val head = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (withDot) {
            beatDot = View(context).apply {
                background = context.rounded(Palette.BEAT_OFF, 50f)
            }
            head.addView(
                beatDot,
                LinearLayout.LayoutParams(context.dp(14f), context.dp(14f)).apply { marginEnd = context.dp(10f) }
            )
        }
        head.addView(label(title, if (isLandscape) 15f else 16f, Palette.TEXT, bold = true))
        val mute = label("Ativo", 14f, Palette.ACCENT, bold = true).apply {
            gravity = Gravity.CENTER
            minWidth = context.dp(76f)
            minimumHeight = context.dp(if (isLandscape) 46f else 48f)
            setPadding(
                context.dp(16f),
                context.dp(if (isLandscape) 8f else 10f),
                context.dp(16f),
                context.dp(if (isLandscape) 8f else 10f)
            )
            background = context.rounded(Palette.SURFACE_SOFT, 50f)
            clickable(this) {
                val next = text != "Mudo"
                onMute(next)
            }
        }
        if (isLandscape) {
            wrapper.addView(head, LinearLayout.LayoutParams(context.dp(96f), LinearLayout.LayoutParams.WRAP_CONTENT))
        } else {
            head.addView(horizontalSpace())
            head.addView(mute)
            wrapper.addView(head)
        }

        val seek = SeekBar(context).apply {
            max = 100
            this.progress = progress
            progressDrawable = stageTrackDrawable()
            progressTintList = null
            progressBackgroundTintList = null
            thumb = stageThumbDrawable()
            thumbTintList = null
            splitTrack = false
            minimumHeight = context.dp(if (isLandscape) 46f else 56f)
            setPadding(context.dp(4f), 0, context.dp(4f), 0)
        }
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                if (fromUser) onVolume(value / 100f)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        wrapper.addView(
            seek,
            if (isLandscape) {
                LinearLayout.LayoutParams(0, context.dp(46f), 1f)
            } else {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, context.dp(56f))
            }
        )
        if (isLandscape) {
            wrapper.addView(
                mute,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, context.dp(if (isLandscape) 46f else 48f)).apply {
                    marginStart = context.dp(8f)
                }
            )
        }
        return Triple(seek, mute, wrapper)
    }

    private fun stageTrackDrawable(): LayerDrawable {
        val height = context.dp(12f)
        val radius = height / 2f
        val background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Palette.SURFACE_SOFT)
            cornerRadius = radius
        }
        val progress = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Palette.ACCENT)
            cornerRadius = radius
        }
        val clip = ClipDrawable(progress, Gravity.LEFT, ClipDrawable.HORIZONTAL)
        return LayerDrawable(arrayOf(background, clip)).apply {
            setLayerHeight(0, height)
            setLayerHeight(1, height)
            setLayerGravity(0, Gravity.CENTER_VERTICAL)
            setLayerGravity(1, Gravity.CENTER_VERTICAL)
        }
    }

    private fun stageThumbDrawable(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Palette.TEXT)
        setStroke(context.dp(2f), Palette.ACCENT)
        setSize(context.dp(32f), context.dp(32f))
    }

    private fun buildOptionsCard(): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(14f), context.dp(12f), context.dp(14f), context.dp(10f))
        }
        card.asCard()
        card.addView(label("EXECUÇÃO", 11f, Palette.MUTED, bold = true).apply { letterSpacing = 0.12f })

        val tempo = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(8f), 0, context.dp(4f))
        }
        tempo.addView(label("Andamento", 14f, Palette.TEXT, bold = true))
        tempo.addView(horizontalSpace())
        tempo.addView(pillButton("−") { changeBpm(-1) })
        bpmValue = context.pill("120", Palette.SURFACE_SOFT, Palette.ACCENT).apply {
            setPadding(context.dp(18f), context.dp(6f), context.dp(18f), context.dp(6f))
        }
        tempo.addView(bpmValue)
        tempo.addView(pillButton("+") { changeBpm(1) })
        card.addView(tempo)

        val loopRow = switchRow("Loop da seção") { enabled ->
            loopEnabled = enabled
            service?.setLoopEnabled(enabled)
        }
        loopSwitch = loopRow.second
        card.addView(loopRow.first)

        val countRow = switchRow("Contagem (count-in)") { enabled ->
            countInEnabled = enabled
            service?.setCountInEnabled(enabled)
        }
        countSwitch = countRow.second
        card.addView(countRow.first)
        return card
    }

    private fun switchRow(title: String, onChange: (Boolean) -> Unit): Pair<LinearLayout, SwitchCompat> {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(4f), 0, 0)
        }
        row.addView(label(title, 14f, Palette.TEXT_DIM))
        row.addView(horizontalSpace())
        val switch = SwitchCompat(context).apply {
            buttonTintList = stateList(Palette.ACCENT, Palette.MUTED)
            thumbTintList = stateList(Palette.ACCENT, Palette.MUTED)
            trackTintList = stateList(0x5500BFA5, Palette.SURFACE_SOFT)
        }
        switch.setOnCheckedChangeListener { _, checked ->
            if (!syncingControls) onChange(checked)
        }
        row.addView(switch)
        return row to switch
    }

    private fun buildTransport() {
        val sideSize = if (isLandscape) 64 else 60
        val playSize = if (isLandscape) 80 else 76
        val bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            val v = if (isLandscape) 4 else 12
            setPadding(context.dp(14f), context.dp(v.toFloat()), context.dp(14f), context.dp(v.toFloat()))
            background = context.rounded(Palette.SURFACE_RAISED, 28f, Palette.BORDER, 1f)
        }
        val previous = transportButton("◀◀", 24f, sideSize, "Música anterior") { moveSong(-1) }
        val next = transportButton("▶▶", 24f, sideSize, "Próxima música") { moveSong(1) }
        val stop = transportButton("■", 26f, sideSize, "Parar") {
            service?.stop()
            padsLoopsPanel?.stopAll()
        }
        playButton = label("▶", if (isLandscape) 30f else 28f, Palette.BG, bold = true).apply {
            gravity = Gravity.CENTER
            background = context.rounded(Palette.ACCENT, 50f)
            contentDescription = "Reproduzir ou pausar"
            clickable(this) { togglePlay() }
        }
        bar.addView(previous)
        bar.addView(horizontalSpace())
        bar.addView(playButton, LinearLayout.LayoutParams(
            context.dp(playSize.toFloat()),
            context.dp(playSize.toFloat())
        ).apply {
            marginStart = context.dp(8f)
            marginEnd = context.dp(8f)
        })
        bar.addView(horizontalSpace())
        bar.addView(stop)
        bar.addView(horizontalSpace())
        bar.addView(next)
        addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(if (isLandscape) 2f else 8f)
            bottomMargin = context.dp(if (isLandscape) 2f else 10f)
        })
    }

    private fun transportButton(
        textValue: String,
        size: Float,
        sizeDp: Int,
        description: String,
        action: () -> Unit
    ): TextView =
        label(textValue, size, Palette.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            minimumWidth = context.dp(sizeDp.toFloat())
            minimumHeight = context.dp(sizeDp.toFloat())
            contentDescription = description
            background = context.rounded(Palette.SURFACE_SOFT, 50f)
            clickable(this) { action() }
            layoutParams = LinearLayout.LayoutParams(context.dp(sizeDp.toFloat()), context.dp(sizeDp.toFloat()))
        }

    private fun refreshLibrary(selectFirst: Boolean) {
        setlists = db.setlists()
        songs = if (activeSetlistId > 0L) db.setlistSongs(activeSetlistId) else db.songs()
        if (songs.isEmpty() && activeSetlistId > 0L) {
            activeSetlistId = 0L
            songs = db.songs()
        }
        val existing = selectedSong?.let { current -> songs.firstOrNull { it.id == current.id } }
        if (existing == null && selectFirst && songs.isNotEmpty()) {
            applySong(songs.first(), loadService = false)
        } else if (selectedSong != null) {
            val fresh = db.song(selectedSong!!.id)
            if (fresh != null) {
                selectedSong = fresh
                sections = db.sections(fresh.id)
                renderSongDetails()
            }
        }
        updateSetlistHeader()
    }

    private fun updateSetlistHeader() {
        val setlist = setlists.firstOrNull { it.id == activeSetlistId }
        setlistName.text = setlist?.name?.uppercase() ?: "TODAS AS MÚSICAS"
        metaCount.text = "${songs.size} músicas"
        val total = if (activeSetlistId > 0L) db.setlistDurationMs(activeSetlistId) else songs.sumOf { it.durationMs }
        metaDuration.text = formatMs(total)
    }

    private fun applySong(song: Song, loadService: Boolean, autoplay: Boolean = false) {
        selectedSong = song
        sections = db.sections(song.id)
        pendingSeekTargetMs = null
        bpm = song.bpm.coerceIn(20, 300)
        activeSectionId = null
        selectedSectionId = null
        lastDuration = 0L
        renderSongDetails()
        val stored = db.song(song.id) ?: song
        padsLoopsPanel?.setSongLoop(stored.loopPath, stored.loopVolume)
        if (loadService) {
            service?.loadSession(song, sections)
            if (autoplay) service?.play()
            syncControlsFromService()
        }
        updateSetlistHeader()
    }

    private fun renderSongDetails() {
        val song = selectedSong ?: return
        songTitle.text = song.title
        renderSongMeta()
        stageNotes.text = if (song.stageNotes.isBlank()) "" else "Notas: ${song.stageNotes}"
        stageNotes.visibility = if (song.stageNotes.isBlank()) View.GONE else View.VISIBLE

        val duration = song.durationMs.coerceAtLeast(1L)
        lastDuration = duration
        timeline.setData(duration, sections)
        totalTime.text = formatMs(song.durationMs)
        elapsed.text = "0:00"
        bpmValue.text = bpm.toString()

        val firstSection = sections.sortedBy { it.startMs }.firstOrNull()
        selectedSectionId = null
        activeSectionId = firstSection?.id
        updateStage(firstSection, 0L)
        renderPlayState(service?.isPlaying() == true)
    }

    private fun renderSongMeta() {
        val song = selectedSong ?: return
        songSubtitle.text = buildString {
            if (song.artist.isNotBlank()) append(song.artist).append("  •  ")
            append("Tom ").append(songKey())
            append("  •  ").append(bpm).append(" BPM")
        }
    }

    private fun updateStage(active: Section?, position: Long) {
        activeSectionId = active?.id
        val ordered = sections.sortedBy { it.startMs }
        val index = if (active == null) -1 else ordered.indexOfFirst { it.id == active.id }
        sectionsInfo.text = if (active == null) {
            "Sem seções"
        } else {
            "${index + 1} de ${ordered.size}  •  ${formatMs(active.startMs)}"
        }
        renderSections()
        scrollToActiveSection()
    }

    private fun renderSections() {
        sectionsList.removeAllViews()
        sectionViews.clear()
        val ordered = sections.sortedBy { it.startMs }
        if (ordered.isEmpty()) {
            sectionsList.addView(label("Adicione marcadores na aba Marcadores", 14f, Palette.MUTED).apply {
                setPadding(context.dp(4f), context.dp(16f), context.dp(4f), context.dp(8f))
            })
            return
        }
        val activeIndex = ordered.indexOfFirst { it.id == activeSectionId }
        ordered.forEachIndexed { index, section ->
            val isActive = index == activeIndex
            val isPast = activeIndex >= 0 && index < activeIndex
            val card = buildSectionCard(section, index, ordered.size, isActive, isPast)
            sectionViews[section.id] = card
            sectionsList.addView(
                card,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(if (isLandscape) 8f else 10f) }
            )
        }
    }

    private fun buildSectionCard(
        section: Section,
        index: Int,
        total: Int,
        isActive: Boolean,
        isPast: Boolean
    ): View {
        val color = context.sectionColor(section.name)
        val activePad = if (isLandscape) 11f else 14f
        val idlePad = if (isLandscape) 8f else 10f
        val activeHeight = if (isLandscape) 98f else 118f
        val pastHeight = if (isLandscape) 56f else 68f
        val futureHeight = if (isLandscape) 64f else 76f
        val card = DoubleTapCardView(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                context.dp(16f),
                context.dp(if (isActive) activePad else idlePad),
                context.dp(16f),
                context.dp(if (isActive) activePad else idlePad)
            )
            minimumHeight = context.dp(
                if (isActive) activeHeight else if (isPast) pastHeight else futureHeight
            )
            isClickable = true
            isFocusable = true
            onDoubleTapAction = { seekToSection(section) }
            setOnClickListener { selectSection(section) }
            contentDescription = "${section.name}, início ${formatMs(section.startMs)}"
            refreshCardBackground(this, section, isActive, isPast)
            alpha = if (isPast && !isActive) 0.62f else 1f
        }

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(context).apply { background = context.rounded(color, 50f) }
        topRow.addView(
            dot,
            LinearLayout.LayoutParams(
                context.dp(if (isActive) (if (isLandscape) 14f else 16f) else (if (isLandscape) 10f else 11f)),
                context.dp(if (isActive) (if (isLandscape) 14f else 16f) else (if (isLandscape) 10f else 11f))
            ).apply { marginEnd = context.dp(if (isActive) 12f else 10f) }
        )
        val activeNameSize = if (isLandscape) 25f else 28f
        val pastNameSize = if (isLandscape) 14f else 15f
        val futureNameSize = if (isLandscape) 17f else 18f
        val name = label(
            section.name,
            if (isActive) activeNameSize else if (isPast) pastNameSize else futureNameSize,
            if (isActive) Palette.TEXT else Palette.TEXT_DIM,
            bold = true
        ).apply {
            maxLines = if (isActive) 2 else 1
            ellipsize = TextUtils.TruncateAt.END
        }
        topRow.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(10f)
        })
        topRow.addView(
            label(
                formatMs(section.startMs),
                if (isActive) (if (isLandscape) 17f else 19f) else 14f,
                if (isActive) Palette.TEXT else Palette.TEXT_DIM,
                bold = true
            )
        )
        card.addView(
            topRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        val meta = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                context.dp(if (isActive) 28f else 21f),
                context.dp(if (isActive) (if (isLandscape) 4f else 6f) else 3f),
                0,
                0
            )
        }
        meta.addView(label(
            "${index + 1} de $total",
            if (isActive) (if (isLandscape) 12f else 13f) else 11f,
            if (isActive) Palette.TEXT else Palette.MUTED
        ))
        if (isActive) {
            meta.addView(spaceView(10f))
            meta.addView(context.pill("AGORA", Palette.GOLD, Palette.BG).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(context.dp(10f), context.dp(4f), context.dp(10f), context.dp(4f))
            })
        }
        card.addView(meta)
        return card
    }

    private fun refreshCardBackground(
        view: View,
        section: Section,
        isActive: Boolean,
        isPast: Boolean
    ) {
        val color = context.sectionColor(section.name)
        val isSelected = !isActive && section.id == selectedSectionId
        view.background = when {
            isActive -> context.rounded(color, 22f, 0xCCFFFFFF.toInt(), 2f)
            isSelected -> context.rounded(Palette.SURFACE_RAISED, 20f, Palette.GOLD, 2f)
            isPast -> context.rounded(Palette.SURFACE, 20f, Palette.BORDER, 1f)
            else -> context.rounded(Palette.SURFACE, 20f, color, 1f)
        }
    }

    private fun refreshSectionStyles() {
        val ordered = sections.sortedBy { it.startMs }
        val activeIndex = ordered.indexOfFirst { it.id == activeSectionId }
        ordered.forEachIndexed { index, section ->
            val view = sectionViews[section.id] ?: return@forEachIndexed
            val isActive = index == activeIndex
            val isPast = activeIndex >= 0 && index < activeIndex
            refreshCardBackground(view, section, isActive, isPast)
            view.alpha = if (isPast && !isActive) 0.62f else 1f
        }
    }

    private fun selectSection(section: Section) {
        selectedSectionId = if (selectedSectionId == section.id) null else section.id
        lastSectionTouchAt = SystemClock.uptimeMillis()
        refreshSectionStyles()
    }

    private fun seekToSection(section: Section) {
        selectedSectionId = section.id
        lastSectionTouchAt = SystemClock.uptimeMillis()
        pendingSeekTargetMs = section.startMs
        pendingSeekStartedAt = SystemClock.uptimeMillis()
        service?.seekTo(section.startMs)
        elapsed.text = formatMs(section.startMs)
        timeline.updatePosition(section.startMs)
        activeSectionId = section.id
        updateStage(section, section.startMs)
    }

    private fun scrollToActiveSection() {
        val scroll = sectionScroll ?: return
        if (SystemClock.uptimeMillis() - lastSectionTouchAt < 2_500L) return
        val target = activeSectionId?.let { sectionViews[it] } ?: return
        scroll.post {
            scroll.smoothScrollTo(0, (target.top - context.dp(6f)).coerceAtLeast(0))
        }
    }

    private fun refreshPlaybackUi() {
        val live = service ?: return
        val song = selectedSong ?: return
        padsLoopsPanel?.followPlayback(live.isPlaying() && !live.isCountingIn())
        val position = live.position()
        val duration = live.duration().let { if (it > 0) it else song.durationMs }
        if (duration > 0 && duration != lastDuration) {
            lastDuration = duration
            timeline.setData(duration, sections)
            totalTime.text = formatMs(duration)
        }
        timeline.updatePosition(position)
        elapsed.text = formatMs(position)

        val now = SystemClock.uptimeMillis()
        val pendingTarget = pendingSeekTargetMs
        val seekSettling = pendingTarget != null && now - pendingSeekStartedAt < 800L
        val active = if (seekSettling) {
            sections.lastOrNull { it.startMs <= (pendingTarget ?: 0L) }
                ?: sections.firstOrNull()
        } else {
            pendingSeekTargetMs = null
            sections.lastOrNull { it.startMs <= position }
                ?: sections.firstOrNull()
        }
        if (active?.id != activeSectionId) {
            selectedSectionId = null
            updateStage(active, position)
        }

        val playing = live.isPlaying()
        if (playing != lastPlaying) renderPlayState(playing)
    }

    private fun renderPlayState(playing: Boolean) {
        lastPlaying = playing
        if (::playButton.isInitialized) playButton.text = if (playing) "❚❚" else "▶"
    }

    private fun togglePlay() {
        val live = service ?: return
        if (live.isPlaying()) live.pause() else live.play()
    }

    private fun moveSong(direction: Int) {
        val current = selectedSong ?: return
        val index = songs.indexOfFirst { it.id == current.id }
        if (index < 0) return
        val target = index + direction
        if (target !in songs.indices) {
            toast(if (direction < 0) "Primeira música do repertório" else "Última música do repertório")
            return
        }
        applySong(songs[target], loadService = true, autoplay = service?.isPlaying() == true)
    }

    private fun changeBpm(delta: Int) {
        bpm = (bpm + delta).coerceIn(20, 300)
        bpmValue.text = bpm.toString()
        service?.setBpm(bpm)
        renderSongMeta()
    }

    private fun changePadTone(delta: Int) {
        val live = service ?: return
        val next = live.shiftPadTone(delta)
        if (::padKeyValue.isInitialized) padKeyValue.text = "Tom: $next"
    }

    private fun songKey(): String {
        val song = selectedSong ?: return "—"
        return song.musicalKey.ifBlank { song.originalKey }.ifBlank { "—" }
    }

    private fun syncControlsFromService() {
        val live = service ?: return
        syncingControls = true
        musicMuted = live.musicIsMuted()
        clickMuted = live.clickIsMuted()
        padMuted = live.padIsMuted()
        loopEnabled = live.loopIsEnabled()
        countInEnabled = live.countInIsEnabled()
        bpm = live.bpmValue()
        renderSongMeta()
        if (::musicSeek.isInitialized) {
            musicSeek.progress = (live.musicVolumeValue() * 100).toInt()
            clickSeek.progress = (live.clickVolumeValue() * 100).toInt()
            padSeek.progress = (live.padVolumeValue() * 100).toInt()
            listOf("shimmer", "guitar", "custom").forEach { layer ->
                padLayerSeeks[layer]?.progress = (live.padLayerVolumeValue(layer) * 100).toInt()
                padLayerMutes[layer]?.let { renderMute(it, live.padLayerIsMuted(layer)) }
            }
            renderMute(musicMute, musicMuted)
            renderMute(clickMute, clickMuted)
            renderMute(padMute, padMuted)
            if (::padKeyValue.isInitialized) padKeyValue.text = "Tom: ${live.padKeyValue()}"
            renderBeatDot()
            if (::bpmValue.isInitialized) bpmValue.text = bpm.toString()
            if (::loopSwitch.isInitialized) loopSwitch.isChecked = loopEnabled
            if (::countSwitch.isInitialized) countSwitch.isChecked = countInEnabled
        }
        syncingControls = false
        renderPlayState(live.isPlaying())
    }

    private fun renderMute(button: TextView, muted: Boolean) {
        button.text = if (muted) "Mudo" else "Ativo"
        button.setTextColor(if (muted) Palette.DANGER else Palette.ACCENT)
    }

    private fun renderBeatDot() {
        if (!::beatDot.isInitialized) return
        beatDot.background = context.rounded(if (clickMuted) Palette.MUTED else Palette.BEAT_OFF, 50f)
    }

    private fun flashBeat(strong: Boolean) {
        if (!::beatDot.isInitialized) return
        if (clickMuted) {
            renderBeatDot()
            return
        }
        beatToken += 1
        val token = beatToken
        beatDot.background = context.rounded(if (strong) Palette.GOLD else Palette.ACCENT, 50f)
        handler.postDelayed({
            if (token == beatToken) renderBeatDot()
        }, 130L)
    }

    private fun openSongSheet() {
        val dialog = BottomSheetDialog(context)
        val sheet = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(20f), context.dp(12f), context.dp(20f), context.dp(20f))
            background = context.rounded(Palette.SURFACE, 26f, Palette.BORDER, 1f)
        }
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(label("Repertório", 22f, Palette.TEXT, bold = true))
        header.addView(horizontalSpace())
        val total = label("", 12f, Palette.ACCENT, bold = true)
        header.addView(total)
        sheet.addView(header)
        val note = label("", 12f, Palette.GOLD).apply { maxLines = 2 }
        sheet.addView(note)

        val chipsRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        val chipsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(0, context.dp(10f), 0, context.dp(8f))
        }
        chipsScroll.addView(chipsRow)
        sheet.addView(chipsScroll)

        val list = LinearLayout(context).apply { orientation = VERTICAL }
        val listScroll = ScrollView(context).apply { addView(list) }
        sheet.addView(listScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        var localSetlistId = activeSetlistId
        lateinit var renderList: () -> Unit
        renderList = {
            list.removeAllViews()
            val items = if (localSetlistId > 0L) db.setlistSongs(localSetlistId) else db.songs()
            val setlist = setlists.firstOrNull { it.id == localSetlistId }
            total.text = "${items.size} músicas  •  ${formatMs(if (localSetlistId > 0L) db.setlistDurationMs(localSetlistId) else items.sumOf { it.durationMs })}"
            val setlistNote = setlist?.notes.orEmpty()
            note.text = setlistNote
            note.visibility = if (setlistNote.isBlank()) View.GONE else View.VISIBLE
            if (items.isEmpty()) {
                list.addView(label("Nenhuma música neste repertório.", 14f, Palette.MUTED).apply {
                    setPadding(0, context.dp(20f), 0, 0)
                })
            }
            items.forEachIndexed { index, item ->
                val isCurrent = item.id == selectedSong?.id
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(10f), context.dp(10f), context.dp(10f), context.dp(10f))
                    background = context.rounded(
                        if (isCurrent) Palette.SURFACE_RAISED else Palette.SURFACE_SOFT,
                        14f,
                        if (isCurrent) Palette.ACCENT else null,
                        1f
                    )
                    clickable(this) {
                        activeSetlistId = localSetlistId
                        songs = if (localSetlistId > 0L) db.setlistSongs(localSetlistId) else db.songs()
                        updateSetlistHeader()
                        applySong(item, loadService = true, autoplay = service?.isPlaying() == true)
                        dialog.dismiss()
                    }
                }
                val number = label("${index + 1}", 12f, if (isCurrent) Palette.ACCENT else Palette.MUTED, bold = true).apply {
                    gravity = Gravity.CENTER
                }
                row.addView(number, LinearLayout.LayoutParams(context.dp(28f), LinearLayout.LayoutParams.WRAP_CONTENT))
                val info = LinearLayout(context).apply { orientation = VERTICAL }
                info.addView(label(item.title, 15f, Palette.TEXT, bold = true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                info.addView(label(
                    buildString {
                        if (item.artist.isNotBlank()) append(item.artist).append("  •  ")
                        append("Tom ").append(item.musicalKey.ifBlank { item.originalKey }.ifBlank { "—" })
                        append("  •  ").append(item.bpm).append(" BPM")
                    },
                    11f,
                    Palette.MUTED
                ).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(info, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(label(formatMs(item.durationMs), 11f, Palette.MUTED))
                list.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(6f)
                })
            }
        }
        lateinit var renderChips: () -> Unit
        renderChips = {
            chipsRow.removeAllViews()
            fun addChip(id: Long, title: String) {
                val selected = localSetlistId == id
                val chip = label(title, 12f, if (selected) Palette.BG else Palette.TEXT_DIM, bold = selected).apply {
                    setPadding(context.dp(13f), context.dp(7f), context.dp(13f), context.dp(7f))
                    background = context.rounded(if (selected) Palette.ACCENT else Palette.SURFACE_SOFT, 50f)
                    clickable(this) {
                        localSetlistId = id
                        renderChips()
                        renderList()
                    }
                }
                chipsRow.addView(chip)
                chipsRow.addView(spaceView(6f))
            }
            addChip(0L, "Todas")
            setlists.forEach { addChip(it.id, it.name) }
        }
        renderChips()
        renderList()
        dialog.setContentView(sheet)
        dialog.show()
    }

    private fun addBlock(view: View, topMargin: Float, column: LinearLayout = rightContent) {
        column.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            this.topMargin = context.dp(topMargin)
        })
    }

    private fun label(textValue: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = textValue
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
        }

    private fun pillButton(textValue: String, action: () -> Unit): TextView =
        label(textValue, 13f, Palette.TEXT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(context.dp(12f), context.dp(7f), context.dp(12f), context.dp(7f))
            background = context.rounded(Palette.SURFACE_SOFT, 50f, Palette.BORDER, 1f)
            clickable(this) { action() }
        }

    private fun spaceView(sizeDp: Float): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(context.dp(sizeDp), 1)
    }

    private fun horizontalSpace(): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
    }

    private fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        padsLoopsPanel?.release()
        padsLoopsPanel = null
        service?.setListener(null)
        if (bound) {
            runCatching { context.unbindService(connection) }
            bound = false
        }
        super.onDetachedFromWindow()
    }
}


private class DoubleTapCardView(context: Context) : LinearLayout(context) {
    var onDoubleTapAction: (() -> Unit)? = null

    private val singleTapAction = Runnable { performClick() }
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val doubleTapSlop = ViewConfiguration.get(context).scaledDoubleTapSlop
    private var downX = 0f
    private var downY = 0f
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var lastTapAt = 0L
    private var moved = false
    private var doubleTapCandidate = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                moved = false
                val now = SystemClock.uptimeMillis()
                doubleTapCandidate = now - lastTapAt in 1L..800L &&
                    Math.abs(event.x - lastTapX) <= doubleTapSlop &&
                    Math.abs(event.y - lastTapY) <= doubleTapSlop
                if (doubleTapCandidate) removeCallbacks(singleTapAction)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!moved && (Math.abs(event.x - downX) > touchSlop || Math.abs(event.y - downY) > touchSlop)) {
                    moved = true
                    doubleTapCandidate = false
                    removeCallbacks(singleTapAction)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (moved) {
                    removeCallbacks(singleTapAction)
                    doubleTapCandidate = false
                    return true
                }
                removeCallbacks(singleTapAction)
                if (doubleTapCandidate) {
                    doubleTapCandidate = false
                    lastTapAt = 0L
                    performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                    post { onDoubleTapAction?.invoke() }
                } else {
                    lastTapAt = SystemClock.uptimeMillis()
                    lastTapX = event.x
                    lastTapY = event.y
                    postDelayed(singleTapAction, 300L)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(singleTapAction)
                doubleTapCandidate = false
                lastTapAt = 0L
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(singleTapAction)
        super.onDetachedFromWindow()
    }
}
