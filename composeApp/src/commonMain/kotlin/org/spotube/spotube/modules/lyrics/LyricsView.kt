/*
 * Copyright (C) 2026 Kingkor Roy Tirtho and Spotube Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.spotube.spotube.modules.lyrics

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import com.composeunstyled.Text
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.spotube.millennium.composables.MillenniumButton
import org.spotube.millennium.theme.MillenniumTheme
import org.spotube.plugin_interfaces.plugin_apis.lyrics.LyricsAttribution
import org.spotube.spotube.core.ui.theming.AppTheme
import org.spotube.spotube.modules.settings.LyricsSettings
import spotube.composeapp.generated.resources.Res
import spotube.composeapp.generated.resources.lyrics_credit_provider
import spotube.composeapp.generated.resources.lyrics_credit_source_unknown
import spotube.composeapp.generated.resources.lyrics_credit_written_by
import spotube.composeapp.generated.resources.lyrics_jump_to_current
import kotlin.time.TimeSource

/*
 * Unified lyrics view modelled on Spicy Lyrics (https://github.com/Spikerko/spicy-lyrics,
 * AGPL-3.0). Renders word-by-word synced lines, line-by-line synced lines, and plain unsynced
 * lyrics in a single view: syllables light up with a soft moving edge, swell, lift and glow
 * while sung; long held syllables animate letter by letter; inactive lines blur with their
 * distance; instrumental gaps show three breathing dots; plain lines render cleanly in the
 * same typography without timing effects.
 *
 * Everything that changes per frame is read in draw/layer lambdas from one time state, so
 * playback never recomposes the list. Only lines being sung read that state at all.
 */

private const val SUNG_LINE_ALPHA = 0.497f
private const val UPCOMING_LINE_ALPHA = 0.51f
private const val LIT_ALPHA = 0.85f
private const val DIM_ALPHA = 0.5f
private const val BG_LIT_ALPHA = 0.6f
private const val BG_DIM_ALPHA = 0.3f
private const val RESUME_AUTO_SCROLL_MS = 750L

/** A difference to the reported position beyond this is taken at once (seek, stall). */
internal const val CLOCK_SNAP_MS = 600.0

/** Time constant (ms) with which the clock drifts towards the reported position. */
internal const val CLOCK_PULL_MS = 120.0

/** Longest frame gap trusted as real elapsed time; beyond it the app itself stalled. */
internal const val CLOCK_MAX_FRAME_MS = 500.0

/**
 * One step of the lyrics clock: [shown] advanced by the frame gap [dtMs] at [speed], then drawn
 * towards [reported]. The pull depends on the frame gap, not on the frame count, so a slow
 * machine drifts at the same rate as a fast one; and the gap is not clipped to a few frames, since
 * a clock that lags real time on slow frames ends in a big jump (several words at once).
 */
internal fun stepLyricsClock(
    shown: Double,
    dtMs: Double,
    speed: Float,
    reported: Double,
): Double {
    val predicted = shown + dtMs.coerceIn(0.0, CLOCK_MAX_FRAME_MS) * speed
    val error = reported - predicted
    if (kotlin.math.abs(error) > CLOCK_SNAP_MS) return reported
    return predicted + error * (1.0 - kotlin.math.exp(-dtMs.coerceIn(0.0, CLOCK_MAX_FRAME_MS) / CLOCK_PULL_MS))
}

private val LineEasing = CubicBezierEasing(0.61f, 1f, 0.88f, 1f)

private enum class LinePhase { Upcoming, Active, Sung }

/** Which optional effects are on (from the lyrics options). */
private data class LyricsEffects(
    val glow: Boolean = true,
    val letters: Boolean = true,
    val springs: Boolean = true,
    val backgroundVocals: Boolean = true,
    val centered: Boolean = false,
)

/** Style bundle shared by every line, computed once per size change. */
private data class LyricsTextStyles(
    val main: TextStyle,
    val background: TextStyle,
    val romanized: TextStyle,
    val emPx: Float,
    val wordGap: Dp,
)

@Composable
fun LyricsView(
    lines: List<LyricsViewLine>,
    focusIndex: Int,
    activeIndices: Set<Int>,
    clock: StateFlow<LyricsClockAnchor>,
    settings: LyricsSettings,
    songwriters: List<String>,
    attribution: LyricsAttribution?,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    bottomInset: Dp = 0.dp,
    /** For the player's low preview card: lines start near the top and none are blurred. */
    compact: Boolean = false,
) {
    val hasSynced = remember(lines) { lines.any { it is LyricsViewLine.Timed } }
    val time = rememberLyricsTime(clock, enabled = hasSynced)
    val listState = rememberLazyListState()
    val textColor = MillenniumTheme.colors.text
    val density = LocalDensity.current

    var autoScroll by remember { mutableStateOf(true) }
    var lastUserScroll by remember { mutableLongStateOf(0L) }
    var userScrolling by remember { mutableStateOf(false) }

    // Programmatic scrolls don't dispatch nested scroll, so anything seen here is the user.
    val userScrollConnection =
        remember {
            object : NestedScrollConnection {
                override fun onPreScroll(
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (available.y != 0f) {
                        autoScroll = false
                        userScrolling = true
                        lastUserScroll += 1
                    }
                    return Offset.Zero
                }
            }
        }

    // Read through a State, so the derived value follows the current line, not the first one.
    val currentFocus by rememberUpdatedState(focusIndex)
    val focusVisible by remember {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.index == currentFocus } }
    }

    // Resume following once the user stopped scrolling and the current line is in view.
    LaunchedEffect(lastUserScroll) {
        if (lastUserScroll == 0L) return@LaunchedEffect
        delay(RESUME_AUTO_SCROLL_MS)
        userScrolling = false
        if (focusVisible) autoScroll = true
    }

    BoxWithConstraints(modifier) {
        val styles =
            remember(maxWidth, settings.sizePercent, textColor, density) {
                val base = (maxWidth * 0.07f).coerceIn(30.dp, 56.dp) * (settings.sizePercent / 100f)
                val fontSize = with(density) { base.toSp() }
                lyricsTextStyles(fontSize, textColor, with(density) { base.toPx() }, base)
            }
        val fadeEdge = maxHeight * 0.14f
        val topPadding = if (hasSynced) maxHeight * (if (compact) 0.08f else 0.3f) else fadeEdge
        val bottomPadding = if (hasSynced) maxHeight * 0.6f else maxOf(48.dp, fadeEdge)
        val effects =
            remember(settings) {
                LyricsEffects(
                    glow = settings.glow,
                    letters = settings.letterEmphasis,
                    springs = settings.springAnimations,
                    backgroundVocals = settings.showBackgroundVocals,
                    centered = settings.centerAligned,
                )
            }

        LaunchedEffect(focusIndex, autoScroll, lines) {
            if (!hasSynced || !autoScroll || focusIndex !in lines.indices) return@LaunchedEffect
            listState.animateScrollToItem(focusIndex)
        }

        val blurLines = settings.blurInactiveLines && !compact
        val focusStart = (lines.getOrNull(focusIndex) as? LyricsViewLine.Timed)?.start

        LazyColumn(
            state = listState,
            modifier =
                Modifier
                    .fillMaxSize()
                    .nestedScroll(userScrollConnection)
                    .fadingEdges(fadeEdge),
            contentPadding = PaddingValues(top = topPadding, bottom = bottomPadding, start = 20.dp, end = 20.dp),
            verticalArrangement = Arrangement.spacedBy(styles.wordGap * 1.4f),
        ) {
            itemsIndexed(
                items = lines,
                key = { index, line ->
                    when (line) {
                        is LyricsViewLine.Timed -> "$index-${line.start}"
                        is LyricsViewLine.Plain -> "plain-$index"
                    }
                },
            ) { index, line ->
                when (line) {
                    is LyricsViewLine.Interlude -> {
                        InterludeDots(
                            line = line,
                            visible = index in activeIndices && settings.interludeDots,
                            time = time,
                            styles = styles,
                            color = textColor,
                        )
                    }

                    is LyricsViewLine.Vocal -> {
                        val live = index in activeIndices
                        val phase =
                            when {
                                live -> LinePhase.Active
                                index < focusIndex || (focusStart != null && line.end <= focusStart) -> LinePhase.Sung
                                else -> LinePhase.Upcoming
                            }
                        val distance = if (focusIndex < 0) 0 else kotlin.math.abs(index - focusIndex)
                        VocalLine(
                            line = line,
                            phase = phase,
                            time = time,
                            styles = styles,
                            color = textColor,
                            blurDp = if (blurLines && !live && !userScrolling) lineBlurDp(distance) else 0f,
                            showRomanized = settings.showRomanization,
                            effects = effects,
                            onClick = {
                                autoScroll = true
                                onSeek(line.start)
                            },
                        )
                    }

                    is LyricsViewLine.Plain -> {
                        PlainLine(
                            line = line,
                            styles = styles,
                            color = textColor,
                            centered = effects.centered,
                        )
                    }
                }
            }
            if (songwriters.isNotEmpty() || attribution != null) {
                item(key = "credits") {
                    LyricsCredits(songwriters, attribution, textColor)
                }
            }
        }

        if (hasSynced && !autoScroll && !focusVisible && focusIndex in lines.indices) {
            MillenniumButton(
                onClick = { autoScroll = true },
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset + 16.dp),
            ) {
                Text(stringResource(Res.string.lyrics_jump_to_current))
            }
        }
    }
}

private fun lyricsTextStyles(
    fontSize: TextUnit,
    color: Color,
    emPx: Float,
    base: Dp,
) = LyricsTextStyles(
    main =
        TextStyle(
            fontSize = fontSize,
            lineHeight = 1.1818.em,
            fontWeight = FontWeight.Bold,
            color = color,
        ),
    background =
        TextStyle(
            fontSize = fontSize * 0.75f,
            lineHeight = 1.1818.em,
            fontWeight = FontWeight.SemiBold,
            color = color,
        ),
    romanized =
        TextStyle(
            fontSize = fontSize * 0.6f,
            lineHeight = 1.3.em,
            fontWeight = FontWeight.SemiBold,
            color = color,
        ),
    emPx = emPx,
    wordGap = base * 0.28f,
)

/**
 * Lyrics time, advanced every frame while playing.
 *
 * Each player report gives a new anchor, and reports jitter by a few hundred milliseconds. Jumping
 * to every anchor would make the highlight stutter and step back, so the time runs on at playback
 * speed and only drifts towards the reported position; a difference of over half a second (a seek, a
 * stall) is taken at once. While paused (or when [enabled] is false for plain lyrics) it does not
 * spin frames. The anchors are collected here, not in a composable, so they never cause a recomposition.
 */
@Composable
private fun rememberLyricsTime(
    clock: StateFlow<LyricsClockAnchor>,
    enabled: Boolean,
): State<Long> {
    val time = remember { mutableLongStateOf(clock.value.nowMs()) }
    LaunchedEffect(clock, enabled) {
        if (!enabled) return@LaunchedEffect
        var latest = clock.value
        val changed = Channel<Unit>(Channel.CONFLATED)
        launch {
            clock.collect {
                latest = it
                changed.trySend(Unit)
            }
        }
        var shown = latest.nowMs().toDouble()
        time.longValue = shown.toLong()
        var lastFrame = -1L
        while (true) {
            val anchor = latest
            if (!anchor.playing) {
                shown = anchor.nowMs().toDouble()
                time.longValue = shown.toLong()
                lastFrame = -1L
                changed.receive()
                continue
            }
            val frame = withFrameNanos { it }
            val dtMs = if (lastFrame < 0) 0.0 else (frame - lastFrame) / 1_000_000.0
            lastFrame = frame
            shown = stepLyricsClock(shown, dtMs, latest.speed, latest.nowMs().toDouble())
            time.longValue = shown.toLong()
        }
    }
    return time
}

@Composable
private fun PlainLine(
    line: LyricsViewLine.Plain,
    styles: LyricsTextStyles,
    color: Color,
    centered: Boolean,
) {
    if (line.text.isBlank()) {
        Spacer(Modifier.height(styles.wordGap * 1.2f))
        return
    }
    CompositionLocalProvider(LocalLayoutDirection provides if (line.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        Text(
            text = line.text,
            style = styles.main.copy(color = color.copy(alpha = LIT_ALPHA)),
            textAlign = if (centered) TextAlign.Center else TextAlign.Start,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VocalLine(
    line: LyricsViewLine.Vocal,
    phase: LinePhase,
    time: State<Long>,
    styles: LyricsTextStyles,
    color: Color,
    blurDp: Float,
    showRomanized: Boolean,
    effects: LyricsEffects,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val targetAlpha =
        when (phase) {
            LinePhase.Active -> 1f
            LinePhase.Sung -> SUNG_LINE_ALPHA
            LinePhase.Upcoming -> UPCOMING_LINE_ALPHA
        }
    val alpha by animateFloatAsState(if (hovered) 1f else targetAlpha, tween(200, easing = LineEasing))
    val blur by animateFloatAsState(if (hovered) 0f else blurDp, tween(300))
    val lineScale by animateFloatAsState(
        if (phase == LinePhase.Active && !line.isWordSynced) 1.05f else 1f,
        tween(200, easing = CubicBezierEasing(0.37f, 0f, 0.63f, 1f)),
    )
    val density = LocalDensity.current
    val endSide = line.oppositeAligned xor line.rtl
    val centered = effects.centered && !line.oppositeAligned
    val live = phase == LinePhase.Active
    val restingFill = if (phase == LinePhase.Sung) 1f else -0.2f

    CompositionLocalProvider(LocalLayoutDirection provides if (line.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start =
                            if (line.oppositeAligned) {
                                48.dp
                            } else if (centered) {
                                24.dp
                            } else {
                                0.dp
                            },
                        end =
                            if (line.oppositeAligned) {
                                0.dp
                            } else if (centered) {
                                24.dp
                            } else {
                                48.dp
                            },
                    ).graphicsLayer {
                        this.alpha = alpha
                        scaleX = lineScale
                        scaleY = lineScale
                        transformOrigin =
                            TransformOrigin(
                                if (centered) {
                                    0.5f
                                } else if (endSide) {
                                    1f
                                } else {
                                    0f
                                },
                                0.5f,
                            )
                        val radius = with(density) { blur.dp.toPx() }
                        renderEffect = if (radius > 0.5f) BlurEffect(radius, radius, TileMode.Decal) else null
                    }.clip(RoundedCornerShape(16.dp))
                    .background(if (hovered) color.copy(alpha = 0.06f) else Color.Transparent)
                    .hoverable(interaction)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable(interactionSource = interaction, indication = null, onClick = onClick)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalAlignment =
                when {
                    line.oppositeAligned -> Alignment.End
                    centered -> Alignment.CenterHorizontally
                    else -> Alignment.Start
                },
        ) {
            val textAlign =
                when {
                    line.oppositeAligned -> TextAlign.End
                    centered -> TextAlign.Center
                    else -> TextAlign.Start
                }
            if (line.isWordSynced) {
                WordFlow(
                    words = line.words,
                    style = styles.main,
                    styles = styles,
                    time = time.takeIf { live },
                    restingFill = restingFill,
                    lit = LIT_ALPHA,
                    dim = DIM_ALPHA,
                    align = textAlign,
                    rtl = line.rtl,
                    glow = effects.glow,
                    letters = effects.letters,
                    springs = effects.springs,
                )
            } else {
                LineSweepText(
                    text = line.text,
                    start = line.start,
                    end = line.end,
                    time = time.takeIf { live },
                    restingFill = restingFill,
                    style = styles.main,
                    styles = styles,
                    textAlign = textAlign,
                    glow = effects.glow,
                )
            }
            if (effects.backgroundVocals && line.background.isNotEmpty()) {
                WordFlow(
                    words = line.background,
                    style = styles.background,
                    styles = styles,
                    time = time.takeIf { live },
                    restingFill = restingFill,
                    lit = BG_LIT_ALPHA,
                    dim = BG_DIM_ALPHA,
                    align = textAlign,
                    rtl = line.rtl,
                    glow = false,
                    letters = false,
                    springs = effects.springs,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (showRomanized && line.romanized != null) {
                Text(
                    text = line.romanized,
                    style = styles.romanized,
                    modifier = Modifier.padding(top = 2.dp).graphicsLayer { this.alpha = 0.65f },
                    textAlign = textAlign,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WordFlow(
    words: List<LyricsWord>,
    style: TextStyle,
    styles: LyricsTextStyles,
    time: State<Long>?,
    restingFill: Float,
    lit: Float,
    dim: Float,
    align: TextAlign,
    rtl: Boolean,
    glow: Boolean,
    letters: Boolean,
    springs: Boolean,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement =
            Arrangement.spacedBy(
                styles.wordGap,
                when (align) {
                    TextAlign.End -> Alignment.End
                    TextAlign.Center -> Alignment.CenterHorizontally
                    else -> Alignment.Start
                },
            ),
    ) {
        for (word in words) {
            Row {
                for (piece in word.pieces) {
                    val pieceLetters = piece.letters?.takeIf { letters }
                    if (time != null && pieceLetters != null) {
                        LetterPiece(piece, pieceLetters, time, style, styles, lit, dim, rtl, glow, springs)
                    } else {
                        WordPiece(piece, time, restingFill, style, styles, lit, dim, rtl, glow, springs)
                    }
                }
            }
        }
    }
}

@Composable
private fun WordPiece(
    piece: LyricsPiece,
    time: State<Long>?,
    restingFill: Float,
    style: TextStyle,
    styles: LyricsTextStyles,
    lit: Float,
    dim: Float,
    rtl: Boolean,
    glow: Boolean,
    springs: Boolean,
) {
    if (time == null) {
        // Not being sung: one flat colour, no layers.
        val alpha = if (restingFill >= 1f) lit else dim
        Text(piece.text, style = style.copy(color = style.color.copy(alpha = style.color.alpha * alpha)))
        return
    }
    val visual = rememberSpringVisual(time, springs, WordSprings) { wordVisual(it, piece.start, piece.end) }
    Box {
        if (glow) GlowCopy(piece.text, style, visual, styles.emPx, blurBase = 4f, blurGain = 2f, alphaGain = 0.35f)
        Text(
            text = piece.text,
            style = style,
            modifier =
                Modifier
                    .graphicsLayer {
                        val v = visual()
                        scaleX = v.scale
                        scaleY = v.scale
                        translationY = v.liftEm * styles.emPx
                    }.sweepMask(fill = { visual().fill }, lit = lit, dim = dim, reversed = rtl),
        )
    }
}

@Composable
private fun LetterPiece(
    piece: LyricsPiece,
    letters: List<LyricsLetter>,
    time: State<Long>,
    style: TextStyle,
    styles: LyricsTextStyles,
    lit: Float,
    dim: Float,
    rtl: Boolean,
    glow: Boolean,
    springs: Boolean,
) {
    val wordMotion = rememberSpringVisual(time, springs, WordSprings) { wordVisual(it, piece.start, piece.end) }
    // The whole syllable still swells and lifts as one; each letter adds its own motion on top.
    Row(
        modifier =
            Modifier.graphicsLayer {
                val v = wordMotion()
                scaleX = v.scale
                scaleY = v.scale
                translationY = v.liftEm * styles.emPx
            },
    ) {
        for (letter in letters) {
            val visual = rememberSpringVisual(time, springs, LetterSprings) { letterVisual(it, letter, piece.end) }
            Box {
                if (glow) GlowCopy(letter.text, style, visual, styles.emPx, blurBase = 4f, blurGain = 8f, alphaGain = 0.8f)
                Text(
                    text = letter.text,
                    style = style,
                    modifier =
                        Modifier
                            .graphicsLayer {
                                val v = visual()
                                scaleX = v.scale
                                scaleY = v.scale
                                translationY = v.liftEm * styles.emPx
                            }.sweepMask(fill = { visual().fill }, lit = lit, dim = dim, reversed = rtl),
                )
            }
        }
    }
}

/** A blurred copy behind the text: the halo. Drawn only while there is glow. */
@Composable
private fun GlowCopy(
    text: String,
    style: TextStyle,
    visual: () -> LyricsVisual,
    emPx: Float,
    blurBase: Float,
    blurGain: Float,
    alphaGain: Float,
) {
    val density = LocalDensity.current
    Text(
        text = text,
        style = style,
        modifier =
            Modifier.graphicsLayer {
                val v = visual()
                alpha = (v.glow * alphaGain).coerceIn(0f, 1f)
                scaleX = v.scale
                scaleY = v.scale
                translationY = v.liftEm * emPx
                val radius = with(density) { (blurBase + blurGain * v.glow).dp.toPx() }
                renderEffect = if (v.glow > 0.01f) BlurEffect(radius, radius, TileMode.Decal) else null
            },
    )
}

@Composable
private fun LineSweepText(
    text: String,
    start: Long,
    end: Long,
    time: State<Long>?,
    restingFill: Float,
    style: TextStyle,
    styles: LyricsTextStyles,
    textAlign: TextAlign,
    glow: Boolean,
) {
    if (time == null) {
        val alpha = if (restingFill >= 1f) LIT_ALPHA else DIM_ALPHA
        Text(text, style = style.copy(color = style.color.copy(alpha = style.color.alpha * alpha)), textAlign = textAlign)
        return
    }
    val visual = { lineVisual(time.value, start, end) }
    Box {
        if (glow) GlowCopy(text, style.copy(textAlign = textAlign), visual, styles.emPx, blurBase = 4f, blurGain = 8f, alphaGain = 0.5f)
        Text(
            text = text,
            style = style,
            textAlign = textAlign,
            modifier = Modifier.sweepMask(fill = { visual().fill }, lit = LIT_ALPHA, dim = 0.35f, vertical = true),
        )
    }
}

@Composable
private fun InterludeDots(
    line: LyricsViewLine.Interlude,
    visible: Boolean,
    time: State<Long>,
    styles: LyricsTextStyles,
    color: Color,
) {
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(tween(500, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))) + fadeIn(),
        exit = shrinkVertically(tween(500, easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f))) + fadeOut(tween(140)),
    ) {
        val dotStyle = styles.main.copy(fontSize = styles.main.fontSize * 1.3f, lineHeight = 0.9.em)
        Row(
            modifier =
                Modifier
                    .padding(horizontal = 8.dp, vertical = 4.dp)
                    .graphicsLayer {
                        // Shrink away during the last half second, before the next line starts.
                        val exit = ((time.value - (line.end - 500)) / 400f).coerceIn(0f, 1f)
                        scaleX = 1f - exit
                        scaleY = 1f - exit
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    },
            horizontalArrangement = Arrangement.spacedBy(styles.wordGap * 0.6f),
        ) {
            line.dotEnds.forEachIndexed { i, dotEnd ->
                val dotStart = if (i == 0) line.start else line.dotEnds[i - 1]
                val visual = { dotVisual(time.value, dotStart, dotEnd) }
                Box {
                    Text(
                        "•",
                        style = dotStyle,
                        modifier =
                            Modifier.graphicsLayer {
                                val v = visual()
                                alpha = v.glow * 0.9f
                                scaleX = v.scale
                                scaleY = v.scale
                                translationY = v.liftEm * styles.emPx
                                val radius = (4f + 6f * v.glow) * density
                                renderEffect = if (v.glow > 0.01f) BlurEffect(radius, radius, TileMode.Decal) else null
                            },
                    )
                    Text(
                        "•",
                        style = dotStyle.copy(color = color),
                        modifier =
                            Modifier.graphicsLayer {
                                val v = visual()
                                alpha = v.alpha
                                scaleX = v.scale
                                scaleY = v.scale
                                translationY = v.liftEm * styles.emPx
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricsCredits(
    songwriters: List<String>,
    attribution: LyricsAttribution?,
    color: Color,
) {
    val muted = color.copy(alpha = 0.55f)
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (songwriters.isNotEmpty()) {
            Text(
                text = stringResource(Res.string.lyrics_credit_written_by, songwriters.joinToString(", ")),
                style = AppTheme.typography.bodyMedium,
                color = muted,
            )
        }
        if (attribution != null) {
            if (attribution.provider.isBlank()) {
                Text(
                    stringResource(Res.string.lyrics_credit_source_unknown),
                    style = AppTheme.typography.bodyMedium,
                    color = muted,
                )
            } else {
                CreditLine(
                    label = stringResource(Res.string.lyrics_credit_provider),
                    name = attribution.provider,
                    url = attribution.url,
                    color = muted,
                )
            }
            for (person in attribution.contributors.orEmpty()) {
                if (person.name.isBlank()) continue
                CreditLine(label = person.role, name = person.name, url = person.url, color = muted)
            }
        }
    }
}

/** "[label] [name]", the name underlined and opened in the browser when [url] is an https link. */
@Composable
private fun CreditLine(
    label: String?,
    name: String,
    url: String?,
    color: Color,
) {
    val uriHandler = LocalUriHandler.current
    val linkUrl = url?.takeIf { it.startsWith("https://") }
    val text =
        buildAnnotatedString {
            if (!label.isNullOrBlank()) {
                append(label.trimEnd())
                append(" ")
            }
            withStyle(SpanStyle(textDecoration = if (linkUrl != null) TextDecoration.Underline else null)) {
                append(name)
            }
        }
    Text(
        text = text,
        style = AppTheme.typography.bodyMedium,
        color = color,
        modifier =
            if (linkUrl != null) {
                Modifier
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { runCatching { uriHandler.openUri(linkUrl) } }
            } else {
                Modifier
            },
    )
}

/**
 * Masks the content so it is [lit] opaque up to the fill edge and [dim] opaque past it, with
 * a soft ramp 20 % of the size wide. [fill] runs from -0.2 (all dim) to 1.0 (all lit).
 */
private fun Modifier.sweepMask(
    fill: () -> Float,
    lit: Float,
    dim: Float,
    vertical: Boolean = false,
    reversed: Boolean = false,
): Modifier =
    this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val length = if (vertical) size.height else size.width
            if (length <= 0f) return@drawWithContent
            val f = fill()
            var from = f * length
            var to = (f + 0.2f) * length
            if (reversed) {
                from = length - from
                to = length - to
            }
            val brush =
                Brush.linearGradient(
                    colors = listOf(Color.Black.copy(alpha = lit), Color.Black.copy(alpha = dim)),
                    start = if (vertical) Offset(0f, from) else Offset(from, 0f),
                    end = if (vertical) Offset(0f, to) else Offset(to, 0f),
                    tileMode = TileMode.Clamp,
                )
            drawRect(brush = brush, blendMode = BlendMode.DstIn)
        }

/** Fades the top and bottom [fade] of the content to transparent. */
private fun Modifier.fadingEdges(fade: Dp): Modifier =
    this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val fraction = (fade.toPx() / size.height).coerceIn(0f, 0.5f)
            drawRect(
                brush =
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        fraction to Color.Black,
                        1f - fraction to Color.Black,
                        1f to Color.Transparent,
                    ),
                blendMode = BlendMode.DstIn,
            )
        }

/** Spring settings (frequency in Hz, damping ratio) of Spicy Lyrics' renderer, per channel. */
private class SpringSet(
    val scaleF: Double,
    val scaleZ: Double,
    val liftF: Double,
    val liftZ: Double,
    val glowF: Double,
    val glowZ: Double,
)

private val WordSprings = SpringSet(0.88, 0.64, 1.45, 0.52, 1.18, 0.56)
private val LetterSprings = SpringSet(0.88, 0.8, 1.45, 0.75, 1.18, 0.56)

/** A damped spring following a moving target. Plain fields: it is only touched in the layer phase. */
private class Spring(
    var position: Double,
) {
    private var velocity = 0.0

    fun step(
        target: Double,
        seconds: Double,
        frequency: Double,
        damping: Double,
    ): Double {
        val omega = 2 * kotlin.math.PI * frequency
        var left = seconds
        while (left > 0) {
            val dt = minOf(left, 1.0 / 240)
            val accel = omega * omega * (target - position) - 2 * damping * omega * velocity
            velocity += accel * dt
            position += velocity * dt
            left -= dt
        }
        return position
    }
}

/**
 * The look of a piece over time: [visualAt] of the lyrics time, with scale, lift and glow eased by
 * springs when [springs] is on (the fill edge always follows time exactly). Computed once per frame
 * and shared by the text and its halo.
 */
@Composable
private fun rememberSpringVisual(
    time: State<Long>,
    springs: Boolean,
    set: SpringSet,
    visualAt: (Long) -> LyricsVisual,
): () -> LyricsVisual {
    val currentVisual by rememberUpdatedState(visualAt)
    val state = remember(springs) { SpringState() }
    return remember(state, set) {
        {
            val t = time.value
            val target = currentVisual(t)
            if (!springs) {
                target
            } else if (state.time == t && state.cached != null) {
                state.cached!!
            } else {
                val now = TimeSource.Monotonic.markNow()
                val seconds = state.mark?.let { (now - it).inWholeMicroseconds / 1e6 }?.coerceIn(0.0, 0.1) ?: 0.0
                state.mark = now
                state.time = t
                val scale = state.scale ?: Spring(target.scale.toDouble()).also { state.scale = it }
                val lift = state.lift ?: Spring(target.liftEm.toDouble()).also { state.lift = it }
                val glow = state.glow ?: Spring(target.glow.toDouble()).also { state.glow = it }
                LyricsVisual(
                    scale = scale.step(target.scale.toDouble(), seconds, set.scaleF, set.scaleZ).toFloat(),
                    liftEm = lift.step(target.liftEm.toDouble(), seconds, set.liftF, set.liftZ).toFloat(),
                    glow = glow.step(target.glow.toDouble(), seconds, set.glowF, set.glowZ).toFloat().coerceIn(0f, 1f),
                    fill = target.fill,
                ).also { state.cached = it }
            }
        }
    }
}

private class SpringState {
    var mark: TimeSource.Monotonic.ValueTimeMark? = null
    var time: Long = Long.MIN_VALUE
    var cached: LyricsVisual? = null
    var scale: Spring? = null
    var lift: Spring? = null
    var glow: Spring? = null
}
