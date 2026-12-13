// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy

import java.io.File
import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.navigation3.runtime.NavKey
import com.xblackbytesx.slopbuddy.notify.Notifier
import com.xblackbytesx.slopbuddy.notify.NotifyWatcher
import kotlinx.coroutines.flow.MutableStateFlow
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.xblackbytesx.slopbuddy.agents.AgentHub
import com.xblackbytesx.slopbuddy.chats.ChatHub
import com.xblackbytesx.slopbuddy.data.ServerStore
import com.xblackbytesx.slopbuddy.data.chat.ChatDb
import com.xblackbytesx.slopbuddy.data.chat.ChatStore
import com.xblackbytesx.slopbuddy.data.AgentStore
import com.xblackbytesx.slopbuddy.data.Prefs
import com.xblackbytesx.slopbuddy.protocol.Wire
import com.xblackbytesx.slopbuddy.security.SecretBox
import com.xblackbytesx.slopbuddy.security.SecretCodec
import com.xblackbytesx.slopbuddy.share.DraftStore
import com.xblackbytesx.slopbuddy.backup.AutoBackup
import com.xblackbytesx.slopbuddy.backup.Backups
import com.xblackbytesx.slopbuddy.backup.SafFolder
import com.xblackbytesx.slopbuddy.security.confirmIdentity
import android.net.Uri
import android.content.ContentResolver
import android.provider.DocumentsContract
import com.xblackbytesx.slopbuddy.share.PhotoPrep
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

class SlopBuddyApp : Application() {
    val graph: AppGraph by lazy { AppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        graph.notifier.createChannels()
        graph.hub.restore()
        graph.scope.launch(Dispatchers.IO) {
            graph.drafts.prune()
            runCatching { graph.chats.sweep() }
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
                    if (awaySince > 0 && System.currentTimeMillis() - awaySince > 60_000) graph.dropIdleConnections()
                }
            }
            override fun onActivityStopped(activity: Activity) {
                if (--started == 0) {
                    graph.foreground.value = false
                    awaySince = System.currentTimeMillis()
                    // Leaving the app, still unlocked: the moment for a daily automatic backup (decision 39).
                    graph.scope.launch { runCatching { graph.autoBackup.runIfDue() } }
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
    val networkAvailable: SharedFlow<Unit> get() = network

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
            forgetAgent = hub::forget,
            forgetServer = { chatHub.forgetServer(it) },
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
            release = { uri -> runCatching { context.contentResolver.releasePersistableUriPermission(uri, AutoBackup.TREE_FLAGS) } },
        )
    }

    /** "Sync/SlopBuddy" for a folder on the phone's storage, else the folder's own name. */
    private fun folderName(tree: Uri): String? = runCatching {
        val id = DocumentsContract.getTreeDocumentId(tree)
        id.substringAfter(':', id).ifEmpty { null }
    }.getOrNull()

    /** Asks for your fingerprint or screen lock before keys leave in a backup; tests replace it. */
    var confirmIdentity: suspend (Activity, String, String) -> Boolean = ::confirmIdentity

    /** Whether any SlopBuddy screen is visible; nothing is notified while it is (decision 28). */
    val foreground = MutableStateFlow(false)

    /** Screens to open, from a notification tap. */
    val opens = MutableSharedFlow<List<NavKey>>(extraBufferCapacity = 1)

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
