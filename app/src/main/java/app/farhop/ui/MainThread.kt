package app.farhop.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Navigation must run on the main thread. A screen callback that follows database work
 * hops back first, whatever thread that work resumed on (immediate: no extra frame when
 * it already is the main thread).
 */
suspend fun onMain(block: () -> Unit) = withContext(Dispatchers.Main.immediate) { block() }
