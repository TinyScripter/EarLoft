package de.kleinabersmart.earloft.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.curvedComposable
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ListHeaderDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import androidx.wear.compose.material3.timeTextCurvedText
import androidx.wear.compose.material3.timeTextSeparator
import de.kleinabersmart.earloft.wear.R

/** Whether the page shows the phone, not the watch: lists and player look the same for both, so the phone's pages say so (U1). */
internal val LocalPhonePage = staticCompositionLocalOf { false }

/** A page of the phone: its headers and its player carry the phone symbol ([PageHeader], [PhoneTimeText]). */
@Composable
internal fun PhonePage(content: @Composable () -> Unit) = CompositionLocalProvider(LocalPhonePage provides true, content)

/** The title at the top of a list; on a page of the phone ([LocalPhonePage]) "Phone" with its symbol stands above it. */
@Composable
internal fun TransformingLazyColumnItemScope.PageHeader(title: String, transformationSpec: TransformationSpec, maxLines: Int = 2) {
    ListHeader(
        modifier = Modifier
            .minimumVerticalContentPadding(ListHeaderDefaults.minimumTopListContentPadding, ListHeaderDefaults.minimumBottomListContentPadding)
            .transformedHeight(this, transformationSpec),
        transformation = SurfaceTransformation(transformationSpec),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (LocalPhonePage.current) PhoneMark()
            Text(title, textAlign = TextAlign.Center, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PhoneMark() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Icon(
            painterResource(R.drawable.ic_phone),
            contentDescription = null,
            modifier = Modifier.size(12.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Text(stringResource(R.string.start_section_phone), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
    }
}

/** The clock with the phone symbol next to it: the phone's player has no header, and otherwise looks like the watch's. */
@Composable
internal fun PhoneTimeText() {
    val description = stringResource(R.string.start_section_phone)
    TimeText { time ->
        curvedComposable { Icon(painterResource(R.drawable.ic_phone), contentDescription = description, modifier = Modifier.size(14.dp)) }
        timeTextSeparator()
        timeTextCurvedText(time)
    }
}
