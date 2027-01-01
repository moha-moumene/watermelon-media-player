package com.watermelon.player

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Keeps the song you are moving under your finger: after each move the list is scrolled so the row stays
 * at the same place on screen (or jumps to the top for "move to top"), and the row is highlighted.
 */
class ReorderFocus(val state: LazyListState) {
    var key by mutableStateOf<String?>(null); private set
    var toTop = false; private set
    var toBottom = false; private set
    private var anchor = 0
    fun clear() { key = null; toTop = false; toBottom = false }
    fun mark(k: String, top: Boolean = false, bottom: Boolean = false) {
        key = k; toTop = top; toBottom = bottom
        anchor = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == k }?.offset ?: 0
    }
    suspend fun follow(order: List<String>) {
        val k = key ?: return
        val idx = order.indexOf(k)
        if (idx < 0) return
        when {
            toTop -> state.scrollToItem(0)
            toBottom -> state.scrollToItem(order.size - 1)
            else -> {
                withFrameNanos { }
                val info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == k }
                if (info != null) state.dispatchRawDelta((info.offset - anchor).toFloat()) else state.scrollToItem((idx - 2).coerceAtLeast(0))
            }
        }
    }
}

@Composable
fun rememberReorderFocus(state: LazyListState, order: List<String>): ReorderFocus {
    val f = remember(state) { ReorderFocus(state) }
    LaunchedEffect(order) { f.follow(order) }
    return f
}

/** ⏫ to the top, ▲ one up, ▼ one down, ⏬ to the bottom. */
@Composable
fun RowScope.ReorderButtons(index: Int, last: Int, onTop: () -> Unit, onUp: () -> Unit, onDown: () -> Unit, onBottom: () -> Unit) {
    val m = Modifier.defaultMinSize(minWidth = 26.dp, minHeight = 34.dp)
    val pad = PaddingValues(1.dp)
    TextButton(onClick = onTop, enabled = index > 0, contentPadding = pad, modifier = m) { Text("⏫") }
    TextButton(onClick = onUp, enabled = index > 0, contentPadding = pad, modifier = m) { Text("▲", color = Seed) }
    TextButton(onClick = onDown, enabled = index < last, contentPadding = pad, modifier = m) { Text("▼", color = Seed) }
    TextButton(onClick = onBottom, enabled = index < last, contentPadding = pad, modifier = m) { Text("⏬") }
}
