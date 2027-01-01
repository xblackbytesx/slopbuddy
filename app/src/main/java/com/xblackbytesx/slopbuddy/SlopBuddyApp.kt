// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy

import android.app.Activity
import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import com.xblackbytesx.slopbuddy.agents.AgentHub
import com.xblackbytesx.slopbuddy.backup.AutoBackup
import com.xblackbytesx.slopbuddy.backup.Backups
import com.xblackbytesx.slopbuddy.backup.SafFolder
import com.xblackbytesx.slopbuddy.chats.ChatHub
import com.xblackbytesx.slopbuddy.data.AgentStore
import com.xblackbytesx.slopbuddy.data.Prefs
import com.xblackbytesx.slopbuddy.data.ServerStore
import com.xblackbytesx.slopbuddy.data.SignIn
import com.xblackbytesx.slopbuddy.data.chat.ChatDb
import com.xblackbytesx.slopbuddy.data.chat.ChatStore
import com.xblackbytesx.slopbuddy.notify.Notifier
import com.xblackbytesx.slopbuddy.notify.NotifyWatcher
import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.security.SecretBox
import com.xblackbytesx.slopbuddy.security.SecretCodec
import com.xblackbytesx.slopbuddy.security.confirmIdentity
import com.xblackbytesx.slopbuddy.share.DraftStore
import com.xblackbytesx.slopbuddy.share.PhotoPrep
import com.xblackbytesx.slopbuddy.protocol.agent.AgentClient
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class SlopBuddyApp : Application() {
    val graph: AppGraph by lazy { AppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        graph.notifier.createChannels()
        graph.hub.restore()
        graph.scope.launch(Dispatchers.IO) {
            graph.drafts.prune()
            // Housekeeping only; whatever it couldn't clear waits for the next start.
            try { graph.chats.sweep() } catch (e: SQLiteException) { return@launch }
        }
        graph.scope.launch { graph.servers.load() }
        graph.scope.launch { graph.autoBackup.load() }
        graph.watchNetwork()
        graph.watcher.start()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var started = 0
            private var awaySince = 0L
            override fun onActivityStarted(activity: Activity) {
                if (started++ == 0) {
                    graph.foreground.value = true
                    graph.watcher.onForeground()
                    // After a minute away, idle connections may have died while the phone slept (decision 31).
                    if (awaySince > 0 && SystemClock.elapsedRealtime() - awaySince > 60_000) graph.dropIdleConnections()
                }
            }
            override fun onActivityStopped(activity: Activity) {
                if (--started == 0) {
                    graph.foreground.value = false
                    awaySince = SystemClock.elapsedRealtime()
                    // Leaving the app, still unlocked: the moment for a daily automatic backup (decision 39).
                    graph.scope.launch { graph.autoBackup.runIfDue() }
                }
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }
}

/**
 * Everything long-lived, built once (decision 6). Small enough that a DI
 * framework would only add build time.
 */
class AppGraph(
    private val context: Context,
    private val secrets: SecretCodec = SecretBox(),
    openChatDb: (Context) -> ChatDb = ChatDb::open,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val prefs = Prefs(context)
    val http = Wire.baseClient()
    private val network = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    val agents = AgentStore(context.noBackupFilesDir) { plain, aad -> secrets.seal(plain.encodeToByteArray(), aad) }

    val hub = AgentHub(
        store = agents,
        http = http,
        openKey = { sealed, aad -> secrets.open(sealed, aad).decodeToString() },
        scope = scope,
        dir = context.noBackupFilesDir,
        networkAvailable = network,
    )

    /** Chat servers (decision 20); keys sealed like agent keys, bound to the server id. */
    val servers = ServerStore(context.noBackupFilesDir) { plain, aad -> secrets.seal(plain.encodeToByteArray(), aad) }

    /** Chat history on this phone (decision 21). Opened on first use, off the main thread. */
    internal val chatDb: ChatDb by lazy { openChatDb(context) }
    val chats: ChatStore by lazy { ChatStore(chatDb, File(context.noBackupFilesDir, "chat-photos")) }

    val chatHub: ChatHub by lazy {
        ChatHub(
            store = chats,
            servers = servers,
            http = http,
            openKey = { sealed, aad -> secrets.open(sealed, aad).decodeToString() },
            scope = scope,
        )
    }

    /** Shares waiting to be sent somewhere, and every prepared photo (decisions 36, 37). */
    val drafts = DraftStore.forApp(context.cacheDir, scope, context.contentResolver)

    /** Prepares photos picked in a message box (decision 37), next to the shared ones. */
    fun photoPrep() = PhotoPrep(context.contentResolver, drafts.photoDir)

    val resolver: ContentResolver get() = context.contentResolver

    /** The EFF large wordlist, for suggested backup passphrases (decision 39). */
    fun wordlist(): List<String> =
        context.resources.openRawResource(R.raw.eff_large_wordlist).bufferedReader().readLines().filter { it.isNotBlank() }

    /** Encrypted backups (decision 39). */
    val backups: Backups by lazy {
        Backups(
            agents = agents,
            servers = servers,
            sessionModels = hub.sessionModels,
            prefs = prefs,
            chats = { chats },
            openKey = { sealed, aad -> secrets.open(sealed, aad).decodeToString() },
            staging = context.cacheDir,
            appVersion = BuildConfig.VERSION_NAME,
        )
    }

    /** Daily backups to a folder you picked (decision 39). */
    val autoBackup: AutoBackup by lazy {
        AutoBackup(
            dir = context.noBackupFilesDir,
            secrets = secrets,
            backups = backups,
            folderFor = { SafFolder(context.contentResolver, it) },
            describeFolder = ::folderName,
            release = { uri ->
                try {
                    context.contentResolver.releasePersistableUriPermission(uri, AutoBackup.TREE_FLAGS)
                } catch (e: SecurityException) {
                    // Already taken back in Android's settings.
                }
            },
        )
    }

    /** "Sync/SlopBuddy" for a folder on the phone's storage, else the folder's own name. */
    private fun folderName(tree: Uri): String? = runCatching {
        val id = DocumentsContract.getTreeDocumentId(tree)
        id.substringAfter(':', id).ifEmpty { null }
    }.getOrNull()

    /** Asks for your fingerprint or screen lock before keys leave in a backup; tests replace it. */
    var confirmIdentity: suspend (Activity, String, String) -> Boolean = ::confirmIdentity

    /**
     * Erases an agent's key and everything this phone keeps about it, even
     * if you leave the screen. False: the phone couldn't, and it is still there.
     */
    suspend fun removeAgent(agentId: String): Boolean {
        val signedIn = signedInClient(agentId)
        val removed = erased {
            // Out of the store first: from then on nothing can open its key again.
            agents.remove(agentId)
            hub.forget(agentId)
            hub.sessionModels.forgetAgent(agentId)
        }
        if (removed) signOut(signedIn)
        return removed
    }

    /** Connects an agent another way, or again, and ends the sign-in it had (decision 43). */
    suspend fun reconnectAgent(agentId: String, key: String, signIn: SignIn?) {
        val before = signedInClient(agentId)
        agents.reconnect(agentId, key, signIn)
        signOut(before)
    }

    /** The client of an agent that is signed in, while its session can still be opened. */
    private suspend fun signedInClient(agentId: String): AgentClient? {
        if (agents.find(agentId)?.signIn == null) return null
        return try {
            hub.client(agentId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null // A locked phone, or nothing saved: the server lets the session run out by itself.
        }
    }

    /** Best effort, and nobody waits for it: a session that isn't ended runs out by itself. */
    private fun signOut(client: AgentClient?) {
        if (client == null) return
        scope.launch { withTimeoutOrNull(15_000) { runCatching { client.signOut() } } }
    }

    /** Erases a chat server's key; its chats stay (decision 20). */
    suspend fun removeServer(serverId: String): Boolean = erased {
        servers.remove(serverId)
        chatHub.forgetServer(serverId)
    }

    private suspend fun erased(block: suspend () -> Unit): Boolean = scope.async {
        try {
            block()
            true
        } catch (e: IOException) {
            false
        }
    }.await()

    /** Whether any SlopBuddy screen is visible; nothing is notified while it is (decision 28). */
    val foreground = MutableStateFlow(false)

    val notifier = Notifier(context)

    val watcher by lazy {
        NotifyWatcher(
            context = context,
            agentHub = hub,
            chatHub = { chatHub },
            agents = agents,
            chats = { chats },
            notifier = notifier,
            foreground = foreground,
            scope = scope,
        )
    }

    /**
     * Closes pooled connections that carry no request. A connection left
     * from before the phone slept or changed network can be dead without
     * knowing it; the next request would wait for its timeout on it and
     * leave a screen blank. Live streams are not idle and are untouched.
     */
    fun dropIdleConnections() {
        scope.launch(Dispatchers.IO) { http.connectionPool.evictAll() }
    }

    fun watchNetwork() {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                dropIdleConnections()
                this@AppGraph.network.tryEmit(Unit)
            }
        })
    }
}

val Context.graph: AppGraph get() = (applicationContext as SlopBuddyApp).graph
