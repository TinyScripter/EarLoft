package de.kleinabersmart.earloft.ui.settings

import android.content.res.Resources
import de.kleinabersmart.earloft.R
import de.kleinabersmart.earloft.ui.spoken.opmlImportMessage

/** Text of [message] for the snackbar (see `SettingsViewModel.report`). */
fun transferMessageText(resources: Resources, message: TransferMessage): String = when (message) {
    is TransferMessage.Imported -> opmlImportMessage(resources, message.result)
    TransferMessage.ImportFailed -> opmlImportMessage(resources, null)
    TransferMessage.Exported -> resources.getString(R.string.settings_opml_exported)
    TransferMessage.ExportFailed -> resources.getString(R.string.settings_opml_export_failed)
    TransferMessage.DatabaseImportStarted -> resources.getString(R.string.settings_db_import_started)
    is TransferMessage.DatabaseImported -> resources.getString(
        R.string.settings_db_import_imported,
        resources.getQuantityString(R.plurals.count_podcasts, message.result.feedsAdded, message.result.feedsAdded),
        resources.getQuantityString(R.plurals.count_episodes, message.result.progressApplied, message.result.progressApplied),
        message.result.progressKept + message.result.progressMissing,
        resources.getQuantityString(R.plurals.count_episodes, message.result.statsImported, message.result.statsImported),
    )
    is TransferMessage.DatabaseExported -> databaseExportMessage(resources, message.result)
    TransferMessage.DatabaseExportFailed -> databaseExportMessage(resources, null)
    TransferMessage.StatsReset -> resources.getString(R.string.settings_stats_reset_done)
    TransferMessage.DatabaseImportFailed -> resources.getString(R.string.settings_db_import_failed)
}
