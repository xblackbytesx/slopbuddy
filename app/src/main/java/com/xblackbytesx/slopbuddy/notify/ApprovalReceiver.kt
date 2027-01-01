// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.agents.LiveRun
import com.xblackbytesx.slopbuddy.agents.Phase
import com.xblackbytesx.slopbuddy.graph
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Allow once" and "Don't allow" from an approval notification (decision
 * 29). Not exported; reached only through the notification's immutable
 * PendingIntent, which Android runs only after the phone is unlocked.
 */
class ApprovalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val agentId = intent.getStringExtra(AGENT) ?: return
        val sessionId = intent.getStringExtra(SESSION) ?: return
        val requestId = intent.getStringExtra(REQUEST) ?: return
        val choice = intent.getStringExtra(CHOICE)?.let { name -> ApprovalChoice.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } } ?: return
        // Only the two answers a notification offers; never "always" or "for this session".
        if (choice != ApprovalChoice.ONCE && choice != ApprovalChoice.DENY) return

        val graph = context.graph
        val pending = goAsync()
        graph.scope.launch {
            try {
                // Android allows a broadcast about ten seconds.
                withTimeout(9_000) { answer(graph, agentId, sessionId, requestId, choice) }
            } catch (e: Exception) {
                graph.notifier.answerFailed(agentId, sessionId, graph.agents.find(agentId)?.name ?: "Your agent")
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        /**
         * Answers [requestId] if it is still the question waiting. After the
         * process was ended the run comes back without its question and
         * replays from the start, so this waits until that question is back
         * or the run turns out to be over.
         */
        internal suspend fun answer(graph: AppGraph, agentId: String, sessionId: String, requestId: String, choice: ApprovalChoice) {
            fun turnIn(runs: List<LiveRun>) = runs.firstOrNull { it.agentId == agentId && it.sessionId == sessionId }?.turn
            withTimeoutOrNull(5_000) {
                graph.hub.allRuns.first { runs ->
                    val turn = turnIn(runs)
                    turn != null && (!turn.isActive || turn.approval?.requestId == requestId)
                }
            }
            if (graph.hub.approveRequest(agentId, sessionId, requestId, choice)) {
                graph.notifier.clearNeedsYou(NotifyRules.runKey(agentId, sessionId))
                return
            }
            when (turnIn(graph.hub.allRuns.first())?.phase) {
                // Not connected yet, so nobody knows whether it still waits: say the answer didn't get through.
                Phase.RECONNECTING -> throw IOException("the run is not back yet")
                // A newer question has its own notification in this one's place.
                Phase.NEEDS_YOU -> Unit
                else -> graph.notifier.clearNeedsYou(NotifyRules.runKey(agentId, sessionId))
            }
        }

        const val AGENT = "agent"
        const val SESSION = "session"
        const val REQUEST = "request"
        const val CHOICE = "choice"
    }
}
