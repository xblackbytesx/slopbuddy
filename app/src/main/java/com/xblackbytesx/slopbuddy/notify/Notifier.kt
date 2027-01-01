// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import com.xblackbytesx.slopbuddy.MainActivity
import com.xblackbytesx.slopbuddy.R
import com.xblackbytesx.slopbuddy.agents.LiveRun
import com.xblackbytesx.slopbuddy.agents.Phase
import com.xblackbytesx.slopbuddy.agents.TurnPart
import com.xblackbytesx.slopbuddy.chats.Reply
import com.xblackbytesx.slopbuddy.chats.ReplyPhase
import com.xblackbytesx.slopbuddy.protocol.agent.ApprovalChoice

/**
 * Builds and posts SlopBuddy's notifications (decisions 28, 29). Every
 * one is private on the lock screen: its public version names no agent,
 * chat or content. An approval never shows its command in a notification.
 */
class Notifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    fun createChannels() {
        manager.createNotificationChannels(
            listOf(
                NotificationChannel(CH_NEEDS_YOU, "An agent needs you", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "An agent asks before it does something. You can answer from the notification after unlocking."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
                NotificationChannel(CH_FINISHED, "Agent finished", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "An agent finished, failed or was stopped while you were away."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
                NotificationChannel(CH_ANSWERS, "Chat answers", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "A chat answer finished while you were away."
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
                NotificationChannel(CH_WORKING, "Work in progress", NotificationManager.IMPORTANCE_MIN).apply {
                    description = "Shown while SlopBuddy follows work for you; it keeps the connection open and goes away by itself."
                    setShowBadge(false)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
            ),
        )
    }

    fun needsYou(run: LiveRun, agentName: String) {
        val approval = run.turn.approval ?: return
        val id = idFor("needs", NotifyRules.runKey(run.agentId, run.sessionId))
        val builder = base(CH_NEEDS_YOU, openSession(run.agentId, run.sessionId, id))
            .setContentTitle("$agentName needs you")
            .setContentText(approval.description?.takeIf { it.isNotBlank() } ?: "It wants to do something that needs your yes.")
            .setCategory(Notification.CATEGORY_REMINDER)
            .setPublicVersion(public("An agent needs you"))
        val requestId = approval.requestId
        // Answers here only with a request id, so a stale notification can't answer a newer question.
        // And only when a yes is for this one action: a wider one is given in the app, where it says so (decision 43).
        if (requestId != null && ApprovalChoice.TASK !in approval.choices) {
            if (ApprovalChoice.ONCE in approval.choices) builder.addAction(answer(run, requestId, ApprovalChoice.ONCE, "Allow once", id))
            if (ApprovalChoice.DENY in approval.choices) builder.addAction(answer(run, requestId, ApprovalChoice.DENY, "Don't allow", id))
        }
        manager.notify(id, builder.build())
    }

    fun clearNeedsYou(runKey: String) = manager.cancel(idFor("needs", runKey))

    /** After a failed answer from the notification: say so and offer the app. */
    fun answerFailed(agentId: String, sessionId: String, agentName: String) {
        val id = idFor("needs", NotifyRules.runKey(agentId, sessionId))
        manager.notify(
            id,
            base(CH_NEEDS_YOU, openSession(agentId, sessionId, id))
                .setContentTitle("$agentName still needs you")
                .setContentText("Your answer didn't get through. Open SlopBuddy to try again.")
                .setPublicVersion(public("An agent needs you"))
                .build(),
        )
    }

    fun finished(run: LiveRun, agentName: String) {
        val id = idFor("done", NotifyRules.runKey(run.agentId, run.sessionId))
        val title = when (run.turn.phase) {
            Phase.FAILED -> "$agentName couldn't finish"
            Phase.STOPPED -> "$agentName stopped"
            else -> "$agentName finished"
        }
        // The reply itself, as messaging apps show a message (decision 32); else what you asked.
        val reply = run.turn.parts.filterIsInstance<TurnPart.Prose>().lastOrNull()?.text?.takeIf { it.isNotBlank() }
        val body = when {
            run.turn.phase == Phase.FAILED -> run.turn.error ?: "It ran into a problem."
            reply != null -> plainPreview(reply)
            else -> firstLine(run.turn.yourText).ifBlank { if (run.turn.yourPhotos.isNotEmpty()) "Your photo" else "" }
        }
        manager.notify(
            id,
            base(CH_FINISHED, openSession(run.agentId, run.sessionId, id))
                .setContentTitle(title)
                .setContentText(firstLine(body))
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setPublicVersion(public("An agent finished"))
                .build(),
        )
    }

    fun answered(chatId: String, reply: Reply, chatTitle: String) {
        val id = idFor("chat", chatId)
        val failed = reply.phase == ReplyPhase.FAILED
        val body = if (failed) reply.error ?: "The answer failed." else plainPreview(reply.text)
        manager.notify(
            id,
            base(CH_ANSWERS, openChat(chatId, id))
                .setContentTitle(chatTitle)
                .setContentText(firstLine(body))
                .setStyle(Notification.BigTextStyle().bigText(body))
                .setPublicVersion(public("A chat answer is ready"))
                .build(),
        )
    }

    /** The ongoing notification of the work service. */
    fun working(busy: Busy, agentNames: List<String>): Notification {
        val title = when {
            agentNames.size == 1 && busy.chats == 0 -> "${agentNames.single()} is working"
            agentNames.isEmpty() && busy.chats == 1 -> "Writing an answer"
            agentNames.isEmpty() -> "Writing ${busy.chats} answers"
            else -> "${agentNames.size + busy.chats} things in progress"
        }
        return base(CH_WORKING, openApp())
            .setContentTitle(title)
            .setOngoing(true)
            .setAutoCancel(false)
            .setPublicVersion(public("SlopBuddy is working"))
            .build()
    }

    private fun base(channel: String, tap: PendingIntent) = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notify)
        .setContentIntent(tap)
        .setAutoCancel(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE)

    private fun public(text: String) = Notification.Builder(context, CH_WORKING)
        .setSmallIcon(R.drawable.ic_notify)
        .setContentTitle(text)
        .build()

    private fun answer(run: LiveRun, requestId: String, choice: ApprovalChoice, label: String, notificationId: Int): Notification.Action {
        val intent = Intent(context, ApprovalReceiver::class.java)
            .putExtra(ApprovalReceiver.AGENT, run.agentId)
            .putExtra(ApprovalReceiver.SESSION, run.sessionId)
            .putExtra(ApprovalReceiver.REQUEST, requestId)
            .putExtra(ApprovalReceiver.CHOICE, choice.name)
        val pending = PendingIntent.getBroadcast(
            context,
            notificationId * 8 + choice.ordinal,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_notify), label, pending)
            // Answering needs the phone unlocked (decision 29).
            .setAuthenticationRequired(true)
            .build()
    }

    private fun openSession(agentId: String, sessionId: String, requestCode: Int) =
        activity(requestCode, Intent(context, MainActivity::class.java).putExtra(OPEN_AGENT, agentId).putExtra(OPEN_SESSION, sessionId))

    private fun openChat(chatId: String, requestCode: Int) =
        activity(requestCode, Intent(context, MainActivity::class.java).putExtra(OPEN_CHAT, chatId))

    private fun openApp() = activity(0, Intent(context, MainActivity::class.java))

    private fun activity(requestCode: Int, intent: Intent): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        intent.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CH_NEEDS_YOU = "needs-you"
        const val CH_FINISHED = "finished"
        const val CH_ANSWERS = "answers"
        const val CH_WORKING = "working"
        const val WORKING_ID = 1

        const val OPEN_AGENT = "open.agent"
        const val OPEN_SESSION = "open.session"
        const val OPEN_CHAT = "open.chat"

        /** Stable ids per kind and subject; never 0 or [WORKING_ID]. */
        fun idFor(kind: String, subject: String): Int = ("$kind:$subject".hashCode() and 0x0FFFFFFF) or 0x10000000

        /**
         * Markdown made readable as plain notification text: no emphasis
         * marks, headings or code fences, bullets as "•", at most ~1000
         * characters (Android folds the rest anyway).
         */
        fun plainPreview(markdown: String): String {
            // Only the start is shown, so only the start is worked through.
            val lines = markdown.take(4_000).lineSequence()
                .filterNot { it.trimStart().startsWith("```") }
                .map { line -> line.trimEnd().replace(HEADING, "").replace(BULLET, "$1• ").replace(MARKS, "").replace(LINK, "$1") }
            val text = lines.joinToString("\n").replace(BLANK_LINES, "\n\n").trim()
            return if (text.length <= 1000) text else text.take(999).trimEnd() + "…"
        }

        private val HEADING = Regex("^\\s{0,3}#{1,6}\\s+")
        private val BULLET = Regex("^(\\s*)[-*+]\\s+")
        private val MARKS = Regex("\\*\\*|__|`")
        private val LINK = Regex("\\[([^\\]]+)]\\([^)]*\\)")
        private val BLANK_LINES = Regex("\n{3,}")

        private fun firstLine(text: String): String =
            text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }?.take(120).orEmpty()
    }
}
