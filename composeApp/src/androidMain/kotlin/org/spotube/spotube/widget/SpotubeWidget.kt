package org.spotube.spotube.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.media3.common.Player
import java.io.File
import org.spotube.spotube.MainActivity
import org.spotube.spotube.R

internal val DEFAULT_WIDGET_BG: Int = 0xFF1F1F1F.toInt()

internal object WidgetStore {
    private const val FILE = "spotube_widget"
    const val HAS_ITEM = "has_item"
    const val IS_PLAYING = "is_playing"
    const val TITLE = "title"
    const val ARTIST = "artist"
    const val SHUFFLE_ENABLED = "shuffle_enabled"
    const val REPEAT_MODE = "repeat_mode"
    const val CROSSFADE_SECONDS = "crossfade_seconds"
    const val QUEUE_DATA = "queue_data"
    const val BG_COLOR = "bg_color"
    const val ART_PATH = "art_path"
    const val UPDATE_SEQ = "update_seq"

    var revision by mutableLongStateOf(0L)

    fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}

class SpotubeWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent {
            val rev = WidgetStore.revision
            val diskSeq = WidgetStore.prefs(context).getLong(WidgetStore.UPDATE_SEQ, 0L)
            val seq = maxOf(rev, diskSeq)

            key(seq) {
                WidgetContent()
            }
        }
    }
}

@Composable
private fun WidgetContent() {
    val context = LocalContext.current
    val size = LocalSize.current
    val sp = WidgetStore.prefs(context)

    val hasItem = sp.getBoolean(WidgetStore.HAS_ITEM, false)
    val isPlaying = sp.getBoolean(WidgetStore.IS_PLAYING, false)
    val title = if (hasItem) {
        sp.getString(WidgetStore.TITLE, null).orEmpty()
    } else {
        context.getString(R.string.widget_nothing_playing)
    }
    val artist = if (hasItem) sp.getString(WidgetStore.ARTIST, null).orEmpty() else ""
    val shuffleEnabled = sp.getBoolean(WidgetStore.SHUFFLE_ENABLED, false)
    val repeatMode = sp.getInt(WidgetStore.REPEAT_MODE, Player.REPEAT_MODE_OFF)
    val crossfadeSeconds = sp.getInt(WidgetStore.CROSSFADE_SECONDS, 0)
    val queueEntries = parseQueue(sp.getString(WidgetStore.QUEUE_DATA, null).orEmpty())

    val bg = sp.getInt(WidgetStore.BG_COLOR, DEFAULT_WIDGET_BG)
    val art = sp.getString(WidgetStore.ART_PATH, null)
        ?.takeIf { File(it).exists() }
        ?.let { decodeSampledBitmap(it, reqSizePx = 256) }

    // Umbrales calibrados para HyperOS/MIUI y launchers estándar
    val showSecondRow = size.height >= 110.dp       // Entra en 2x2 y mayores (elimina el hueco gris del medio)
    val showQueueList = size.height >= 165.dp       // Entra en 3x2 / 3x3 / 4x3+
    val isWideHorizontal = !showSecondRow && size.width >= 265.dp
    val showPrevButton = size.width >= 210.dp

    val white = ColorProvider(Color.White)
    val secondaryWhite = ColorProvider(Color(0xCCFFFFFF))
    val mutedWhite = ColorProvider(Color(0x88FFFFFF))
    val signatureColor = ColorProvider(Color(0x66FFFFFF))
    val pillBg = ColorProvider(Color(0x26FFFFFF))
    val activePillBg = ColorProvider(Color(0x4DFFFFFF))
    val placeholderBg = ColorProvider(Color(0x26FFFFFF))

    val playPauseIcon = if (isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
    val playPauseDesc = context.getString(
        if (isPlaying) R.string.widget_pause else R.string.widget_play
    )
    val openApp = actionStartActivity(Intent(context, MainActivity::class.java))
    val cfLabel = if (crossfadeSeconds > 0) "Fundido · ${crossfadeSeconds}s" else "Fundido · OFF"

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(ColorProvider(Color(bg)))
            .cornerRadius(24.dp)
            .clickable(openApp)
    ) {
        when {
            // 1. MODO HORIZONTAL ANCHO (ej. 4x1 / 5x1)
            isWideHorizontal -> {
                val artSize = (size.height - 16.dp).coerceIn(48.dp, 82.dp)
                Row(
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .padding(start = 10.dp, end = 8.dp, top = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ArtworkBox(art = art, artSize = artSize, placeholderBg = placeholderBg, tint = secondaryWhite)
                    Spacer(modifier = GlanceModifier.width(10.dp))

                    Column(
                        modifier = GlanceModifier.defaultWeight(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = title,
                            maxLines = 1,
                            style = TextStyle(color = white, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        )
                        if (artist.isNotEmpty()) {
                            Text(
                                text = artist,
                                maxLines = 1,
                                style = TextStyle(color = secondaryWhite, fontSize = 12.sp)
                            )
                        }
                        Spacer(modifier = GlanceModifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ActionPill(
                                label = cfLabel,
                                isActive = crossfadeSeconds > 0,
                                pillBg = pillBg,
                                activePillBg = activePillBg,
                                textColor = if (crossfadeSeconds > 0) white else secondaryWhite,
                                onClick = actionRunCallback<CycleCrossfadeAction>(),
                                verticalPadding = 3.dp
                            )
                            val nextTrack = queueEntries.firstOrNull()
                            if (nextTrack != null && size.width >= 325.dp) {
                                Spacer(modifier = GlanceModifier.width(6.dp))
                                Text(
                                    text = "Sig: ${nextTrack.title}",
                                    maxLines = 1,
                                    style = TextStyle(color = mutedWhite, fontSize = 11.sp),
                                    modifier = GlanceModifier
                                        .defaultWeight()
                                        .clickable(
                                            actionRunCallback<JumpQueueAction>(
                                                actionParametersOf(PARAM_QUEUE_INDEX to nextTrack.index)
                                            )
                                        )
                                )
                            }
                        }
                    }

                    Spacer(modifier = GlanceModifier.width(4.dp))

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TransportButton(
                            iconRes = R.drawable.ic_widget_previous,
                            contentDescription = context.getString(R.string.widget_previous),
                            tint = white,
                            onClick = actionRunCallback<PreviousAction>(),
                            buttonSize = 36.dp
                        )
                        TransportButton(
                            iconRes = playPauseIcon,
                            contentDescription = playPauseDesc,
                            tint = white,
                            onClick = actionRunCallback<PlayPauseAction>(),
                            buttonSize = 40.dp
                        )
                        TransportButton(
                            iconRes = R.drawable.ic_widget_next,
                            contentDescription = context.getString(R.string.widget_next),
                            tint = white,
                            onClick = actionRunCallback<NextAction>(),
                            buttonSize = 36.dp
                        )
                    }
                }
            }

            // 2. MODO COMPACTO (ej. 2x1 / 3x1)
            !showSecondRow -> {
                val artSize = (size.height - 16.dp).coerceIn(44.dp, 72.dp)
                Row(
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .padding(start = 8.dp, end = 6.dp, top = 6.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ArtworkBox(art = art, artSize = artSize, placeholderBg = placeholderBg, tint = secondaryWhite)
                    Spacer(modifier = GlanceModifier.width(10.dp))
                    Column(
                        modifier = GlanceModifier.defaultWeight(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = title,
                            maxLines = 1,
                            style = TextStyle(color = white, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        )
                        if (artist.isNotEmpty()) {
                            Spacer(modifier = GlanceModifier.height(2.dp))
                            Text(
                                text = artist,
                                maxLines = 1,
                                style = TextStyle(color = secondaryWhite, fontSize = 12.sp)
                            )
                        }
                    }
                    Spacer(modifier = GlanceModifier.width(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (showPrevButton) {
                            TransportButton(
                                iconRes = R.drawable.ic_widget_previous,
                                contentDescription = context.getString(R.string.widget_previous),
                                tint = white,
                                onClick = actionRunCallback<PreviousAction>(),
                                buttonSize = 36.dp
                            )
                        }
                        TransportButton(
                            iconRes = playPauseIcon,
                            contentDescription = playPauseDesc,
                            tint = white,
                            onClick = actionRunCallback<PlayPauseAction>(),
                            buttonSize = 38.dp
                        )
                        TransportButton(
                            iconRes = R.drawable.ic_widget_next,
                            contentDescription = context.getString(R.string.widget_next),
                            tint = white,
                            onClick = actionRunCallback<NextAction>(),
                            buttonSize = 36.dp
                        )
                    }
                }
            }

            // 3. MODO MEDIANO / CUADRADO (2x2) Y EXPANDIDO VERTICAL (3x3 / 4x3+): llena todo el espacio sin huecos grises
            else -> {
                Column(
                    modifier = GlanceModifier
                        .fillMaxSize()
                        .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 14.dp)
                ) {
                    // Cabecera con carátula, pista y todos los controles de transporte
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ArtworkBox(
                            art = art,
                            artSize = if (showQueueList) 60.dp else 52.dp,
                            placeholderBg = placeholderBg,
                            tint = secondaryWhite
                        )
                        Spacer(modifier = GlanceModifier.width(10.dp))
                        Column(
                            modifier = GlanceModifier.defaultWeight(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = title,
                                maxLines = 1,
                                style = TextStyle(color = white, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            )
                            if (artist.isNotEmpty()) {
                                Spacer(modifier = GlanceModifier.height(2.dp))
                                Text(
                                    text = artist,
                                    maxLines = 1,
                                    style = TextStyle(color = secondaryWhite, fontSize = 12.sp)
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (showPrevButton) {
                                TransportButton(
                                    iconRes = R.drawable.ic_widget_previous,
                                    contentDescription = context.getString(R.string.widget_previous),
                                    tint = white,
                                    onClick = actionRunCallback<PreviousAction>(),
                                    buttonSize = 34.dp
                                )
                            }
                            TransportButton(
                                iconRes = playPauseIcon,
                                contentDescription = playPauseDesc,
                                tint = white,
                                onClick = actionRunCallback<PlayPauseAction>(),
                                buttonSize = 38.dp
                            )
                            TransportButton(
                                iconRes = R.drawable.ic_widget_next,
                                contentDescription = context.getString(R.string.widget_next),
                                tint = white,
                                onClick = actionRunCallback<NextAction>(),
                                buttonSize = 34.dp
                            )
                        }
                    }

                    Spacer(modifier = GlanceModifier.height(8.dp))

                    // Fila de control rápido (aparece ya desde 2x2 para rellenar el cuadrado)
                    Row(
                        modifier = GlanceModifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ActionPill(
                            label = cfLabel,
                            isActive = crossfadeSeconds > 0,
                            pillBg = pillBg,
                            activePillBg = activePillBg,
                            textColor = if (crossfadeSeconds > 0) white else secondaryWhite,
                            onClick = actionRunCallback<CycleCrossfadeAction>()
                        )

                        Spacer(modifier = GlanceModifier.width(6.dp))

                        ActionPill(
                            label = if (shuffleEnabled) "Aleatorio · ON" else "Aleatorio",
                            isActive = shuffleEnabled,
                            pillBg = pillBg,
                            activePillBg = activePillBg,
                            textColor = if (shuffleEnabled) white else secondaryWhite,
                            onClick = actionRunCallback<ToggleShuffleAction>()
                        )

                        if (size.width >= 295.dp) {
                            Spacer(modifier = GlanceModifier.width(6.dp))
                            val repLabel = when (repeatMode) {
                                Player.REPEAT_MODE_ONE -> "Repetir · 1"
                                Player.REPEAT_MODE_ALL -> "Repetir · Todo"
                                else -> "Repetir"
                            }
                            ActionPill(
                                label = repLabel,
                                isActive = repeatMode != Player.REPEAT_MODE_OFF,
                                pillBg = pillBg,
                                activePillBg = activePillBg,
                                textColor = if (repeatMode != Player.REPEAT_MODE_OFF) white else secondaryWhite,
                                onClick = actionRunCallback<CycleRepeatAction>()
                            )
                        }
                    }

                    // Si no cabe la lista completa (modo 2x2), mostrar al menos la siguiente pista en una fila compacta
                    if (!showQueueList) {
                        val nextTrack = queueEntries.firstOrNull()
                        if (nextTrack != null) {
                            Spacer(modifier = GlanceModifier.height(6.dp))
                            Row(
                                modifier = GlanceModifier
                                    .fillMaxWidth()
                                    .cornerRadius(10.dp)
                                    .background(pillBg)
                                    .clickable(
                                        actionRunCallback<JumpQueueAction>(
                                            actionParametersOf(PARAM_QUEUE_INDEX to nextTrack.index)
                                        )
                                    )
                                    .padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Sig:",
                                    maxLines = 1,
                                    style = TextStyle(color = mutedWhite, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                )
                                Spacer(modifier = GlanceModifier.width(6.dp))
                                Text(
                                    text = nextTrack.title,
                                    maxLines = 1,
                                    style = TextStyle(color = white, fontSize = 11.sp),
                                    modifier = GlanceModifier.defaultWeight()
                                )
                            }
                        }
                    } else {
                        // Lista dinámica de cola: calcula cuántas filas caben según la altura total para no dejar huecos vacíos
                        Spacer(modifier = GlanceModifier.height(10.dp))
                        val availableForQueue = (size.height - 128.dp).coerceAtLeast(36.dp)
                        val maxRows = ((availableForQueue.value / 36f).toInt()).coerceIn(2, 5)
                        val shownQueue = queueEntries.take(maxRows)

                        Text(
                            text = "A continuación",
                            maxLines = 1,
                            style = TextStyle(color = mutedWhite, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        )
                        Spacer(modifier = GlanceModifier.height(5.dp))

                        if (shownQueue.isEmpty()) {
                            Text(
                                text = "No hay más canciones en la cola",
                                maxLines = 1,
                                style = TextStyle(color = mutedWhite, fontSize = 12.sp)
                            )
                        } else {
                            shownQueue.forEachIndexed { idx, entry ->
                                Row(
                                    modifier = GlanceModifier
                                        .fillMaxWidth()
                                        .cornerRadius(10.dp)
                                        .background(pillBg)
                                        .clickable(
                                            actionRunCallback<JumpQueueAction>(
                                                actionParametersOf(PARAM_QUEUE_INDEX to entry.index)
                                            )
                                        )
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${idx + 1}.",
                                        maxLines = 1,
                                        style = TextStyle(color = mutedWhite, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    )
                                    Spacer(modifier = GlanceModifier.width(8.dp))
                                    Text(
                                        text = entry.title,
                                        maxLines = 1,
                                        style = TextStyle(color = white, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                                        modifier = GlanceModifier.defaultWeight()
                                    )
                                    if (entry.artist.isNotEmpty() && size.width >= 270.dp) {
                                        Spacer(modifier = GlanceModifier.width(8.dp))
                                        Text(
                                            text = entry.artist,
                                            maxLines = 1,
                                            style = TextStyle(color = secondaryWhite, fontSize = 11.sp)
                                        )
                                    }
                                }
                                if (idx < shownQueue.lastIndex) {
                                    Spacer(modifier = GlanceModifier.height(5.dp))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Firma chiquitita en la esquina inferior derecha
        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(end = 10.dp, bottom = 4.dp),
            contentAlignment = Alignment.BottomEnd
        ) {
            Text(
                text = "by Ch3sy",
                maxLines = 1,
                style = TextStyle(
                    color = signatureColor,
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Medium
                )
            )
        }
    }
}

@Composable
private fun ArtworkBox(
    art: Bitmap?,
    artSize: Dp,
    placeholderBg: ColorProvider,
    tint: ColorProvider
) {
    if (art != null) {
        Image(
            provider = ImageProvider(art),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = GlanceModifier
                .size(artSize)
                .cornerRadius(14.dp)
        )
    } else {
        Box(
            modifier = GlanceModifier
                .size(artSize)
                .cornerRadius(14.dp)
                .background(placeholderBg),
            contentAlignment = Alignment.Center
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_play),
                contentDescription = null,
                colorFilter = ColorFilter.tint(tint),
                modifier = GlanceModifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun ActionPill(
    label: String,
    isActive: Boolean,
    pillBg: ColorProvider,
    activePillBg: ColorProvider,
    textColor: ColorProvider,
    onClick: Action,
    verticalPadding: Dp = 6.dp
) {
    Box(
        modifier = GlanceModifier
            .cornerRadius(14.dp)
            .background(if (isActive) activePillBg else pillBg)
            .clickable(onClick)
            .padding(horizontal = 9.dp, vertical = verticalPadding),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            maxLines = 1,
            style = TextStyle(
                color = textColor,
                fontSize = 11.sp,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium
            )
        )
    }
}

@Composable
private fun TransportButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    tint: ColorProvider,
    onClick: Action,
    buttonSize: Dp = 44.dp
) {
    Image(
        provider = ImageProvider(iconRes),
        contentDescription = contentDescription,
        colorFilter = ColorFilter.tint(tint),
        modifier = GlanceModifier
            .size(buttonSize)
            .cornerRadius(buttonSize / 2)
            .padding(7.dp)
            .clickable(onClick)
    )
}

private fun parseQueue(raw: String): List<WidgetQueueEntry> {
    if (raw.isBlank()) return emptyList()
    return raw.lines().mapNotNull { line ->
        val parts = line.split('\t')
        val idx = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
        val title = parts.getOrNull(1).orEmpty()
        val artist = parts.getOrNull(2).orEmpty()
        if (title.isBlank()) null else WidgetQueueEntry(idx, title, artist)
    }
}

private fun decodeSampledBitmap(path: String, reqSizePx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var inSampleSize = 1
    while (bounds.outWidth / inSampleSize > reqSizePx || bounds.outHeight / inSampleSize > reqSizePx) {
        inSampleSize *= 2
    }

    val options = BitmapFactory.Options().apply {
        this.inSampleSize = inSampleSize
        this.inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    return runCatching { BitmapFactory.decodeFile(path, options) }.getOrNull()
}
