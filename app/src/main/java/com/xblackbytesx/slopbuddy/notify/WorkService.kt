// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.notify

import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.xblackbytesx.slopbuddy.graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps the process, and with it the live connections of both hubs, alive
 * while an agent works or a chat answer is written (decision 28). It owns
 * no work itself: it shows the quiet ongoing notification Android requires
 * and stops itself when nothing is in progress.
 */
class WorkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val graph = graph
        lastStartId = startId
        val first = graph.watcher.busy.value
        // Android wants the notification at once, even if the work just ended.
        startForeground(Notifier.WORKING_ID, graph.notifier.working(first, graph.watcher.names(first)), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (watching == null) {
            watching = scope.launch {
                graph.watcher.busy.collectLatest { busy ->
                    if (!busy.any) {
                        // Marked stopped first: work that starts now starts the service again,
                        // and its newer start id keeps this one from stopping.
                        graph.watcher.serviceStopped()
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(lastStartId)
                    } else {
                        getSystemService(NotificationManager::class.java)
                            .notify(Notifier.WORKING_ID, graph.notifier.working(busy, graph.watcher.names(busy)))
                    }
                }
            }
        }
        // Nothing to pick up after being killed: the hubs restore runs themselves (decision 15).
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        graph.watcher.serviceStopped()
        super.onDestroy()
    }
}
