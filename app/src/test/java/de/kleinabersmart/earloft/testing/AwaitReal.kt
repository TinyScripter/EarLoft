package de.kleinabersmart.earloft.testing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Waits for [block] in real time. In `runTest`, `withTimeout` would run in virtual time and fire immediately while
 * Room is still working on its own thread.
 */
suspend fun <T> awaitReal(timeout: Duration = 5.seconds, block: suspend () -> T): T =
    withContext(Dispatchers.Default) { withTimeout(timeout) { block() } }

/**
 * Runs [action] and waits in real time until the coroutines it launched in [scope] have finished, e.g. an undo that the app
 * runs in its application scope.
 *
 * A test must not end while such a coroutine is still editing a DataStore. The DataStores live as long as the test JVM, and
 * DataStore runs the transform of an edit on the caller's dispatcher while it holds its write lock. An undo runs on
 * `Dispatchers.Main`; once [MainDispatcherRule] has reset Main, that transform is never run and every later edit of the same
 * DataStore in this JVM hangs until `runTest` gives up.
 */
suspend fun awaitLaunched(scope: CoroutineScope, action: () -> Unit) {
    val before = scope.coroutineContext.job.children.toSet()
    action()
    val launched = scope.coroutineContext.job.children.filterNot { it in before }.toList()
    awaitReal { launched.joinAll() }
}

/** Waits in real time until everything running in [scope] has finished; for a scope the test created itself. */
suspend fun awaitIdle(scope: CoroutineScope) {
    awaitReal { scope.coroutineContext.job.children.toList().joinAll() }
}
