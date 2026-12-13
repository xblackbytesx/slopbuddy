// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.xblackbytesx.slopbuddy.graph
import com.xblackbytesx.slopbuddy.protocol.hermes.ApprovalChoice
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
        val choice = intent.getStringExtra(CHOICE)?.let(ApprovalChoice::fromWire) ?: return
        // Only the two answers a notification offers; never "always" or "for this session".
        if (choice != ApprovalChoice.ONCE && choice != ApprovalChoice.DENY) return

        val graph = context.graph
        val pending = goAsync()
        graph.scope.launch {
            val key = NotifyRules.runKey(agentId, sessionId)
            try {
                // After the process was ended, the run comes back as it replays; give it a moment.
                withTimeoutOrNull(10_000) {
                    graph.hub.allRuns.first { runs -> runs.any { NotifyRules.runKey(it.agentId, it.sessionId) == key } }
                }
                val answered = graph.hub.approveRequest(agentId, sessionId, requestId, choice)
                // Not answered: the question changed or was answered elsewhere; the watcher shows what is current.
                if (answered) graph.notifier.clearNeedsYou(key)
            } catch (e: Exception) {
                val name = graph.agents.find(agentId)?.name ?: "Your agent"
                graph.notifier.answerFailed(agentId, sessionId, name)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val AGENT = "agent"
        const val SESSION = "session"
        const val REQUEST = "request"
        const val CHOICE = "choice"
    }
}
