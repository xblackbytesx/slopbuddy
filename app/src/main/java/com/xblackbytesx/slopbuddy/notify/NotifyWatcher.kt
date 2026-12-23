// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.notify

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import com.xblackbytesx.slopbuddy.agents.AgentHub
import com.xblackbytesx.slopbuddy.chats.ChatHub
import com.xblackbytesx.slopbuddy.data.AgentStore
import com.xblackbytesx.slopbuddy.data.chat.ChatStore
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Watches both hubs for the whole process (decision 28): turns their
 * changes into notifications through [NotifyRules], and starts the work
 * service when something is in progress.
 */
class NotifyWatcher(
    private val context: Context,
    private val agentHub: AgentHub,
    private val chatHub: () -> ChatHub,
    private val agents: AgentStore,
    private val chats: () -> ChatStore,
    private val notifier: Notifier,
    private val foreground: StateFlow<Boolean>,
    private val scope: CoroutineScope,
) {
    private val rules = NotifyRules()
    private val _busy = MutableStateFlow(Busy(emptyList(), 0))
    val busy: StateFlow<Busy> = _busy.asStateFlow()
    private val serviceRunning = AtomicBoolean(false)

    fun start() {
        scope.launch {
            combine(agentHub.allRuns, chatHub().allReplies, foreground) { runs, replies, front -> Triple(runs, replies, front) }
                .collect { (runs, replies, front) ->
                    val effects = rules.step(runs, replies, front)
                    effects.forEach { apply(it) }
                    val now = NotifyRules.busy(runs, replies)
                    // Only when it changes: this runs for every word an agent writes, and a start
                    // Android refuses in the background is refused every time.
                    if (now != _busy.value) {
                        _busy.value = now
                        if (now.any) ensureService()
                    }
                }
        }
    }

    fun names(busy: Busy): List<String> = busy.agentIds.map { id -> agents.find(id)?.name ?: "An agent" }

    fun serviceStopped() = serviceRunning.set(false)

    private suspend fun apply(effect: Effect) {
        when (effect) {
            is Effect.NeedsYou -> notifier.needsYou(effect.run, nameOf(effect.run.agentId))
            is Effect.ClearNeedsYou -> notifier.clearNeedsYou(effect.runKey)
            is Effect.Finished -> notifier.finished(effect.run, nameOf(effect.run.agentId))
            is Effect.Answered -> {
                val title = chats().chatNow(effect.chatId)?.title ?: return
                notifier.answered(effect.chatId, effect.reply, title)
            }
        }
    }

    private fun nameOf(agentId: String) = agents.find(agentId)?.name ?: "Your agent"

    /**
     * Android lets a foreground service start only while the app is in
     * front (or just was). Work restored after the process died in the
     * background follows along without it until you open the app.
     */
    private fun ensureService() {
        if (!serviceRunning.compareAndSet(false, true)) return
        try {
            context.startForegroundService(Intent(context, WorkService::class.java))
        } catch (e: ForegroundServiceStartNotAllowedException) {
            serviceRunning.set(false)
        }
    }

    /** When the app comes to the front, start the service for work that began without it. */
    fun onForeground() {
        if (_busy.value.any) ensureService()
    }
}
