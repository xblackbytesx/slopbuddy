@file:OptIn(ExperimentalCoroutinesApi::class)

package com.xblackbytesx.slopbuddy.ui.chats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.chats.ModelChoice
import com.xblackbytesx.slopbuddy.chats.Reply
import com.xblackbytesx.slopbuddy.chats.ReplyPhase
import com.xblackbytesx.slopbuddy.data.LastChat
import com.xblackbytesx.slopbuddy.data.chat.ChatRow
import com.xblackbytesx.slopbuddy.data.chat.MessageRow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * One chat. A new chat ([initialChatId] null) has no id until its first
 * message; the screen stays the same screen when it gets one, so nothing
 * animates mid-conversation.
 */
class ChatViewModel(private val graph: AppGraph, initialChatId: String?) : ViewModel() {
    private val chatId = MutableStateFlow(initialChatId)
    val id: StateFlow<String?> = chatId.asStateFlow()

    val chat: StateFlow<ChatRow?> = chatId
        .flatMapLatest { id -> if (id == null) flowOf(null) else graph.chats.chat(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** null while loading, so an existing chat never flashes its empty state. */
    val messages: StateFlow<List<MessageRow>?> = chatId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else graph.chats.messages(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), if (initialChatId == null) emptyList() else null)

    val reply: StateFlow<Reply?> = chatId
        .flatMapLatest { id -> if (id == null) flowOf(null) else graph.chatHub.reply(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** For a new chat: the model it will start with, the last one used if its server still exists. */
    private val _pending = MutableStateFlow(
        graph.prefs.lastChat?.takeIf { graph.servers.find(it.serverId) != null }
            ?.let { ModelChoice(it.serverId, it.model, it.title, it.contextLength) },
    )
    val pending: StateFlow<ModelChoice?> = _pending.asStateFlow()

    fun send(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch {
            val id = chatId.value
            if (id == null) {
                val choice = _pending.value ?: return@launch
                chatId.value = graph.chatHub.start(choice, clean)
            } else {
                graph.chatHub.send(id, clean)
            }
        }
    }

    fun stop() {
        chatId.value?.let(graph.chatHub::stop)
    }

    fun regenerate() {
        val id = chatId.value ?: return
        viewModelScope.launch { graph.chatHub.regenerate(id) }
    }

    fun editLast(text: String) {
        val id = chatId.value ?: return
        val clean = text.trim().ifEmpty { return }
        viewModelScope.launch { graph.chatHub.editLast(id, clean) }
    }

    fun pick(choice: ModelChoice) {
        graph.prefs.lastChat = LastChat(choice.serverId, choice.model, choice.title, choice.contextLength)
        val id = chatId.value
        if (id == null) _pending.value = choice else viewModelScope.launch { graph.chatHub.switchModel(id, choice) }
    }
}

/**
 * Whether the live reply is still needed on screen: while it is written,
 * and after, until its saved copy has arrived (or when nothing was saved).
 */
internal fun showLive(reply: Reply?, messages: List<MessageRow>): Boolean {
    if (reply == null) return false
    if (reply.isWriting) return true
    val saved = reply.savedId ?: return reply.phase != ReplyPhase.DONE || reply.text.isNotEmpty()
    return messages.none { it.id == saved }
}
