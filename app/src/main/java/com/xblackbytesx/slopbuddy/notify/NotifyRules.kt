// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.notify

import com.xblackbytesx.slopbuddy.agents.LiveRun
import com.xblackbytesx.slopbuddy.agents.LiveTurn
import com.xblackbytesx.slopbuddy.agents.Phase
import com.xblackbytesx.slopbuddy.chats.Reply
import com.xblackbytesx.slopbuddy.chats.ReplyPhase

/** What the notifications should do after a change (decision 28). */
sealed interface Effect {
    /** An agent asks for approval and you are not looking at the app. */
    data class NeedsYou(val run: LiveRun) : Effect
    /** The approval was answered, or its run is gone. */
    data class ClearNeedsYou(val runKey: String) : Effect
    /** A run ended (done, failed or stopped) while you were away. */
    data class Finished(val run: LiveRun) : Effect
    /** A chat answer ended while you were away. */
    data class Answered(val chatId: String, val reply: Reply) : Effect
}

/** What is in progress, for the ongoing notification and the service. */
data class Busy(val agentIds: List<String>, val chats: Int) {
    val any: Boolean get() = agentIds.isNotEmpty() || chats > 0
}

/**
 * Turns snapshots of every run and reply into notification effects. Pure
 * and stateful: it remembers what it saw last and what it already said, so
 * each event is told once. While the app is in front nothing is posted
 * (the screen already shows it); an approval still waiting when you leave
 * is posted then.
 */
class NotifyRules {
    private val phases = HashMap<String, Phase>()
    private val notifiedApproval = HashMap<String, String>()
    private val writing = HashSet<String>()

    fun step(runs: List<LiveRun>, replies: Map<String, Reply>, foreground: Boolean): List<Effect> {
        val out = mutableListOf<Effect>()
        val seen = HashSet<String>()
        for (run in runs) {
            val key = runKey(run.agentId, run.sessionId)
            seen += key
            val turn = run.turn
            val before = phases[key]
            phases[key] = turn.phase

            val approval = approvalKey(turn)
            val told = notifiedApproval[key]
            if (approval != null) {
                if (!foreground && told != approval) {
                    notifiedApproval[key] = approval
                    out += Effect.NeedsYou(run)
                }
            } else if (told != null) {
                notifiedApproval.remove(key)
                out += Effect.ClearNeedsYou(key)
            }

            val endedNow = before != null && before.isActivePhase() && !turn.phase.isActivePhase()
            if (endedNow && !foreground) out += Effect.Finished(run)
        }
        for (gone in phases.keys - seen) {
            phases.remove(gone)
            if (notifiedApproval.remove(gone) != null) out += Effect.ClearNeedsYou(gone)
        }

        for ((chatId, reply) in replies) {
            if (reply.isWriting) {
                writing += chatId
            } else if (writing.remove(chatId)) {
                val worthTelling = reply.phase == ReplyPhase.DONE || reply.phase == ReplyPhase.FAILED
                if (worthTelling && !foreground) out += Effect.Answered(chatId, reply)
            }
        }
        writing.retainAll(replies.keys)
        return out
    }

    companion object {
        fun runKey(agentId: String, sessionId: String) = "$agentId/$sessionId"

        /** Identifies one approval question; null when nothing waits. */
        fun approvalKey(turn: LiveTurn): String? {
            if (turn.phase != Phase.NEEDS_YOU) return null
            val a = turn.approval ?: return null
            return a.requestId ?: "${turn.runId}:${a.command}:${a.description}"
        }

        fun busy(runs: List<LiveRun>, replies: Map<String, Reply>): Busy = Busy(
            agentIds = runs.filter { it.turn.isActive }.map { it.agentId }.distinct(),
            chats = replies.values.count { it.isWriting },
        )

        private fun Phase.isActivePhase() = this !in setOf(Phase.DONE, Phase.FAILED, Phase.STOPPED)
    }
}
