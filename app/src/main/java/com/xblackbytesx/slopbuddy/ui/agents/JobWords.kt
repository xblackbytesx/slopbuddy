// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui.agents

import com.xblackbytesx.slopbuddy.protocol.agent.AgentJob
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

/** How a scheduled job is doing, in one word (decision 34). */
val AgentJob.State.label: String
    get() = when (this) {
        AgentJob.State.RUNNING -> "Running"
        AgentJob.State.SCHEDULED -> "Scheduled"
        AgentJob.State.PAUSED -> "Paused"
        AgentJob.State.FAILED -> "Failed"
        AgentJob.State.DONE -> "Done"
    }

/**
 * [scheduleWords] of a job, with its time zone when a clock there shows
 * another time than the phone's: "Every day at 08:00 (UTC)".
 */
fun jobScheduleWords(job: AgentJob, now: Instant = Instant.now(), phone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val words = scheduleWords(job.schedule, locale)
    val zone = job.zone?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: return words
    val hasTime = " at " in words && !words.startsWith("Every hour")
    if (!hasTime || zone.rules.getOffset(now) == phone.rules.getOffset(now)) return words
    return words + if ('/' in zone.id) " (${zone.id.substringAfterLast('/').replace('_', ' ')} time)" else " (${zone.id})"
}

/** The job's name, or the first line of what it is asked to do. */
fun jobTitle(job: AgentJob): String =
    job.name?.takeIf { it.isNotBlank() }
        ?: job.prompt?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }?.take(80)
        ?: "Scheduled job"

/**
 * A schedule in words: common cron patterns become "Every day at 08:00",
 * "Weekdays at 07:30", "Every 30 minutes". Anything else is shown as Hermes
 * wrote it, with a capital first letter.
 */
fun scheduleWords(display: String?, locale: Locale = Locale.getDefault()): String {
    val raw = display?.trim().orEmpty()
    if (raw.isEmpty()) return "No schedule"
    val f = raw.split(Regex("\\s+"))
    if (f.size != 5 || f.any { !it.matches(Regex("[0-9*/,\\-]+")) }) return raw.replaceFirstChar { it.titlecase(locale) }
    val (min, hour, dom, mon, dow) = f
    fun at(): String? {
        val m = min.toIntOrNull() ?: return null
        val h = hour.toIntOrNull() ?: return null
        if (m !in 0..59 || h !in 0..23) return null
        return LocalTime.of(h, m).format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
    }
    val time = at()
    return when {
        min.startsWith("*/") && hour == "*" && dom == "*" && mon == "*" && dow == "*" ->
            min.removePrefix("*/").toIntOrNull()?.let { if (it == 1) "Every minute" else "Every $it minutes" } ?: raw
        min.toIntOrNull() != null && hour.startsWith("*/") && dom == "*" && mon == "*" && dow == "*" ->
            hour.removePrefix("*/").toIntOrNull()?.let { if (it == 1) "Every hour" else "Every $it hours" } ?: raw
        min.toIntOrNull() != null && hour == "*" && dom == "*" && mon == "*" && dow == "*" ->
            "Every hour at :" + min.padStart(2, '0')
        time != null && dom == "*" && mon == "*" && dow == "*" -> "Every day at $time"
        time != null && dom == "*" && mon == "*" && dow == "1-5" -> "Weekdays at $time"
        time != null && dom == "*" && mon == "*" && (dow == "0,6" || dow == "6,0") -> "Weekends at $time"
        time != null && dom == "*" && mon == "*" && dow.toIntOrNull() in 0..7 ->
            "Every " + DayOfWeek.of(((dow.toInt() + 6) % 7) + 1).getDisplayName(TextStyle.FULL, locale) + " at $time"
        time != null && dom.toIntOrNull() in 1..31 && mon == "*" && dow == "*" -> "Monthly on day $dom at $time"
        else -> raw
    }
}

/** Hermes writes Python isoformat times, with or without an offset. */
fun parseJobTime(iso: String?, zone: ZoneId = ZoneId.systemDefault()): Instant? {
    if (iso.isNullOrBlank()) return null
    return runCatching { OffsetDateTime.parse(iso).toInstant() }.getOrNull()
        ?: runCatching { LocalDateTime.parse(iso).atZone(zone).toInstant() }.getOrNull()
}

/** "in 25 min", "in 6 h", "Fri 08:00", "12 Dec": when the next run is. */
fun nextRunWords(at: Instant, now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
    val d = Duration.between(now, at)
    return when {
        d.isNegative || d.toMinutes() < 1 -> "any moment"
        d.toMinutes() < 60 -> "in ${d.toMinutes()} min"
        d.toHours() < 24 -> "in ${d.toHours()} h"
        d.toDays() < 7 -> at.atZone(zone).format(DateTimeFormatter.ofPattern("EEE ", locale)) +
            at.atZone(zone).toLocalTime().format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale))
        else -> at.atZone(zone).format(DateTimeFormatter.ofPattern("d MMM", locale))
    }
}

/**
 * Where the job's results go. "local" is said plainly: SlopBuddy can't
 * receive them (Hermes has no push to API clients, decision 32).
 */
fun deliveryWords(targets: List<String>): String {
    if (targets.isEmpty() || targets == listOf("local")) return "Results stay on the agent's server; SlopBuddy can't show them."
    val names = targets.map { t ->
        when (t) {
            "local" -> "the agent's server"
            "origin" -> "where the job was made"
            "session" -> "a session of their own"
            "notification" -> "the agent's own app"
            "email" -> "your email"
            else -> t.removePrefix("mcp__").substringBefore("__").substringBefore(':').replaceFirstChar { it.titlecase(Locale.ROOT) }
        }
    }.distinct()
    return "Results go to " + when (names.size) {
        1 -> names[0]
        else -> names.dropLast(1).joinToString(", ") + " and " + names.last()
    } + "."
}
