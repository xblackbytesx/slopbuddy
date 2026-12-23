// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

@file:OptIn(ExperimentalCoroutinesApi::class)

package com.xblackbytesx.slopbuddy.ui.chats

import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.chats.ModelChoice
import com.xblackbytesx.slopbuddy.chats.Reply
import com.xblackbytesx.slopbuddy.chats.ReplyPhase
import com.xblackbytesx.slopbuddy.data.LastChat
import com.xblackbytesx.slopbuddy.data.chat.ChatRow
import com.xblackbytesx.slopbuddy.data.chat.MessageRow
import com.xblackbytesx.slopbuddy.data.chat.PhotoRow
import com.xblackbytesx.slopbuddy.share.Attachments
import com.xblackbytesx.slopbuddy.share.Photo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * One chat. A new chat ([initialChatId] null) has no id until its first
 * message; the screen stays the same screen when it gets one, so nothing
 * animates mid-conversation.
 */
class ChatViewModel(private val graph: AppGraph, initialChatId: String?, draftId: String? = null) : ViewModel() {
    private val chatId = MutableStateFlow(initialChatId)
    val id: StateFlow<String?> = chatId.asStateFlow()

    /** Something to say above the message box (a photo that couldn't be read, a message that wasn't saved). */
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    /** Photos waiting in the message box (decision 38). */
    private val attachments = Attachments(viewModelScope, graph::photoPrep) { _problem.value = it }
    val attached: StateFlow<List<Photo>> = attachments.photos
    val preparing: StateFlow<Int> = attachments.preparing

    /** Words for the message box, once: a share's (decision 36), or yours after a send that failed. */
    private val _draftText = MutableStateFlow<String?>(null)
    val draftText: StateFlow<String?> = _draftText.asStateFlow()

    init {
        draftId?.let(graph.drafts::take)?.let { draft ->
            attachments.addReady(draft.photos)
            _draftText.value = draft.text.ifBlank { null }
        }
    }

    val chat: StateFlow<ChatRow?> = chatId
        .flatMapLatest { id -> if (id == null) flowOf(null) else graph.chats.chat(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** null while loading, so an existing chat never flashes its empty state. */
    val messages: StateFlow<List<MessageRow>?> = chatId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else graph.chats.messages(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), if (initialChatId == null) emptyList() else null)

    /** Sent photos by message, with their files on this phone. */
    val photos: StateFlow<Map<Long, List<PhotoRow>>> = chatId
        .flatMapLatest { id -> if (id == null) flowOf(emptyList()) else graph.chats.photos(id) }
        .map { rows -> rows.groupBy { it.messageId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val reply: StateFlow<Reply?> = chatId
        .flatMapLatest { id -> if (id == null) flowOf(null) else graph.chatHub.reply(id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** For a new chat: the model it will start with, the last one used if its server still exists. */
    private val _pending = MutableStateFlow(lastUsed())
    val pending: StateFlow<ModelChoice?> = _pending.asStateFlow()

    private fun lastUsed(): ModelChoice? = graph.prefs.lastChat?.takeIf { graph.servers.find(it.serverId) != null }
        ?.let { ModelChoice(it.serverId, it.model, it.title, it.contextLength) }

    /** Whether a new chat still needs a model picked. Waits for the servers, which may not be read yet after a restart. */
    suspend fun needsModel(): Boolean {
        graph.servers.load()
        if (_pending.value == null) _pending.value = lastUsed()
        return _pending.value == null
    }

    /** A message on its way into the chat; the box waits, so a second tap never sends it twice. */
    private val _sending = MutableStateFlow(false)
    val sending: StateFlow<Boolean> = _sending.asStateFlow()

    fun draftShown() { _draftText.value = null }

    fun addPhotos(uris: List<Uri>) = attachments.add(uris)
    fun removePhoto(photo: Photo) = attachments.remove(photo)

    /** "Send again" (decision 38): a photo the model no longer gets goes back into the box. */
    fun sendAgain(photo: PhotoRow) {
        attachments.addCopy(graph.chats.fileOf(photo), photo.mime, photo.width, photo.height, graph.drafts.photoDir)
    }

    fun problemShown() { _problem.value = null }

    fun send(text: String) {
        val clean = text.trim()
        if (clean.isEmpty() && attachments.photos.value.isEmpty()) return
        if (_sending.value) return giveBack(clean)
        _sending.value = true
        val photos = attachments.takeAll()
        fun notSent() {
            attachments.restore(photos)
            giveBack(clean)
        }
        viewModelScope.launch {
            try {
                val id = chatId.value
                if (id == null) {
                    val choice = _pending.value ?: return@launch notSent()
                    chatId.value = graph.chatHub.start(choice, clean, photos)
                } else if (!graph.chatHub.send(id, clean, photos)) {
                    notSent()
                }
            } catch (e: Exception) {
                notSent()
                _problem.value = "Couldn't save your message."
            } finally {
                _sending.value = false
            }
        }
    }

    private fun giveBack(text: String) { _draftText.value = text.ifEmpty { null } }

    /** Changes the saved chat; a phone that can't (its storage is full) says so. */
    private fun change(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: SQLiteException) {
                _problem.value = "This phone couldn't save that. Is its storage full?"
            }
        }
    }

    fun stop() {
        chatId.value?.let(graph.chatHub::stop)
    }

    fun regenerate() {
        val id = chatId.value ?: return
        change { graph.chatHub.regenerate(id) }
    }

    fun editLast(text: String) {
        val id = chatId.value ?: return
        val clean = text.trim().ifEmpty { return }
        change { graph.chatHub.editLast(id, clean) }
    }

    fun pick(choice: ModelChoice) {
        graph.prefs.lastChat = LastChat(choice.serverId, choice.model, choice.title, choice.contextLength)
        val id = chatId.value
        if (id == null) _pending.value = choice else change { graph.chatHub.switchModel(id, choice) }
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
