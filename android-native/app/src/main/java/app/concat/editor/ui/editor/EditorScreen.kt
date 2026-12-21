// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import android.app.Application
import androidx.compose.ui.res.stringResource
import app.concat.editor.R
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.AndroidExternalSurface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ProjectView
import app.concat.editor.concat
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ConcatIcon
import app.concat.editor.ui.components.IconAction
import app.concat.editor.ui.components.ToolButton
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.shortTimecode
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Dimens
import app.concat.editor.ui.theme.Motion
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import kotlinx.coroutines.delay

/** Which row of tools shows when nothing is selected. */
private enum class Menu { Root, Audio, Text }

/** A tool's options, open above the toolbar. */
private enum class Panel { Speed, Volume, Opacity, Fade, Crop, Mask, Animation, TextNew, TextEdit, Effects, Filters, Transitions, Aspect, Background, Captions, Speech, Voiceover, Stickers, Cover, Pauses, Fillers, Words, Repeats, Duck, Cutout, Levels, Voices, Sounds, Support, ClearVoice, Short, Clean, Zoom, Hook, Emoji, Bar, Beats, Censor, Publish, History, Layouts, Pacing }

/** The panels that belong to the selected clip, closed when it is let go. */
private val CLIP_PANELS = setOf(Panel.Speed, Panel.Volume, Panel.Opacity, Panel.Fade, Panel.Crop, Panel.Mask, Panel.Animation, Panel.TextEdit, Panel.Effects, Panel.Filters, Panel.Pauses, Panel.Fillers, Panel.Words, Panel.Repeats, Panel.Duck, Panel.Cutout, Panel.ClearVoice)

/** One tool of the bottom toolbar. */
private class Tool(val icon: ImageVector, val label: String, val enabled: Boolean = true, val active: Boolean = false, val onClick: () -> Unit)

/**
 * The editor: a top bar, the preview (at most about 42% of
 * the height: the timeline is the product), the transport, the timeline,
 * and a scrollable toolbar whose tools open their options in a panel
 * above it. [startTool] opens a panel at once ("captions", "speech").
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditorScreen(path: String, session: Int, onClosed: () -> Unit, startTool: String? = null, onAgents: () -> Unit = {}) {
    val application = LocalContext.current.applicationContext as Application
    val model: EditorViewModel = viewModel(
        key = "$path#$session",
        factory = viewModelFactory { initializer { EditorViewModel(application, path) } },
    )
    // The panels' own models, one each per open project: their jobs outlive the panel.
    val captions: CaptionsViewModel = viewModel(
        key = "$path#$session#captions",
        factory = viewModelFactory { initializer { CaptionsViewModel(application, path) } },
    )
    val speech: SpeechViewModel = viewModel(
        key = "$path#$session#speech",
        factory = viewModelFactory { initializer { SpeechViewModel(application, path) } },
    )
    val voiceover: VoiceoverViewModel = viewModel(
        key = "$path#$session#voiceover",
        factory = viewModelFactory { initializer { VoiceoverViewModel(application) } },
    )
    val pauses: PausesViewModel = viewModel(
        key = "$path#$session#pauses",
        factory = viewModelFactory { initializer { PausesViewModel(application, path) } },
    )
    val fillers: FillersViewModel = viewModel(
        key = "$path#$session#fillers",
        factory = viewModelFactory { initializer { FillersViewModel(application, path) } },
    )
    val duck: DuckViewModel = viewModel(
        key = "$path#$session#duck",
        factory = viewModelFactory { initializer { DuckViewModel(application, path) } },
    )
    val voices: MyVoicesViewModel = viewModel(
        key = "voices",
        factory = viewModelFactory { initializer { MyVoicesViewModel(application) } },
    )
    val auto: AutoViewModel = viewModel(
        key = "$path#$session#auto",
        factory = viewModelFactory { initializer { AutoViewModel(application, path, model) } },
    )
    val boost: BoostViewModel = viewModel(
        key = "$path#$session#boost",
        factory = viewModelFactory { initializer { BoostViewModel(application, path, model) } },
    )
    val ownVoices by voices.ui.collectAsStateWithLifecycle()
    val catalogue: CatalogueViewModel = viewModel(
        key = "catalogue",
        factory = viewModelFactory { initializer { CatalogueViewModel(application) } },
    )
    val ui by model.ui.collectAsStateWithLifecycle()
    val haptics = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(Menu.Root) }
    var panel by remember {
        mutableStateOf(
            when (startTool) {
                "captions" -> Panel.Captions
                "speech" -> Panel.Speech
                else -> null
            },
        )
    }
    var shownPanel by remember { mutableStateOf(panel) }
    if (panel != null) shownPanel = panel
    var catalogueShelf by remember { mutableStateOf<Shelf?>(null) }
    var catalogueAdjust by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var fullscreen by remember { mutableStateOf(false) }
    var inlineEdit by remember { mutableStateOf<String?>(null) }

    // Pause when the app is covered; save when it is no longer seen.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, model) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> model.pause()
                Lifecycle.Event.ON_STOP -> model.save()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    BackHandler {
        when {
            inlineEdit != null -> inlineEdit = null
            fullscreen -> fullscreen = false
            panel != null -> panel = null
            ui.selected != null -> model.select(null)
            menu != Menu.Root -> menu = Menu.Root
            else -> model.close(onClosed)
        }
    }

    val pickVisual = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
        model.import(uris, audio = false)
    }
    val pickOverlay = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        model.importOverlay(uris)
    }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        model.import(uris, audio = true)
    }
    // The layout whose second picture is being picked.
    var layout by remember { mutableStateOf<Layout?>(null) }
    val pickLayout = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val chosen = layout
        layout = null
        if (uri != null && chosen != null) model.applyLayout(chosen, uri)
    }
    val pickReplacement = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        model.replace(uri)
    }
    val pickCover = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        model.setCoverPicture(uri)
    }
    val pickBackdrop = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        model.setBackdrop(uri)
    }
    var wanting by remember { mutableStateOf<Wanted?>(null) }
    // The picture wanted that photos from the internet are being searched for.
    var searching by remember { mutableStateOf<Wanted?>(null) }
    val pickWanted = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        wanting?.let { model.placeWanted(it, uri) }
        wanting = null
    }
    val pickReplacementSound = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        model.replace(uri)
    }
    fun addMedia() = pickVisual.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))

    val view = ui.view
    // Opened for captions on a project with nothing in it to caption (the
    // home's Auto captions): the video is asked for first, then the
    // captions open on it. Cancelling the pick still opens the captions.
    var askedForVideo by remember { mutableStateOf(startTool != "captions") }
    val pickForCaptions = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) model.import(listOf(uri), audio = false)
        panel = Panel.Captions
    }
    LaunchedEffect(view != null) {
        if (askedForVideo || view == null) return@LaunchedEffect
        askedForVideo = true
        if (view.clips.none { it.kind.hasSound }) {
            panel = null
            pickForCaptions.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }
    }
    val coverImage = remember(ui.cover) { ui.cover?.asImageBitmap() }
    val selected = view?.clip(ui.selected)
    val mainTrackId = view?.let { v -> v.tracks.getOrNull(mainTrackIndex(v))?.id }
    val spokenTrackId = view?.let { spokenTrack(it, mainTrackId) }

    // A clip's panels go when the clip does.
    LaunchedEffect(selected?.id) {
        if (selected == null && panel in CLIP_PANELS) panel = null
        if (selected != null && panel == Panel.TextNew) panel = null
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(ConcatColors.page).safeDrawingPadding()) {
        val total = maxHeight
        val imeVisible = WindowInsets.isImeVisible
        val previewHeight: Dp = if (fullscreen) total - Dimens.topBar - Dimens.transport else total * Dimens.PREVIEW_SHARE
        Column(Modifier.fillMaxSize()) {
            TopBar(
                name = view?.name ?: "",
                resolution = view?.let { resolutionLabel(it) } ?: "",
                canExport = view != null && view.clips.isNotEmpty(),
                onClose = { model.close(onClosed) },
                onRename = { renaming = true },
                onExport = { exporting = true },
            )

            // The preview, letterboxed on the page.
            BoxWithConstraints(
                Modifier.fillMaxWidth().height(previewHeight).padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (view != null) {
                    val aspect = if (view.height > 0) view.width.toFloat() / view.height else 9f / 16f
                    val roomW = maxWidth - 24.dp
                    val roomH = maxHeight
                    val (w, h) = if (roomW / roomH > aspect) Pair(roomH * aspect, roomH) else Pair(roomW, roomW / aspect)
                    Box(Modifier.size(w, h).background(Color.Black)) {
                        PreviewSurface(model, Modifier.fillMaxSize())
                        if (ui.previewSlower) SlowerPreviewNote(Modifier.align(Alignment.BottomCenter))
                        PreviewOverlay(
                            view = view,
                            position = ui.position,
                            selected = if (inlineEdit != null) null else ui.selected,
                            mainTrackId = mainTrackId,
                            bounds = ui.bounds,
                            onSelect = {
                                model.select(it)
                                if (it != null) menu = Menu.Root
                            },
                            onCommit = { id, p -> model.setTransform(id, p.scale, p.offsetX, p.offsetY, p.rotation) },
                            onEditText = {
                                model.pause()
                                inlineEdit = it
                            },
                        )
                        inlineEdit?.let { id ->
                            view.clip(id)?.let { clip ->
                                InlineTextEditor(clip, w, h, onDone = { content ->
                                    val style = clip.text
                                    model.saveText(
                                        clip.id, content,
                                        style?.optDouble("fontSize", 0.07) ?: 0.07,
                                        style?.optString("color", "#ffffff") ?: "#ffffff",
                                    )
                                    inlineEdit = null
                                })
                            }
                        }
                    }
                }
            }

            Transport(
                position = ui.position,
                duration = view?.duration ?: 0.0,
                playing = ui.playing,
                canUndo = view?.canUndo == true,
                canRedo = view?.canRedo == true,
                keyframe = selected?.takeIf { it.placeable }?.let { clip ->
                    val at = ((ui.position - clip.start) / clip.duration.coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)
                    clip.keyedAt(at, 0.5 / ((view?.fps ?: 30.0) * clip.duration.coerceAtLeast(1e-6)))
                },
                fullscreen = fullscreen,
                onPlay = model::togglePlay,
                onUndo = model::undo,
                onRedo = model::redo,
                onHistory = { panel = if (panel == Panel.History) null else Panel.History },
                onKeyframe = model::toggleKeyframe,
                onFullscreen = { fullscreen = !fullscreen },
            )

            if (!fullscreen) {
                // Clipped, so a panel sliding up never draws over the toolbar.
                BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).clipToBounds()) {
                    val room = maxHeight
                    if (view != null) {
                        Timeline(
                            view = view,
                            projectPath = path,
                            media = application.concat.media,
                            position = ui.position,
                            selected = ui.selected,
                            onScrub = model::scrubTo,
                            onSelect = {
                                model.select(it)
                                if (it != null) menu = Menu.Root
                            },
                            onMove = model::move,
                            onTrim = model::trim,
                            onAddMedia = ::addMedia,
                            onTransition = { next ->
                                model.select(next)
                                panel = Panel.Transitions
                            },
                            onMuteTrack = model::setTrackSoundMuted,
                            onCover = {
                                model.select(null)
                                panel = Panel.Cover
                            },
                            cover = coverImage,
                        )
                    }
                    PanelSlot(visible = panel != null, modifier = Modifier.align(Alignment.BottomCenter)) {
                        Box(Modifier.fillMaxWidth().heightIn(max = room)) {
                            val close = { panel = null }
                            when (shownPanel) {
                                Panel.Speed -> selected?.let { SpeedPanel(it, model::setSpeed, close) }
                                Panel.Volume -> selected?.let { VolumePanel(it, model::setVolume, model::toggleMute, close) }
                                Panel.Opacity -> selected?.let { OpacityPanel(it, model::setOpacity, close) }
                                Panel.Fade -> selected?.let { FadePanel(it, model::setFades, close) }
                                Panel.Crop -> selected?.let { CropPanel(it, { patch -> model.setLook(R.string.clipInspector_crop, patch) }, close) }
                                Panel.Mask -> selected?.let { MaskPanel(it, { patch -> model.setLook(R.string.mask_title, patch) }, close) }
                                Panel.Animation -> selected?.let { AnimationPanel(it, { patch -> model.setLook(R.string.phoneClipLook_animation, patch) }, close) }
                                Panel.TextNew -> TextPanel(null, { c, s, col, wt -> model.saveText(null, c, s, col, wt) }, close)
                                Panel.TextEdit -> selected?.let { clip ->
                                    TextPanel(
                                        clip,
                                        { c, s, col, wt -> model.saveText(clip.id, c, s, col, wt) },
                                        close,
                                        caption = view?.tracks?.firstOrNull { it.id == clip.trackId }?.captions != null,
                                        onStyle = { model.useStyle(clip.id, it) },
                                    )
                                }
                                Panel.Effects -> PackagePanel(Shelf.Effects, catalogue, model, onMore = {
                                    catalogueAdjust = false
                                    catalogueShelf = Shelf.Effects
                                }, onClose = close)
                                Panel.Filters -> PackagePanel(Shelf.Filters, catalogue, model, onMore = {
                                    catalogueAdjust = false
                                    catalogueShelf = Shelf.Filters
                                }, onClose = close)
                                Panel.Transitions -> PackagePanel(Shelf.Transitions, catalogue, model, onMore = {
                                    catalogueAdjust = false
                                    catalogueShelf = Shelf.Transitions
                                }, onClose = close)
                                Panel.Aspect -> view?.let { v -> AspectPanel(v, auto, { model.setAspect(it.width, it.height) }, close) }
                                Panel.Background -> BackgroundPanel(model::setBackground, close)
                                Panel.Cover -> CoverPanel(
                                    ui.cover,
                                    named = view?.cover != null,
                                    onFrame = model::setCoverFrame,
                                    onPicture = { pickCover.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                    onReset = model::resetCover,
                                    auto = auto,
                                    onPick = model::setCoverAt,
                                    onClose = close,
                                )
                                Panel.Stickers -> StickersPanel(ui.stickers, { card -> model.addSticker(card, stickerName(application, card)) }, close)
                                Panel.Captions -> CaptionsSheet(captions, model, preferClip = selected?.id, onDismiss = close)
                                Panel.Pauses -> PausesPanel(pauses, model, selected, view?.clips.orEmpty(), view?.fps ?: 30.0, close)
                                Panel.Fillers -> FillersPanel(fillers, model, selected, view?.clips.orEmpty(), view?.fps ?: 30.0, close)
                                Panel.Words -> WordsPanel(fillers, model, selected, view?.clips.orEmpty(), view?.fps ?: 30.0, close)
                                Panel.Repeats -> RepeatsPanel(fillers, model, selected, view?.clips.orEmpty(), view?.fps ?: 30.0, close)
                                Panel.Duck -> if (view != null) selected?.let { DuckPanel(duck, model, it, view, close) }
                                Panel.Cutout -> selected?.let {
                                    CutoutPanel(it, ui.cutting, model, onBackdrop = {
                                        pickBackdrop.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                                    }, onClose = close)
                                }
                                Panel.ClearVoice -> if (view != null) selected?.let { ClearVoicePanel(it, view, auto, close) }
                                Panel.Short -> if (view != null) ShortPanel(view, ui.position, auto, onAgents, close)
                                Panel.Clean -> CleanPanel(auto, boost, model, close)
                                Panel.Zoom -> ZoomPanel(boost, close)
                                Panel.Layouts -> LayoutsPanel(
                                    view?.clips?.any { it.kind == ClipKind.Video || it.kind == ClipKind.Image } == true,
                                    onPick = {
                                        layout = it
                                        panel = null
                                        pickLayout.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                                    },
                                    onClose = close,
                                )
                                Panel.Pacing -> if (view != null) PacingPanel(
                                    view, onGo = model::scrubTo, onZoom = { panel = Panel.Zoom }, onPictures = { panel = Panel.Support },
                                    onTitle = { panel = Panel.TextNew }, onHook = { panel = Panel.Hook }, onClose = close,
                                )
                                Panel.Hook -> HookPanel(boost, close)
                                Panel.Emoji -> EmojiPanel(boost, close)
                                Panel.History -> HistoryPanel(view, model, close)
                                Panel.Bar -> BarPanel(boost, close)
                                Panel.Beats -> BeatsPanel(boost, close)
                                Panel.Censor -> CensorPanel(boost, close)
                                Panel.Publish -> PublishPanel(boost, path, onExport = { exporting = true }, onClose = close)
                                Panel.Levels -> if (view != null) LevelsPanel(view, model, ui.measuring, close)
                                Panel.Speech -> {
                                    LaunchedEffect(Unit) { voices.refresh() }
                                    SpeechSheet(speech, model, ownVoices.voices, onVoices = { panel = Panel.Voices }, onDismiss = close)
                                }
                                Panel.Sounds -> SoundsPanel(model::placeEffect, close)
                                Panel.Support -> {
                                    LaunchedEffect(Unit) { model.readWanted() }
                                    SupportPanel(ui.wanted, model, onPick = {
                                        wanting = it
                                        pickWanted.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                                    }, onAgents = onAgents, onClose = close, onSearch = { searching = it })
                                }
                                Panel.Voices -> {
                                    // The clip to take a voice from: the selected one, or the one that speaks under the playhead.
                                    val spoken = selected?.takeIf { it.kind.hasSound }
                                        ?: view?.clips?.firstOrNull { it.kind.hasSound && !it.muted && it.trackId == spokenTrackId && ui.position >= it.start && ui.position < it.end }
                                    MyVoicesPanel(voices, model, spoken, spoken?.let { view?.mediaOf(it)?.path }, onUse = {
                                        speech.chooseOwn(it)
                                        panel = Panel.Speech
                                    }, onClose = close)
                                }
                                Panel.Voiceover -> VoiceoverSheet(voiceover, model, onDismiss = close)
                                null -> Unit
                            }
                        }
                    }
                }

                if (!imeVisible) {
                    val tools = toolsFor(
                        selected = selected,
                        menu = menu,
                        mainTrackId = mainTrackId,
                        spokenTrackId = spokenTrackId,
                        panel = panel,
                        actions = ToolActions(
                            agents = onAgents,
                            openPanel = { panel = if (panel == it) null else it },
                            setMenu = { menu = it },
                            deselect = {
                                model.select(null)
                                panel = null
                            },
                            addMedia = ::addMedia,
                            addOverlay = { pickOverlay.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
                            addAudio = { pickAudio.launch(arrayOf("audio/*")) },
                            replace = { sound ->
                                if (sound) pickReplacementSound.launch(arrayOf("audio/*"))
                                else pickReplacement.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                            },
                            reversing = ui.reversing,
                            view = view,
                            selectMain = { model.selectAtPlayhead(mainTrackId) },
                            selectSpoken = { model.selectAtPlayhead(spokenTrackId) },
                            cutting = ui.cutting,
                            split = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                model.split()
                            },
                            catalogue = { shelf, adjust ->
                                catalogueAdjust = adjust
                                catalogueShelf = shelf
                            },
                            simple = SimpleMode.isOn(application),
                            leaveSimple = { SimpleMode.set(application, false) },
                            model = model,
                        ),
                    )
                    Toolbar(tools, key = "${selected?.kind}-${selected != null}-$menu")
                }
            }
        }

        // What the editor has to say, for a moment, over the bottom of the preview.
        ui.message?.let { message ->
            LaunchedEffect(message) {
                delay(3500)
                model.dismissMessage()
            }
            Box(
                Modifier.align(Alignment.TopCenter).padding(top = Dimens.topBar + previewHeight - 52.dp).padding(horizontal = Spacing.xl)
                    .clip(RoundedCornerShape(Radii.lg)).background(ConcatColors.raised).clickable { model.dismissMessage() }
                    .padding(horizontal = Spacing.lg, vertical = 10.dp),
            ) { Text(message, style = ConcatType.label, color = ConcatColors.fg, textAlign = TextAlign.Center) }
        }
    }

    catalogueShelf?.let { shelf ->
        CatalogueSheet(shelf, catalogue, model, catalogueAdjust, onDismiss = { catalogueShelf = null })
    }
    searching?.let { one ->
        val view = ui.view
        StockSheet(one, tall = view == null || view.height >= view.width, onChosen = { file ->
            searching = null
            model.placeWantedFile(one, file)
        }, onDismiss = { searching = null })
    }
    if (exporting) {
        ExportSheet(
            model,
            onGo = { problem ->
                exporting = false
                model.select(problem.clip)
                model.scrubTo(problem.at)
            },
            onDismiss = { exporting = false },
            onBoth = { choice -> auto.exportBoth(choice) },
        )
    }
    if (renaming && view != null) {
        RenameDialog(view.name, onDismiss = { renaming = false }) {
            model.rename(it)
            renaming = false
        }
    }
}

/** Where a tool's panel slides up from the toolbar, and back down. */
@Composable
private fun PanelSlot(visible: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInVertically(Motion.tweenMedium()) { it } + fadeIn(Motion.tweenShort()),
        exit = slideOutVertically(Motion.tweenShort()) { it } + fadeOut(Motion.tweenShort()),
    ) { content() }
}

/** The lane to look for speech on: the main one if it sounds, else the one whose videos, or then sounds, last longest. */
internal fun spokenTrack(view: ProjectView, main: String?): String? {
    fun longest(kind: ClipKind) = view.clips.filter { it.kind == kind && !it.muted }.groupBy { it.trackId }.maxByOrNull { (_, on) -> on.sumOf { it.duration } }?.key
    if (view.clips.any { it.trackId == main && it.kind.hasSound && !it.muted }) return main
    return longest(ClipKind.Video) ?: main
}

private fun resolutionLabel(view: ProjectView): String = when (minOf(view.width, view.height)) {
    in 2000..Int.MAX_VALUE -> "4K"
    in 1300..1999 -> "2K"
    in 1000..1299 -> "1080P"
    in 700..999 -> "720P"
    else -> "${minOf(view.width, view.height)}P"
}

@Composable
private fun TopBar(
    name: String,
    resolution: String,
    canExport: Boolean,
    onClose: () -> Unit,
    onRename: () -> Unit,
    onExport: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(Dimens.topBar).padding(horizontal = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconAction(ConcatIcons.Close, stringResource(R.string.phoneEditor_saveAndClose), onClose)
        Box(Modifier.weight(1f).fillMaxHeight().clickable(onClickLabel = stringResource(R.string.phoneCommon_rename), onClick = onRename), contentAlignment = Alignment.CenterStart) {
            Text(name, style = ConcatType.heading, color = ConcatColors.fg, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = Spacing.sm))
        }
        if (resolution.isNotEmpty()) {
            Box(
                Modifier.height(28.dp).clip(RoundedCornerShape(Radii.sm)).border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(Radii.sm))
                    .clickable(onClickLabel = stringResource(R.string.phoneEditor_exportSettings), onClick = onExport).padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(resolution, style = ConcatType.badge.copy(fontSize = 11.sp), color = ConcatColors.fg)
                    ConcatIcon(ConcatIcons.ChevronDown, tint = ConcatColors.fgMuted, size = 14.dp)
                }
            }
        }
        Spacer(Modifier.width(Spacing.sm))
        AccentButton(stringResource(R.string.common_export), onExport, enabled = canExport, height = 32.dp, modifier = Modifier.padding(end = Spacing.xs))
    }
}

@Composable
private fun Transport(
    position: Double,
    duration: Double,
    playing: Boolean,
    canUndo: Boolean,
    canRedo: Boolean,
    keyframe: Boolean?,
    fullscreen: Boolean,
    onPlay: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onHistory: () -> Unit,
    onKeyframe: () -> Unit,
    onFullscreen: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().height(Dimens.transport).padding(horizontal = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            IconAction(ConcatIcons.Undo, stringResource(R.string.studio_undo), onUndo, enabled = canUndo, size = 20.dp, box = 38.dp)
            IconAction(ConcatIcons.Redo, stringResource(R.string.studio_redo), onRedo, enabled = canRedo, size = 20.dp, box = 38.dp)
            IconAction(ConcatIcons.Clock, stringResource(R.string.phoneHistory_title), onHistory, enabled = canUndo || canRedo, size = 18.dp, box = 34.dp)
            if (keyframe != null) {
                IconAction(
                    if (keyframe) ConcatIcons.KeyframeFilled else ConcatIcons.Keyframe,
                    stringResource(R.string.phoneEditor_keyframe),
                    onKeyframe,
                    tint = if (keyframe) ConcatColors.accent else ConcatColors.fg,
                    size = 18.dp,
                    box = 38.dp,
                )
            }
        }
        IconAction(
            if (playing) ConcatIcons.Pause else ConcatIcons.Play,
            stringResource(if (playing) R.string.previewPane_pause else R.string.previewPane_play),
            onPlay,
            modifier = Modifier.clip(CircleShape).background(if (duration > 0) ConcatColors.accent else ConcatColors.raised),
            enabled = duration > 0,
            tint = if (duration > 0) ConcatColors.onAccent else ConcatColors.fg,
            size = 22.dp,
            box = 46.dp,
        )
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = ConcatColors.accent)) { append(shortTimecode(position)) }
                    withStyle(SpanStyle(color = ConcatColors.fgDim)) { append(" / " + shortTimecode(duration)) }
                },
                style = ConcatType.timecode,
                maxLines = 1,
            )
            IconAction(ConcatIcons.Maximize, stringResource(if (fullscreen) R.string.phoneEditor_leaveFullScreen else R.string.phoneEditor_fullScreen), onFullscreen, size = 18.dp, box = 38.dp,
                tint = if (fullscreen) ConcatColors.accent else ConcatColors.fg)
        }
    }
}

@Composable
private fun Toolbar(tools: List<Tool>, key: String) {
    // A floating bar: rounded, clear of the screen's edges.
    Box(
        Modifier.fillMaxWidth().height(Dimens.toolbar).padding(start = Spacing.sm, end = Spacing.sm, top = Spacing.xs, bottom = Spacing.xs)
            .clip(RoundedCornerShape(Radii.xl)).background(ConcatColors.launchRaised)
            .border(1.dp, ConcatColors.line, RoundedCornerShape(Radii.xl)),
    ) {
        // Keyed by what is selected, not by the tools' states, so a tool
        // lighting up does not swap the row (and lose its scroll).
        Crossfade(targetState = key, animationSpec = Motion.tweenShort(), label = "toolbar") { _ ->
            val shown = tools
            Row(
                Modifier.fillMaxSize().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.xs, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((i, tool) in shown.withIndex()) {
                    if (i == 0 && tool.label.isEmpty()) {
                        // The way back: a narrow chevron and a rule after it.
                        Box(
                            Modifier.width(44.dp).fillMaxHeight().clip(RoundedCornerShape(Radii.md)).clickable(onClickLabel = stringResource(R.string.phoneCommon_back), onClick = tool.onClick),
                            contentAlignment = Alignment.Center,
                        ) { ConcatIcon(tool.icon, size = 22.dp, label = stringResource(R.string.phoneCommon_back)) }
                        Box(Modifier.width(1.dp).height(32.dp).background(ConcatColors.lineStrong))
                        Spacer(Modifier.width(Spacing.xs))
                    } else {
                        ToolButton(tool.icon, tool.label, tool.onClick, active = tool.active, enabled = tool.enabled)
                    }
                }
            }
        }
    }
}

private class ToolActions(
    /** The AI agents' screen, over this one. */
    val agents: () -> Unit,
    val openPanel: (Panel) -> Unit,
    val setMenu: (Menu) -> Unit,
    val deselect: () -> Unit,
    val addMedia: () -> Unit,
    val addOverlay: () -> Unit,
    val addAudio: () -> Unit,
    /** A file picked to stand in for the selected clip's: a sound file when true. */
    val replace: (Boolean) -> Unit,
    /** The clip a reverse is being written for, and how far it is. */
    val reversing: Pair<String, Float>?,
    /** The project as it stands: which files are a template's slots. */
    val view: ProjectView?,
    val selectMain: () -> Unit,
    /** The same on the lane where somebody speaks, which a backdrop put under it is not. */
    val selectSpoken: () -> Unit,
    /** Backgrounds being taken away, and how far that is. */
    val cutting: Cutting?,
    val split: () -> Unit,
    val catalogue: (Shelf, Boolean) -> Unit,
    val model: EditorViewModel,
    /** Only the main tools, and a button for the rest. */
    val simple: Boolean = false,
    /** Every tool again: simple mode off. */
    val leaveSimple: () -> Unit = {},
)

/** The toolbar for what is selected (or the menu open when nothing is): only what the engine does. */
@Composable
private fun toolsFor(selected: Clip?, menu: Menu, mainTrackId: String?, spokenTrackId: String?, panel: Panel?, actions: ToolActions): List<Tool> {
    val a = actions
    val m = a.model
    fun open(which: Panel) = { a.openPanel(which) }
    if (selected == null) {
        return when (menu) {
            Menu.Root -> if (a.simple) listOf(
                Tool(ConcatIcons.Check, stringResource(R.string.phoneClean_title), active = panel == Panel.Clean, onClick = open(Panel.Clean)),
                Tool(ConcatIcons.Razor, stringResource(R.string.titleBar_edit), onClick = a.selectMain),
                Tool(ConcatIcons.Rows, stringResource(R.string.captions_captions), active = panel == Panel.Captions, onClick = open(Panel.Captions)),
                Tool(ConcatIcons.TextMark, stringResource(R.string.common_text)) { a.setMenu(Menu.Text) },
                Tool(ConcatIcons.Music, stringResource(R.string.common_audio)) { a.setMenu(Menu.Audio) },
                Tool(ConcatIcons.Import, stringResource(R.string.common_media), onClick = a.addMedia),
                Tool(ConcatIcons.Maximize, stringResource(R.string.phoneShort_title), active = panel == Panel.Short, onClick = open(Panel.Short)),
                Tool(ConcatIcons.ArrowUpRight, stringResource(R.string.phonePublish_title), active = panel == Panel.Publish, onClick = open(Panel.Publish)),
                Tool(ConcatIcons.More, stringResource(R.string.phoneSimple_more), onClick = a.leaveSimple),
            ) else listOf(
                Tool(ConcatIcons.Agent, stringResource(R.string.phoneAgents_tool), onClick = a.agents),
                Tool(ConcatIcons.Razor, stringResource(R.string.titleBar_edit), onClick = a.selectMain),
                Tool(ConcatIcons.Check, stringResource(R.string.phoneClean_title), active = panel == Panel.Clean, onClick = open(Panel.Clean)),
                Tool(ConcatIcons.Wand, stringResource(R.string.phonePauses_title), active = panel == Panel.Pauses) {
                    a.selectSpoken()
                    a.openPanel(Panel.Pauses)
                },
                Tool(ConcatIcons.Eraser, stringResource(R.string.phoneFillers_title), active = panel == Panel.Fillers) {
                    a.selectSpoken()
                    a.openPanel(Panel.Fillers)
                },
                Tool(ConcatIcons.Razor, stringResource(R.string.phoneFillers_here)) { m.cutSoundHere(spokenTrackId) },
                Tool(ConcatIcons.Book, stringResource(R.string.phoneText_title), active = panel == Panel.Words) {
                    a.selectSpoken()
                    a.openPanel(Panel.Words)
                },
                Tool(ConcatIcons.Copy, stringResource(R.string.phoneRepeats_title), active = panel == Panel.Repeats) {
                    a.selectSpoken()
                    a.openPanel(Panel.Repeats)
                },
                Tool(ConcatIcons.Maximize, stringResource(R.string.phoneShort_title), active = panel == Panel.Short, onClick = open(Panel.Short)),
                Tool(ConcatIcons.Search, stringResource(R.string.phoneZoom_tool), active = panel == Panel.Zoom, onClick = open(Panel.Zoom)),
                Tool(ConcatIcons.TextMark, stringResource(R.string.phoneHook_tool), active = panel == Panel.Hook, onClick = open(Panel.Hook)),
                Tool(ConcatIcons.Sticker, stringResource(R.string.phoneEmoji_tool), active = panel == Panel.Emoji, onClick = open(Panel.Emoji)),
                Tool(ConcatIcons.Minus, stringResource(R.string.phoneBar_tool), active = panel == Panel.Bar, onClick = open(Panel.Bar)),
                Tool(ConcatIcons.Clock, stringResource(R.string.phoneBeats_tool), active = panel == Panel.Beats, onClick = open(Panel.Beats)),
                Tool(ConcatIcons.VolumeOff, stringResource(R.string.phoneCensor_title), active = panel == Panel.Censor, onClick = open(Panel.Censor)),
                Tool(ConcatIcons.ArrowUpRight, stringResource(R.string.phonePublish_title), active = panel == Panel.Publish, onClick = open(Panel.Publish)),
                Tool(ConcatIcons.Music, stringResource(R.string.common_audio)) { a.setMenu(Menu.Audio) },
                Tool(ConcatIcons.TextMark, stringResource(R.string.common_text)) { a.setMenu(Menu.Text) },
                Tool(ConcatIcons.Sticker, stringResource(R.string.mediaPane_stickers), active = panel == Panel.Stickers, onClick = open(Panel.Stickers)),
                Tool(ConcatIcons.Image, stringResource(R.string.phoneEditor_overlay), onClick = a.addOverlay),
                Tool(ConcatIcons.Split, stringResource(R.string.phoneLayouts_title), active = panel == Panel.Layouts, onClick = open(Panel.Layouts)),
                Tool(ConcatIcons.Waveform, stringResource(R.string.phonePacing_title), active = panel == Panel.Pacing, onClick = open(Panel.Pacing)),
                Tool(ConcatIcons.Film, stringResource(R.string.phoneSupport_title), active = panel == Panel.Support, onClick = open(Panel.Support)),
                Tool(ConcatIcons.Sparkle, stringResource(R.string.common_effects), active = panel == Panel.Effects) {
                    a.selectMain()
                    a.openPanel(Panel.Effects)
                },
                Tool(ConcatIcons.Filter, stringResource(R.string.mediaPane_filters), active = panel == Panel.Filters) {
                    a.selectMain()
                    a.openPanel(Panel.Filters)
                },
                Tool(ConcatIcons.Rows, stringResource(R.string.captions_captions), active = panel == Panel.Captions, onClick = open(Panel.Captions)),
                Tool(ConcatIcons.Transition, stringResource(R.string.mediaPane_transitions), active = panel == Panel.Transitions, onClick = open(Panel.Transitions)),
                Tool(ConcatIcons.Fit, stringResource(R.string.phoneEditor_aspect), active = panel == Panel.Aspect, onClick = open(Panel.Aspect)),
                Tool(ConcatIcons.Slot, stringResource(R.string.clipInspector_background), active = panel == Panel.Background, onClick = open(Panel.Background)),
                Tool(ConcatIcons.Sliders, stringResource(R.string.common_adjust)) {
                    a.selectMain()
                    a.catalogue(Shelf.Effects, true)
                },
                Tool(ConcatIcons.Sun, stringResource(R.string.phoneColour_title), onClick = m::autoColour),
                Tool(ConcatIcons.Meter, stringResource(R.string.phoneLevels_title), active = panel == Panel.Levels, onClick = open(Panel.Levels)),
                Tool(ConcatIcons.Import, stringResource(R.string.common_media), onClick = a.addMedia),
            )
            Menu.Audio -> listOf(
                Tool(ConcatIcons.ChevronLeft, "") { a.setMenu(Menu.Root) },
                Tool(ConcatIcons.Import, stringResource(R.string.sounds_sounds), onClick = a.addAudio),
                Tool(ConcatIcons.Music, stringResource(R.string.phoneSounds_title), active = panel == Panel.Sounds, onClick = open(Panel.Sounds)),
                Tool(ConcatIcons.Meter, stringResource(R.string.phoneLevels_title), active = panel == Panel.Levels, onClick = open(Panel.Levels)),
                Tool(ConcatIcons.Mic, stringResource(R.string.voiceover_title), active = panel == Panel.Voiceover, onClick = open(Panel.Voiceover)),
                Tool(ConcatIcons.Waveform, stringResource(R.string.speech_textToSpeech), active = panel == Panel.Speech, onClick = open(Panel.Speech)),
                Tool(ConcatIcons.Mic, stringResource(R.string.phoneVoices_title), active = panel == Panel.Voices, onClick = open(Panel.Voices)),
                Tool(ConcatIcons.Rows, stringResource(R.string.captions_captions), active = panel == Panel.Captions, onClick = open(Panel.Captions)),
            )
            Menu.Text -> listOf(
                Tool(ConcatIcons.ChevronLeft, "") { a.setMenu(Menu.Root) },
                Tool(ConcatIcons.Plus, stringResource(R.string.phonePanels_addText), active = panel == Panel.TextNew, onClick = open(Panel.TextNew)),
                Tool(ConcatIcons.Rows, stringResource(R.string.mediaPane_autoCaptions), active = panel == Panel.Captions, onClick = open(Panel.Captions)),
                Tool(ConcatIcons.Waveform, stringResource(R.string.speech_textToSpeech), active = panel == Panel.Speech, onClick = open(Panel.Speech)),
                Tool(ConcatIcons.Mic, stringResource(R.string.phoneVoices_title), active = panel == Panel.Voices, onClick = open(Panel.Voices)),
            )
        }
    }
    val back = Tool(ConcatIcons.ChevronLeft, "", onClick = a.deselect)
    if (selected.kind == ClipKind.Transition) {
        return listOf(
            back,
            Tool(ConcatIcons.Transition, stringResource(R.string.phoneEditor_change), active = panel == Panel.Transitions, onClick = open(Panel.Transitions)),
            Tool(ConcatIcons.Sliders, stringResource(R.string.common_adjust)) { a.catalogue(Shelf.Transitions, true) },
            Tool(ConcatIcons.Copy, stringResource(R.string.studio_duplicate), onClick = m::duplicate),
            Tool(ConcatIcons.Trash, stringResource(R.string.common_delete), onClick = m::delete),
        )
    }
    val picture = selected.kind == ClipKind.Video || selected.kind == ClipKind.Image
    val sound = selected.kind == ClipKind.Video || selected.kind == ClipKind.Audio
    val moved = selected.scale != 1.0 || selected.offsetX != 0.0 || selected.offsetY != 0.0 || selected.rotation != 0.0
    return buildList {
        add(back)
        if (selected.kind == ClipKind.Audio) add(Tool(ConcatIcons.Waveform, stringResource(R.string.phoneDuck_title), active = panel == Panel.Duck, onClick = open(Panel.Duck)))
        if (selected.kind == ClipKind.Text) add(Tool(ConcatIcons.TextMark, stringResource(R.string.titleBar_edit), active = panel == Panel.TextEdit, onClick = open(Panel.TextEdit)))
        add(Tool(ConcatIcons.Split, stringResource(R.string.phoneEditor_split), onClick = a.split))
        if (picture) {
            val done = a.cutting?.takeIf { selected.cutout != null }?.fraction
            val label = stringResource(R.string.clipInspector_removeBackground) + if (done != null) " ${(done * 100).toInt()}%" else ""
            add(Tool(ConcatIcons.Brush, label, active = selected.cutout != null || panel == Panel.Cutout, onClick = open(Panel.Cutout)))
            add(Tool(ConcatIcons.Sun, stringResource(R.string.phoneColour_title), onClick = m::autoColour))
        }
        if (sound) add(Tool(ConcatIcons.Mic, stringResource(R.string.phoneClear_title), active = selected.noise != null || panel == Panel.ClearVoice, onClick = open(Panel.ClearVoice)))
        if (sound) add(Tool(ConcatIcons.Wand, stringResource(R.string.phonePauses_title), active = panel == Panel.Pauses, onClick = open(Panel.Pauses)))
        if (sound) add(Tool(ConcatIcons.Eraser, stringResource(R.string.phoneFillers_title), active = panel == Panel.Fillers, onClick = open(Panel.Fillers)))
        if (sound) add(Tool(ConcatIcons.Razor, stringResource(R.string.phoneFillers_here)) { m.cutSoundHere(selected.trackId) })
        if (sound) add(Tool(ConcatIcons.Book, stringResource(R.string.phoneText_title), active = panel == Panel.Words, onClick = open(Panel.Words)))
        if (sound) add(Tool(ConcatIcons.Copy, stringResource(R.string.phoneRepeats_title), active = panel == Panel.Repeats, onClick = open(Panel.Repeats)))
        if (selected.kind != ClipKind.Text) add(Tool(ConcatIcons.SpeedConstant, stringResource(R.string.common_speed), active = panel == Panel.Speed, onClick = open(Panel.Speed)))
        if (sound) add(Tool(ConcatIcons.Volume, stringResource(R.string.phoneCommon_volume), active = panel == Panel.Volume, onClick = open(Panel.Volume)))
        if (sound) add(Tool(ConcatIcons.Curves, stringResource(R.string.motion_fade), active = panel == Panel.Fade, onClick = open(Panel.Fade)))
        add(Tool(ConcatIcons.Trash, stringResource(R.string.common_delete), onClick = m::delete))
        add(Tool(ConcatIcons.Copy, stringResource(R.string.studio_duplicate), onClick = m::duplicate))
        add(Tool(ConcatIcons.Sparkle, stringResource(R.string.common_effects), active = panel == Panel.Effects, onClick = open(Panel.Effects)))
        if (selected.kind != ClipKind.Audio) add(Tool(ConcatIcons.Filter, stringResource(R.string.mediaPane_filters), active = panel == Panel.Filters, onClick = open(Panel.Filters)))
        add(Tool(ConcatIcons.Sliders, stringResource(R.string.common_adjust)) { a.catalogue(Shelf.Effects, true) })
        if (selected.kind != ClipKind.Audio) add(Tool(ConcatIcons.Eye, stringResource(R.string.common_opacity), active = panel == Panel.Opacity, onClick = open(Panel.Opacity)))
        if (picture) add(Tool(ConcatIcons.FlipH, stringResource(R.string.motion_flip), active = selected.flipH, onClick = m::flip))
        if (selected.placeable) add(Tool(ConcatIcons.Wand, stringResource(R.string.phoneClipLook_animation), active = panel == Panel.Animation, onClick = open(Panel.Animation)))
        if (picture) add(Tool(ConcatIcons.Frame, stringResource(R.string.clipInspector_crop), active = panel == Panel.Crop, onClick = open(Panel.Crop)))
        if (picture) add(Tool(ConcatIcons.MaskCircle, stringResource(R.string.mask_title), active = panel == Panel.Mask, onClick = open(Panel.Mask)))
        if (picture) add(Tool(ConcatIcons.Pause, stringResource(R.string.timelinePane_freeze), onClick = m::freeze))
        if (selected.kind == ClipKind.Video || selected.kind == ClipKind.Audio) {
            val running = a.reversing
            when {
                running?.first == selected.id ->
                    add(Tool(ConcatIcons.Reverse, stringResource(R.string.phoneEditor_reversing, (running.second * 100).toInt()), active = true, onClick = m::cancelReverse))
                else -> add(Tool(ConcatIcons.Reverse, stringResource(R.string.common_reverse), enabled = running == null, onClick = m::reverse))
            }
        }
        if (picture || selected.kind == ClipKind.Audio) add(Tool(ConcatIcons.Import, stringResource(R.string.export_replace)) { a.replace(selected.kind == ClipKind.Audio) })
        // A file the template asks a person for, when this project is saved as one.
        if (picture || selected.kind == ClipKind.Audio) {
            val slot = a.view?.media?.firstOrNull { it.id == selected.mediaId }?.placeholder == true
            add(Tool(ConcatIcons.Slot, stringResource(R.string.phoneTemplates_slot), active = slot, onClick = m::toggleSlot))
        }
        if (selected.kind == ClipKind.Video) add(Tool(if (selected.muted) ConcatIcons.VolumeOff else ConcatIcons.Volume, stringResource(if (selected.muted) R.string.phoneEditor_unmute else R.string.studio_mute), onClick = m::toggleMute))
        if (selected.placeable) add(Tool(ConcatIcons.Reset, stringResource(R.string.phoneCommon_reset), enabled = moved, onClick = m::resetTransform))
        if (selected.kind.hasSound) add(Tool(ConcatIcons.Rows, stringResource(R.string.captions_captions), active = panel == Panel.Captions, onClick = open(Panel.Captions)))
        if (picture && selected.trackId == mainTrackId) add(Tool(ConcatIcons.Transition, stringResource(R.string.clipInspector_transition), active = panel == Panel.Transitions, onClick = open(Panel.Transitions)))
    }
}

/** A title's words edited where they sit: the keyboard up, the words over a dimmed frame. */
@Composable
private fun InlineTextEditor(clip: Clip, frameWidth: Dp, frameHeight: Dp, onDone: (String) -> Unit) {
    var content by remember(clip.id) { mutableStateOf(clip.text?.optString("content") ?: clip.name) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(clip.id) { focus.requestFocus() }
    val colour = colourOf(clip.text?.optString("color", "#ffffff") ?: "#ffffff")
    val size = ((clip.text?.optDouble("fontSize", 0.07) ?: 0.07) * frameHeight.value * clip.scale).coerceIn(14.0, 40.0)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.72f))
            .clickable(remember { MutableInteractionSource() }, indication = null) { onDone(content) },
    ) {
        BasicTextField(
            value = content,
            onValueChange = { content = it },
            textStyle = ConcatType.title.copy(color = colour, fontSize = size.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
            cursorBrush = SolidColor(ConcatColors.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            // Where the title sits on the frame, upright, so the words are edited in place.
            modifier = Modifier.align(Alignment.Center)
                .offset(x = frameWidth * clip.offsetX.toFloat(), y = frameHeight * clip.offsetY.toFloat())
                .fillMaxWidth().padding(horizontal = Spacing.lg).focusRequester(focus),
        )
        Box(
            Modifier.align(Alignment.TopEnd).padding(Spacing.sm).size(34.dp).clip(CircleShape).background(ConcatColors.accent)
                .clickable(onClickLabel = stringResource(R.string.phoneCommon_done)) { onDone(content) },
            contentAlignment = Alignment.Center,
        ) { ConcatIcon(ConcatIcons.Check, tint = ConcatColors.onAccent, size = 20.dp, label = stringResource(R.string.phoneCommon_done)) }
    }
}

@Composable
private fun RenameDialog(current: String, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConcatColors.launchRaised,
        title = { Text(stringResource(R.string.phoneProjects_renameProject), style = ConcatType.title) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onRename(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.phoneCommon_rename)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

/**
 * Said over the preview once it draws the slower way: this phone's graphics
 * failed under it, so playback may stutter. Exports are not affected.
 */
@Composable
private fun SlowerPreviewNote(modifier: Modifier) {
    Text(
        stringResource(R.string.phoneEditor_slowerPreview),
        modifier = modifier
            .padding(6.dp)
            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        style = ConcatType.caption,
        color = ConcatColors.fgMuted,
    )
}

/** The engine's picture: a SurfaceView it draws on, attached and detached with the surface's life. */
@Composable
private fun PreviewSurface(model: EditorViewModel, modifier: Modifier) {
    // Before Android 12 a SurfaceView makes its hole in the window by
    // clearing the whole clip it is drawn under, and Compose does not clip a
    // view to its own bounds: the hole took in the top bar, which then took
    // taps while showing nothing (#924). Clipped, the hole is the preview's.
    AndroidExternalSurface(modifier = modifier.clipToBounds()) {
        onSurface { surface, width, height ->
            model.surfaceChanged(surface, width, height)
            surface.onChanged { w, h -> model.surfaceChanged(this, w, h) }
            surface.onDestroyed { model.surfaceDestroyed() }
        }
    }
}
