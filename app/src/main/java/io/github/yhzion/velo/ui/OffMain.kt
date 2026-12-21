package io.github.yhzion.velo.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * Runs [block] in [context] — off the main thread for IO — and hands its result back on the main thread, where the
 * caller writes Compose state. The composition's own dispatcher does not promise that in a Compose test: the rule's
 * UnconfinedTestDispatcher resumes the caller on the worker thread the block ran on, and the frame its state change
 * wakes can run there, where AndroidComposeView.requestLayout refuses another thread (#1256).
 */
internal suspend fun <T> offMain(context: CoroutineContext, block: suspend () -> T): T =
    withContext(Dispatchers.Main.immediate) { withContext(context) { block() } }
