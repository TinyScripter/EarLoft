package de.kleinabersmart.earloft.wear.tile

import android.content.ComponentName
import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.wear.protolayout.ActionBuilders.booleanExtra
import androidx.wear.protolayout.ActionBuilders.launchAction
import androidx.wear.protolayout.DeviceParametersBuilders.DeviceParameters
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders.CONTENT_SCALE_MODE_CROP
import androidx.wear.protolayout.LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER
import androidx.wear.protolayout.LayoutElementBuilders.LayoutElement
import androidx.wear.protolayout.LayoutElementBuilders.TEXT_ALIGN_START
import androidx.wear.protolayout.LayoutElementBuilders.VERTICAL_ALIGN_CENTER
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.ProtoLayoutScope
import androidx.wear.protolayout.layout.androidImageResource
import androidx.wear.protolayout.layout.basicImage
import androidx.wear.protolayout.layout.box
import androidx.wear.protolayout.layout.column
import androidx.wear.protolayout.layout.imageResource
import androidx.wear.protolayout.layout.inlineImageResource
import androidx.wear.protolayout.layout.row
import androidx.wear.protolayout.layout.spacer
import androidx.wear.protolayout.material3.ButtonColors
import androidx.wear.protolayout.material3.ButtonDefaults.filledButtonColors
import androidx.wear.protolayout.material3.ColorScheme
import androidx.wear.protolayout.material3.MaterialScope
import androidx.wear.protolayout.material3.Typography
import androidx.wear.protolayout.material3.icon
import androidx.wear.protolayout.material3.iconButton
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.material3.textEdgeButton
import androidx.wear.protolayout.modifiers.LayoutModifier
import androidx.wear.protolayout.modifiers.clearSemantics
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.contentDescription
import androidx.wear.protolayout.modifiers.loadAction
import androidx.wear.protolayout.modifiers.padding
import androidx.wear.protolayout.types.argb
import androidx.wear.protolayout.types.layoutString
import de.kleinabersmart.earloft.core.data.spoken.SeekSteps
import de.kleinabersmart.earloft.core.playback.EXTRA_OPEN_NOW_PLAYING
import de.kleinabersmart.earloft.wear.EXTRA_OPEN_START
import de.kleinabersmart.earloft.wear.MainActivity
import de.kleinabersmart.earloft.wear.R
import de.kleinabersmart.earloft.wear.ui.PlayerButtonSizes
import de.kleinabersmart.earloft.wear.ui.albumColorScheme
import de.kleinabersmart.earloft.wear.ui.playerButtonSizes
import androidx.wear.compose.material3.ColorScheme as WearColorScheme

/** Everything the tile shows; without [playback] nothing has been played on the watch yet. */
internal class TileContent(val playback: TilePlayback?, val seek: SeekSteps, val image: TileImage?)

/**
 * Title and artist (tap: now playing view), the player's three main buttons and "Library" (tap: start screen) at the bottom, over
 * the darkened cover and in the album's colors like the now playing view.
 */
internal fun playbackTileLayout(
    context: Context,
    scope: ProtoLayoutScope,
    device: DeviceParameters,
    content: TileContent,
): LayoutElement = materialScopeWithResources(
    context = context,
    protoLayoutScope = scope,
    deviceConfiguration = device,
    // The album's colors, as in the app, instead of those of the watch face.
    allowDynamicTheme = false,
    defaultColorScheme = tileColorScheme(content.image?.seedColor),
) {
    val playback = content.playback
    val foreground = primaryLayout(
        titleSlot = {
            text(
                (playback?.title ?: context.getString(R.string.app_name)).layoutString,
                modifier = if (playback == null) LayoutModifier else LayoutModifier.clickable(openClickable(OPEN_PLAYER_ID, EXTRA_OPEN_NOW_PLAYING)),
                maxLines = 1,
                alignment = SINGLE_LINE_ALIGNMENT,
            )
        },
        mainSlot = {
            if (playback == null) {
                text(context.getString(R.string.player_nothing).layoutString, typography = Typography.BODY_LARGE, maxLines = 2)
            } else {
                playbackControls(playback, content.seek)
            }
        },
        bottomSlot = {
            textEdgeButton(
                onClick = openClickable(OPEN_START_ID, EXTRA_OPEN_START),
                colors = containerButtonColors(),
                labelContent = { text(context.getString(R.string.tile_library).layoutString) },
            )
        },
    )
    val background = content.image?.background?.let { jpeg ->
        scope.basicImage(
            resource = imageResource(inlineImage = inlineImageResource(jpeg, content.image.sizePx, content.image.sizePx)),
            width = expand(),
            height = expand(),
            modifier = LayoutModifier.clearSemantics(),
            contentScaleMode = CONTENT_SCALE_MODE_CROP,
        )
    }
    box(*listOfNotNull(background, foreground).toTypedArray(), width = expand(), height = expand())
}

private fun MaterialScope.playbackControls(playback: TilePlayback, seek: SeekSteps): LayoutElement {
    val sizes = playerButtonSizes(deviceConfiguration.screenWidthDp.dp)
    val secondLine = when {
        playback.needsOutput -> context.getString(R.string.player_no_output)
        else -> playback.chapter?.takeIf { it.isNotBlank() } ?: playback.artist
    }
    val gap = spacer(width = dp(sizes.gap.value))
    val buttons = row(
        if (playback.isSpoken) {
            val back = seek.backSeconds
            seekButton(TileCommand.SKIP_BACK, R.drawable.ic_replay, back, plural(R.plurals.player_skip_back, back), sizes)
        } else {
            skipButton(TileCommand.PREVIOUS, R.drawable.ic_skip_previous, R.string.player_previous, sizes)
        },
        gap,
        playPauseButton(playback.isPlaying, sizes),
        gap,
        if (playback.isSpoken) {
            val forward = seek.forwardSeconds
            seekButton(TileCommand.SKIP_FORWARD, R.drawable.ic_forward, forward, plural(R.plurals.player_skip_forward, forward), sizes)
        } else {
            skipButton(TileCommand.NEXT, R.drawable.ic_skip_next, R.string.player_next, sizes)
        },
        verticalAlignment = VERTICAL_ALIGN_CENTER,
    )
    val line = text(
        secondLine.layoutString,
        modifier = LayoutModifier.clickable(openClickable(OPEN_PLAYER_DETAIL_ID, EXTRA_OPEN_NOW_PLAYING)),
        typography = Typography.BODY_SMALL,
        color = colorScheme.onBackground,
        maxLines = 1,
        alignment = SINGLE_LINE_ALIGNMENT,
    )
    return column(
        *listOfNotNull(line.takeIf { secondLine.isNotBlank() }, spacer(height = dp(sizes.textGap.value)), buttons).toTypedArray(),
        horizontalAlignment = HORIZONTAL_ALIGN_CENTER,
    )
}

private fun MaterialScope.playPauseButton(playing: Boolean, sizes: PlayerButtonSizes): LayoutElement = iconButton(
    onClick = commandClickable(if (playing) TileCommand.PAUSE else TileCommand.PLAY),
    modifier = LayoutModifier.contentDescription(context.getString(if (playing) R.string.player_pause else R.string.player_play)),
    width = dp(sizes.play.value),
    height = dp(sizes.play.value),
    colors = filledButtonColors(),
    iconContent = { icon(imageResource(androidImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play))) },
)

private fun MaterialScope.skipButton(command: TileCommand, iconRes: Int, descriptionRes: Int, sizes: PlayerButtonSizes): LayoutElement =
    iconButton(
        onClick = commandClickable(command),
        modifier = LayoutModifier.contentDescription(context.getString(descriptionRes)),
        width = dp(sizes.skip.width.value),
        height = dp(sizes.skip.height.value),
        colors = containerButtonColors(),
        iconContent = { icon(imageResource(androidImageResource(iconRes))) },
    )

/** Like the player's button of the same name: the seconds stand in the arrow and don't grow with the font size. */
private fun MaterialScope.seekButton(
    command: TileCommand,
    iconRes: Int,
    seconds: Int,
    description: String,
    sizes: PlayerButtonSizes,
): LayoutElement = iconButton(
    onClick = commandClickable(command),
    modifier = LayoutModifier.contentDescription(description),
    width = dp(sizes.skip.width.value),
    height = dp(sizes.skip.height.value),
    colors = containerButtonColors(),
    iconContent = {
        box(
            icon(imageResource(androidImageResource(iconRes)), width = dp(SEEK_ICON_DP), height = dp(SEEK_ICON_DP)),
            text(
                seconds.toString().layoutString,
                modifier = LayoutModifier.padding(start = 0f, top = SEEK_NUMBER_OFFSET_DP, end = 0f, bottom = 0f).clearSemantics(),
                typography = Typography.BODY_EXTRA_SMALL,
                color = colorScheme.onPrimaryContainer,
                scalable = false,
            ),
            horizontalAlignment = HORIZONTAL_ALIGN_CENTER,
            verticalAlignment = VERTICAL_ALIGN_CENTER,
        )
    },
)

private fun MaterialScope.containerButtonColors() = ButtonColors(
    containerColor = colorScheme.primaryContainer,
    iconColor = colorScheme.onPrimaryContainer,
    labelColor = colorScheme.onPrimaryContainer,
)

private fun MaterialScope.plural(res: Int, count: Int): String = context.resources.getQuantityString(res, count, count)

/**
 * Has the system ask [PlaybackTileService] for the tile again, which carries out [command] first. Not a `PendingIntent` to a receiver: the
 * tile then only changed with `requestUpdate`, which the system holds back for half a minute after the last one.
 */
private fun commandClickable(command: TileCommand): Clickable = clickable(action = loadAction(), id = command.id)

/** Opens the app with [extra]; the activity is `singleTop`, so an open app only gets the new intent. */
private fun MaterialScope.openClickable(id: String, extra: String): Clickable = clickable(
    action = launchAction(ComponentName(context, MainActivity::class.java), mapOf(extra to booleanExtra(true))),
    id = id,
)

/** The colors of the now playing view for the album color [seedColor]; without one those of the app. */
private fun tileColorScheme(seedColor: Int?): ColorScheme {
    val base = WearColorScheme()
    val scheme = if (seedColor == null) base else albumColorScheme(base, seedColor)
    fun Color.layout() = toArgb().argb
    return ColorScheme(
        primary = scheme.primary.layout(),
        primaryDim = scheme.primaryDim.layout(),
        primaryContainer = scheme.primaryContainer.layout(),
        onPrimary = scheme.onPrimary.layout(),
        onPrimaryContainer = scheme.onPrimaryContainer.layout(),
        onSurface = scheme.onSurface.layout(),
        onSurfaceVariant = scheme.onSurfaceVariant.layout(),
        onBackground = scheme.onBackground.layout(),
    )
}

/**
 * For single lines that may be cut off. They are centered as a whole anyway; with centered text, Wear OS 3 also counts the letters it
 * has cut off and moves the line so far to the left that its beginning is missing.
 */
private const val SINGLE_LINE_ALIGNMENT = TEXT_ALIGN_START

private const val OPEN_PLAYER_ID = "open_player"
private const val OPEN_PLAYER_DETAIL_ID = "open_player_detail"
private const val OPEN_START_ID = "open_start"
private const val SEEK_ICON_DP = 38f

/** Below the arrow's tip; half of it is the offset from the center. */
private const val SEEK_NUMBER_OFFSET_DP = 6f
