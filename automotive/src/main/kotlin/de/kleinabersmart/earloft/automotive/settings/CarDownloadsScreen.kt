package de.kleinabersmart.earloft.automotive.settings

import android.text.format.Formatter
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.kleinabersmart.earloft.automotive.R
import de.kleinabersmart.earloft.core.ui.components.ListItem
import de.kleinabersmart.earloft.core.ui.components.group
import de.kleinabersmart.earloft.core.ui.settings.ClickRow
import de.kleinabersmart.earloft.core.ui.settings.SettingsPage
import de.kleinabersmart.earloft.core.ui.settings.SwitchRow
import de.kleinabersmart.earloft.core.designsystem.R as DesignR
import de.kleinabersmart.earloft.core.ui.R as UiR

/** Bytes per GB as the limit counts them (decimal, like the system's storage display). */
private const val BYTES_PER_GB = 1_000_000_000L

/**
 * Car → Settings → Downloads (concept 18.8, decision A3): which areas download from "Continue listening" and the favorites, the
 * one limit they share, what they take, and "Delete all".
 */
@Composable
fun CarDownloadsScreen(
    onBack: () -> Unit,
    viewModel: CarDownloadsViewModel = hiltViewModel(),
) {
    val choice by viewModel.choice.collectAsStateWithLifecycle()
    val used by viewModel.usedBytes.collectAsStateWithLifecycle()
    val rules = viewModel.rules
    val context = LocalContext.current
    var confirmDelete by rememberSaveable { mutableStateOf(false) }

    SettingsPage(stringResource(R.string.car_downloads_title), onBack) {
        val current = choice ?: return@SettingsPage
        group("automatic", R.string.car_downloads_automatic) {
            row("episodes") {
                SwitchRow(
                    title = stringResource(UiR.string.settings_podcasts),
                    summary = pluralStringResource(R.plurals.car_downloads_episodes_summary, rules.episodes, rules.episodes),
                    icon = DesignR.drawable.ic_playlist_play,
                    checked = current.episodes,
                    onCheckedChange = viewModel::setEpisodes,
                )
            }
            row("books") {
                SwitchRow(
                    title = stringResource(UiR.string.settings_audiobooks),
                    summary = pluralStringResource(R.plurals.car_downloads_books_summary, rules.books, rules.books),
                    icon = DesignR.drawable.ic_book,
                    checked = current.books,
                    onCheckedChange = viewModel::setBooks,
                )
            }
            row("music") {
                SwitchRow(
                    title = stringResource(R.string.car_downloads_music),
                    summary = stringResource(R.string.car_downloads_music_summary),
                    icon = DesignR.drawable.ic_music_note,
                    checked = current.music,
                    onCheckedChange = viewModel::setMusic,
                )
            }
        }
        group("limit", R.string.car_downloads_limit) {
            rules.choicesGb.forEach { gb ->
                row("limit-$gb") {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.car_downloads_limit_gb, gb)) },
                        leadingContent = { RadioButton(selected = current.limitGb == gb, onClick = null) },
                        modifier = Modifier
                            .heightIn(min = 56.dp)
                            .selectable(selected = current.limitGb == gb, role = Role.RadioButton, onClick = { viewModel.setLimitGb(gb) }),
                    )
                }
            }
            row("used") {
                val usedText = used?.let { Formatter.formatShortFileSize(context, it) } ?: "…"
                val limitText = Formatter.formatShortFileSize(context, current.limitGb * BYTES_PER_GB)
                ClickRow(
                    title = stringResource(R.string.car_downloads_delete_all),
                    value = stringResource(R.string.car_downloads_used, usedText, limitText),
                    icon = DesignR.drawable.ic_delete,
                    onClick = { confirmDelete = true },
                )
            }
        }
        item(key = "hint") {
            Text(
                stringResource(R.string.car_downloads_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            )
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            text = { Text(stringResource(R.string.car_downloads_delete_all_confirm)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    viewModel.deleteAll()
                }) { Text(stringResource(R.string.car_downloads_delete)) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(UiR.string.action_cancel)) } },
        )
    }
}
