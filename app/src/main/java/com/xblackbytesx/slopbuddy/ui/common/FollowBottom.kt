// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.common

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/**
 * Keeps a conversation's newest item in view (decision 31), for lists in
 * reverse layout where index 0 is the newest.
 *
 * - After you send, it always goes to the bottom, as messaging apps do.
 * - When something new appears at the bottom (a reply starts, a saved turn
 *   replaces the live one), it follows only if you were already at or near
 *   the bottom. Reading further up is never interrupted.
 *
 * Needed because a lazy list keeps the item you are looking at anchored:
 * a reply inserted below your message would otherwise land just out of
 * sight. A reply that grows stays in view by itself in reverse layout.
 */
@Composable
fun FollowBottom(state: LazyListState, bottomKey: Any?, sentCount: Int) {
    LaunchedEffect(sentCount) {
        if (sentCount > 0) state.animateScrollToItem(0)
    }
    LaunchedEffect(bottomKey) {
        // The new item pushed the one you saw to index 1 (or 2: your message and its reply).
        if (bottomKey != null && state.firstVisibleItemIndex <= 2) state.animateScrollToItem(0)
    }
}
