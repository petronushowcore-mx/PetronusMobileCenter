package mcc.app.ui

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/**
 * the bottom bar shows one line at a time and the latest wins. Before, every message waited until the previous
 * one had been shown to the end (about 4 s each, 10 s for a line with “Restore”): ten fast taps meant ten lines in a
 * row, still arriving after the screen was left. collectLatest cancels the line on screen when a newer one comes; a
 * cancelled showSnackbar removes it. Root shows every feed of the bar through this (the plain lines and the undo lines).
 */
suspend fun <T> showLatest(source: Flow<T>, show: suspend (T) -> Unit) = source.collectLatest { show(it) }
