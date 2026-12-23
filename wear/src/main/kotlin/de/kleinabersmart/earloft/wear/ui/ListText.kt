package de.kleinabersmart.earloft.wear.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TextDefaults
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight

/**
 * Plain text as a list item. Buttons and headers shrink and fade towards the top and bottom edge by themselves (`SurfaceTransformation`),
 * a [Text] does not: at full width it lost its first and last letters on the round edge (WO-V1, WO-V16). Hence the same transformation
 * here, plus the side padding of a list header.
 */
@Composable
internal fun TransformingLazyColumnItemScope.ListText(
    text: String,
    transformationSpec: TransformationSpec,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text,
        modifier = Modifier
            .fillMaxWidth()
            .minimumVerticalContentPadding(TextDefaults.minimumTopListContentPadding, TextDefaults.minimumBottomListContentPadding)
            .transformedHeight(this, transformationSpec)
            .graphicsLayer { with(transformationSpec) { applyContainerTransformation(scrollProgress) } }
            .padding(horizontal = SIDE_PADDING),
        textAlign = TextAlign.Center,
        style = style,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** As in `ListHeaderDefaults.ContentPadding`. */
private val SIDE_PADDING = 14.dp
