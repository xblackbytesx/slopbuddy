package com.xblackbytesx.slopbuddy

import android.content.Intent
import android.os.Bundle
import androidx.navigation3.runtime.NavKey
import com.xblackbytesx.slopbuddy.notify.Notifier
import com.xblackbytesx.slopbuddy.ui.AgentKey
import com.xblackbytesx.slopbuddy.ui.ChatKey
import com.xblackbytesx.slopbuddy.ui.HomeKey
import com.xblackbytesx.slopbuddy.ui.SessionKey
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xblackbytesx.slopbuddy.ui.SlopBuddyRoot
import com.xblackbytesx.slopbuddy.ui.theme.SlopBuddyTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val graph = graph
        if (savedInstanceState == null) openFrom(intent)
        setContent {
            val theme by graph.prefs.theme.collectAsStateWithLifecycle()
            val trueBlack by graph.prefs.trueBlack.collectAsStateWithLifecycle()
            SlopBuddyTheme(theme, trueBlack) {
                SlopBuddyRoot(graph)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFrom(intent)
    }

    /**
     * A notification tap opens its session or chat (decision 28). Extras
     * only choose a screen; they never act. Unknown ids open nothing.
     */
    private fun openFrom(intent: Intent) {
        val graph = graph
        val agentId = intent.getStringExtra(Notifier.OPEN_AGENT)
        val sessionId = intent.getStringExtra(Notifier.OPEN_SESSION)
        val chatId = intent.getStringExtra(Notifier.OPEN_CHAT)
        graph.scope.launch {
            val keys: List<NavKey> = when {
                agentId != null && sessionId != null -> {
                    graph.agents.load()
                    if (graph.agents.find(agentId) == null) return@launch
                    listOf(HomeKey, AgentKey(agentId), SessionKey(agentId, sessionId))
                }
                chatId != null -> {
                    if (graph.chats.chatNow(chatId) == null) return@launch
                    listOf(HomeKey, ChatKey(chatId))
                }
                else -> return@launch
            }
            graph.opens.emit(keys)
        }
    }
}
