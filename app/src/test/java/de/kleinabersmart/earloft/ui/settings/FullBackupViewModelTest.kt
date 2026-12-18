package de.kleinabersmart.earloft.ui.settings

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import de.kleinabersmart.earloft.core.data.backup.FullBackup
import de.kleinabersmart.earloft.core.data.di.ApplicationScope
import de.kleinabersmart.earloft.core.data.podcast.PodcastRefresher
import de.kleinabersmart.earloft.testing.MainDispatcherRule
import de.kleinabersmart.earloft.core.ui.snackbar.Snackbars
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Inject

/** The full backup says when it fails for a reason other than reading or writing (review5 P44). */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(RobolectricTestRunner::class)
class FullBackupViewModelTest {

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val main = MainDispatcherRule()

    @Inject @ApplicationContext lateinit var context: Context
    @Inject @ApplicationScope lateinit var applicationScope: CoroutineScope
    @Inject lateinit var snackbars: Snackbars
    @Inject lateinit var fullBackup: FullBackup
    @Inject lateinit var podcastRefresher: PodcastRefresher

    private val viewModel by lazy { FullBackupViewModel(fullBackup, podcastRefresher, context, applicationScope, snackbars) }

    @Before
    fun setUp() {
        hilt.inject()
    }

    @Test
    fun `a backup to or from a file whose permission was taken back reports the failure`() = runTest {
        val revoked = revokedFile(context)
        awaitSnackbar(snackbars, fullBackupMessage(context.resources, FullBackupMessage.ExportFailed)) { viewModel.export(revoked) }
        awaitSnackbar(snackbars, fullBackupMessage(context.resources, FullBackupMessage.ImportUnreadable)) { viewModel.import(revoked) }
    }
}
