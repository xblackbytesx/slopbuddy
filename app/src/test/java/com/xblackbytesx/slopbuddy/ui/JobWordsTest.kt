// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.ui

import com.xblackbytesx.slopbuddy.protocol.agent.AgentJob
import com.xblackbytesx.slopbuddy.protocol.agent.ModelOptions
import com.xblackbytesx.slopbuddy.protocol.agent.ProviderModels
import com.xblackbytesx.slopbuddy.protocol.agent.RunModel
import com.xblackbytesx.slopbuddy.protocol.hermes.HermesJob
import com.xblackbytesx.slopbuddy.protocol.hermes.toAgent
import com.xblackbytesx.slopbuddy.ui.agents.JobsUi
import com.xblackbytesx.slopbuddy.ui.agents.PickRow
import com.xblackbytesx.slopbuddy.ui.agents.deliveryWords
import com.xblackbytesx.slopbuddy.ui.agents.jobScheduleWords
import com.xblackbytesx.slopbuddy.ui.agents.jobTitle
import com.xblackbytesx.slopbuddy.ui.agents.jobsSummary
import com.xblackbytesx.slopbuddy.ui.agents.nextRunWords
import com.xblackbytesx.slopbuddy.ui.agents.parseJobTime
import com.xblackbytesx.slopbuddy.ui.agents.pickRows
import com.xblackbytesx.slopbuddy.ui.agents.scheduleWords
import com.xblackbytesx.slopbuddy.ui.agents.shortModel
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JobWordsTest {
    private val en = Locale.UK

    @Test fun `a time in another zone says which, and built-in jobs are not counted as yours`() {
        val now = Instant.parse("2027-01-01T12:00:00Z")
        val amsterdam = java.time.ZoneId.of("Europe/Amsterdam")
        fun words(cron: String, zone: String?) = jobScheduleWords(AgentJob("a", schedule = cron, zone = zone), now, amsterdam, en)
        assertEquals("Every day at 08:00", words("0 8 * * *", "Europe/Amsterdam"))
        assertEquals("the same clock, by another name", "Every day at 08:00", words("0 8 * * *", "Europe/Berlin"))
        assertEquals("Every day at 08:00 (UTC)", words("0 8 * * *", "UTC"))
        assertEquals("Every day at 08:00 (New York time)", words("0 8 * * *", "America/New_York"))
        assertEquals("Every 2 hours", words("0 */2 * * *", "UTC"))
        assertEquals("Every day at 08:00", words("0 8 * * *", null))
        val mine = AgentJob("a")
        assertEquals("1 scheduled", jobsSummary(JobsUi(listOf(mine, AgentJob("b", builtIn = true)), loading = false), now))
        assertEquals("Results go to a session of their own.", deliveryWords(listOf("session")))
    }

    @Test fun `common cron patterns read as words`() {
        assertEquals("Every day at 08:00", scheduleWords("0 8 * * *", en))
        assertEquals("Weekdays at 07:30", scheduleWords("30 7 * * 1-5", en))
        assertEquals("Weekends at 10:00", scheduleWords("0 10 * * 0,6", en))
        assertEquals("Every Sunday at 09:15", scheduleWords("15 9 * * 0", en))
        assertEquals("Every Monday at 09:15", scheduleWords("15 9 * * 1", en))
        assertEquals("Every 30 minutes", scheduleWords("*/30 * * * *", en))
        assertEquals("Every 2 hours", scheduleWords("0 */2 * * *", en))
        assertEquals("Every hour at :05", scheduleWords("5 * * * *", en))
        assertEquals("Monthly on day 1 at 06:00", scheduleWords("0 6 1 * *", en))
    }

    @Test fun `other schedules show as Hermes wrote them`() {
        assertEquals("Every 7d", scheduleWords("every 7d", en))
        assertEquals("0 8 1-7 * 1", scheduleWords("0 8 1-7 * 1", en))
        assertEquals("No schedule", scheduleWords(null, en))
    }

    @Test fun `times parse with and without an offset`() {
        assertEquals(Instant.parse("2026-12-12T07:00:00Z"), parseJobTime("2026-12-12T08:00:00+01:00"))
        assertEquals(Instant.parse("2026-12-12T08:00:00Z"), parseJobTime("2026-12-12T08:00:00", ZoneOffset.UTC))
        assertNull(parseJobTime("soon"))
    }

    @Test fun `next run reads relative, then as a day`() {
        val now = Instant.parse("2026-12-11T10:00:00Z")
        assertEquals("in 25 min", nextRunWords(now.plusSeconds(25 * 60), now, ZoneOffset.UTC, en))
        assertEquals("in 6 h", nextRunWords(now.plusSeconds(6 * 3600 + 59), now, ZoneOffset.UTC, en))
        assertEquals("Mon 08:00", nextRunWords(Instant.parse("2026-12-14T08:00:00Z"), now, ZoneOffset.UTC, en))
        assertEquals("any moment", nextRunWords(now.minusSeconds(30), now, ZoneOffset.UTC, en))
    }

    @Test fun `status puts running and failure first`() {
        assertEquals(AgentJob.State.RUNNING, HermesJob("a", liveExecution = buildJsonObject { put("status", JsonPrimitive("running")) }).toAgent().state)
        assertEquals(AgentJob.State.FAILED, HermesJob("a", lastStatus = "error").toAgent().state)
        assertEquals(AgentJob.State.PAUSED, HermesJob("a", enabled = false, state = "paused").toAgent().state)
        assertEquals(AgentJob.State.DONE, HermesJob("a", state = "completed").toAgent().state)
        assertEquals(AgentJob.State.SCHEDULED, HermesJob("a", state = "scheduled", lastStatus = "ok").toAgent().state)
    }

    @Test fun `a job without a name takes its prompt's first line`() {
        assertEquals("Check the backups", jobTitle(HermesJob("a", name = " ", prompt = "\n  Check the backups\nthen report").toAgent()))
        assertEquals("Scheduled job", jobTitle(HermesJob("a").toAgent()))
    }

    @Test fun `delivery says plainly when results stay on the server`() {
        assertEquals("Results stay on the agent's server; SlopBuddy can't show them.", deliveryWords(listOf("local")))
        assertEquals("Results go to Telegram.", deliveryWords(listOf("telegram:42")))
        assertEquals("Results go to Telegram and the agent's server.", deliveryWords(listOf("telegram:42", "local")))
    }

    @Test fun `the agent page summary`() {
        val now = Instant.parse("2026-12-11T10:00:00Z")
        val jobs = listOf(
            HermesJob("a", nextRunAt = "2026-12-11T16:00:00+00:00").toAgent(),
            HermesJob("b", nextRunAt = "2026-12-11T12:30:00+00:00").toAgent(),
            HermesJob("c", enabled = false, state = "paused", nextRunAt = "2026-12-11T10:30:00+00:00").toAgent(),
        )
        assertEquals("2 of 3 active · next in 2 h", jobsSummary(JobsUi(jobs, loading = false), now))
        assertEquals("Nothing scheduled yet", jobsSummary(JobsUi(loading = false), now))
        assertNull(jobsSummary(JobsUi(loading = false, unavailable = true), now))
        assertNull(jobsSummary(JobsUi(), now))
    }

    @Test fun `model picker puts the current and your own providers before catalogs`() {
        val options = ModelOptions(
            providers = listOf(
                ProviderModels("nous", "Nous Portal", models = listOf("Hermes-5-405B", "Hermes-5-70B")),
                ProviderModels("openrouter", "OpenRouter", isUserDefined = true, models = listOf("anthropic/claude-sonnet-5.5")),
                ProviderModels("custom:converge", "Converge", isCurrent = true, isUserDefined = true, models = listOf("local/qwen3", "trip-planner")),
                ProviderModels("empty", "Empty", models = emptyList()),
            ),
        )
        fun m(model: String, provider: String) = PickRow.Model(RunModel(model, provider))
        assertEquals(
            listOf(PickRow.Provider("custom:converge", "Converge"), m("local/qwen3", "custom:converge"), m("trip-planner", "custom:converge"),
                PickRow.Provider("openrouter", "OpenRouter"), m("anthropic/claude-sonnet-5.5", "openrouter"),
                PickRow.Provider("nous", "Nous Portal"), m("Hermes-5-405B", "nous"), m("Hermes-5-70B", "nous")),
            pickRows(options, ""),
        )
        assertEquals(listOf(PickRow.Provider("openrouter", "OpenRouter"), m("anthropic/claude-sonnet-5.5", "openrouter")), pickRows(options, "SONNET"))
        assertEquals("qwen3", shortModel("local/qwen3"))
    }
}
