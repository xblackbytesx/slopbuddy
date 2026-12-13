// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

@file:OptIn(ExperimentalCoroutinesApi::class)

package com.xblackbytesx.slopbuddy.ui.agents

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xblackbytesx.slopbuddy.AppGraph
import com.xblackbytesx.slopbuddy.agents.LiveTurn
import com.xblackbytesx.slopbuddy.agents.Transcript
import com.xblackbytesx.slopbuddy.agents.TranscriptItem
import com.xblackbytesx.slopbuddy.agents.describe
import com.xblackbytesx.slopbuddy.protocol.hermes.ApprovalChoice
import com.xblackbytesx.slopbuddy.protocol.hermes.ModelOptions
import com.xblackbytesx.slopbuddy.protocol.hermes.RunModel
import android.net.Uri
import com.xblackbytesx.slopbuddy.share.Attachments
import com.xblackbytesx.slopbuddy.share.Photo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SessionUi(
    val title: String? = null,
    val items: List<TranscriptItem> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    /** What you sent while the run is being set up, shown at once. */
    val sending: String? = null,
    val sendingPhotos: List<String> = emptyList(),
    /** The model you picked for this session; null: the agent's default (decision 33). */
    val model: RunModel? = null,
)

/** The agent's models, for the picker; loaded when it opens. */
data class ModelsUi(val options: ModelOptions? = null, val loading: Boolean = false, val error: String? = null) {
    val default: RunModel? get() = options?.model?.let { RunModel(it, options.provider) }
}

class SessionViewModel(
    private val graph: AppGraph,
    val agentId: String,
    initialSessionId: String?,
    draftId: String? = null,
) : ViewModel() {
    private val sessionId = MutableStateFlow(initialSessionId)

    /** Photos waiting in the message box (decision 37), and how many are still being prepared. */
    private val attachments = Attachments(viewModelScope, graph::photoPrep) { msg -> _ui.update { it.copy(error = msg) } }
    val photos: StateFlow<List<Photo>> = attachments.photos
    val preparing: StateFlow<Int> = attachments.preparing

    /** A share's text for the message box, once (decision 36); the screen clears it after use. */
    private val _draftText = MutableStateFlow<String?>(null)
    val draftText: StateFlow<String?> = _draftText.asStateFlow()
    private val _ui = MutableStateFlow(SessionUi(loading = initialSessionId != null))
    val ui: StateFlow<SessionUi> = _ui.asStateFlow()

    val live: StateFlow<LiveTurn?> = sessionId
        .flatMapLatest { id -> if (id == null) flowOf(null) else graph.hub.live(agentId, id) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val currentSessionId: String? get() = sessionId.value

    /**
     * The session shown, which a new session gets with its first message.
     * The screen goes by this, never by the id it was opened with (decision 35).
     */
    val session: StateFlow<String?> = sessionId.asStateFlow()

    private val _models = MutableStateFlow(ModelsUi())
    val models: StateFlow<ModelsUi> = _models.asStateFlow()

    init {
        draftId?.let(graph.drafts::take)?.let { draft ->
            attachments.addReady(draft.photos)
            _draftText.value = draft.text.ifBlank { null }
        }
        if (initialSessionId != null) {
            reload()
            viewModelScope.launch {
                val picked = graph.hub.sessionModels.get(agentId, initialSessionId)
                _ui.update { it.copy(model = picked) }
            }
        }
        // The default's name for the chip, quietly; the picker asks again when opened.
        loadModels()
        viewModelScope.launch {
            graph.hub.runFinished.collect { done ->
                if (done.agentId == agentId && done.sessionId == sessionId.value) reload()
            }
        }
    }

    private var loadedAt = 0L
    private var reloading = false

    /** On coming back to the screen: reload if the transcript is older than 30 s or failed. */
    fun refreshIfStale() {
        if (sessionId.value == null || reloading) return
        if (_ui.value.error != null || System.currentTimeMillis() - loadedAt > 30_000) reload()
    }

    fun reload() {
        val id = sessionId.value ?: return
        reloading = true
        // Only an empty screen shows loading; one with a transcript keeps it while it refreshes.
        _ui.update { it.copy(loading = it.items.isEmpty(), error = if (it.items.isEmpty()) null else it.error) }
        viewModelScope.launch {
            try {
                val client = graph.hub.client(agentId)
                val messages = client.messages(id).data
                val title = runCatching { client.session(id).title }.getOrNull()
                // Swap the finished live turn for the saved one in the same frame.
                _ui.update { it.copy(items = Transcript.build(messages), title = title ?: it.title, loading = false, error = null) }
                loadedAt = System.currentTimeMillis()
                // A run that ended while nobody watched is now in the transcript.
                graph.hub.clearFinished(agentId, id)
            } catch (e: Exception) {
                _ui.update { it.copy(loading = false, error = describe(e)) }
            } finally {
                reloading = false
            }
        }
    }

    /** Sends a new message, or adds to the run that is still working. */
    fun draftShown() { _draftText.value = null }

    /** Adds picked photos, up to Hermes's ten per message; each is shrunk and stripped first. */
    fun addPhotos(uris: List<Uri>) = attachments.add(uris)

    fun removePhoto(photo: Photo) = attachments.remove(photo)

    /**
     * Sends what is in the message box. While the agent works, text is added
     * to the running task (steer); photos wait for the next message.
     */
    fun send(text: String) {
        val trimmed = text.trim()
        val running = live.value?.takeIf { it.isActive && it.runId != null }
        if (trimmed.isEmpty() && (running != null || attachments.photos.value.isEmpty())) return
        val photos = if (running != null) emptyList() else attachments.takeAll()
        viewModelScope.launch {
            try {
                if (running != null) {
                    graph.hub.steer(agentId, sessionId.value ?: return@launch, trimmed)
                } else {
                    _ui.update { it.copy(sending = trimmed, sendingPhotos = photos.map { p -> p.path }, error = null) }
                    // The id is set before the run starts: a fast run's finish must find it (decision 35).
                    graph.hub.send(agentId, sessionId.value, trimmed, newSessionModel = _ui.value.model, photos = photos) { id ->
                        sessionId.value = id
                    }
                }
            } catch (e: Exception) {
                // Not sent: the photos go back into the box to try again.
                attachments.restore(photos)
                _ui.update { it.copy(error = describe(e)) }
            } finally {
                _ui.update { it.copy(sending = null, sendingPhotos = emptyList()) }
            }
        }
    }

    fun loadModels(refresh: Boolean = false) {
        if (_models.value.loading || (!refresh && _models.value.options != null)) return
        _models.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val options = graph.hub.client(agentId).modelOptions()
                _models.value = ModelsUi(options)
            } catch (e: Exception) {
                _models.update { it.copy(loading = false, error = describe(e)) }
            }
        }
    }

    /** Picks the model for this session's next messages; null goes back to the agent's default. */
    fun pickModel(model: RunModel?) {
        _ui.update { it.copy(model = model) }
        val id = sessionId.value ?: return // a new session takes it when it is created
        viewModelScope.launch {
            runCatching { graph.hub.setModel(agentId, id, model, serverDefault = _models.value.default) }
                .onFailure { e -> _ui.update { it.copy(error = describe(e)) } }
        }
    }

    fun stop() {
        val id = sessionId.value ?: return
        viewModelScope.launch {
            runCatching { graph.hub.stop(agentId, id) }.onFailure { e -> _ui.update { it.copy(error = describe(e)) } }
        }
    }

    fun answer(choice: ApprovalChoice) {
        val id = sessionId.value ?: return
        viewModelScope.launch {
            runCatching { graph.hub.approve(agentId, id, choice) }.onFailure { e -> _ui.update { it.copy(error = describe(e)) } }
        }
    }
}
