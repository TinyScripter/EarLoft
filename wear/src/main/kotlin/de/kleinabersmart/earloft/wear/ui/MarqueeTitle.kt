package de.kleinabersmart.earloft.wear.ui

import androidx.compose.foundation.basicMarquee
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Text

private val FADE = 20.dp

/** One line that scrolls through once if it is too long (U8). Its end then fades out, which says that there is more. */
@Composable
internal fun MarqueeTitle(text: String, style: TextStyle, modifier: Modifier = Modifier) {
    var room by remember { mutableIntStateOf(0) }
    var textWidth by remember { mutableIntStateOf(0) }
    Text(
        text,
        modifier = modifier
            .onSizeChanged { room = it.width }
            .then(if (room in 1..<textWidth) Modifier.fadingEnd() else Modifier)
            .basicMarquee(iterations = 1),
        textAlign = TextAlign.Center,
        maxLines = 1,
        style = style,
        onTextLayout = { textWidth = it.size.width },
    )
}

private fun Modifier.fadingEnd(): Modifier = graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val fade = FADE.toPx()
    val brush = if (layoutDirection == LayoutDirection.Ltr) {
        Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - fade, endX = size.width)
    } else {
        Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = fade)
    }
    drawRect(brush, blendMode = BlendMode.DstIn)
}
