// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import com.xblackbytesx.slopbuddy.notify.ApprovalReceiver
import com.xblackbytesx.slopbuddy.notify.Notifier
import com.xblackbytesx.slopbuddy.notify.WorkService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Starts the real Application, as a phone does. The screenshot tests use a
 * plain Application, which is how a missing ACCESS_NETWORK_STATE crashed
 * every launch on a phone while all tests passed. Robolectric does not
 * enforce permissions, so the merged manifest is checked directly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = SlopBuddyApp::class)
class StartupTest {

    @Test fun `the real application starts and builds its graph`() {
        val app = RuntimeEnvironment.getApplication() as SlopBuddyApp
        assertNotNull(app.graph.hub)
    }

    @Test fun `the manifest asks for every permission startup needs`() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val requested = info.requestedPermissions.orEmpty().toSet()
        for (needed in listOf(Manifest.permission.INTERNET, Manifest.permission.ACCESS_NETWORK_STATE)) {
            assertTrue("$needed missing from the manifest", needed in requested)
        }
    }

    /** Without it the prompt before a backup with keys fails on a phone; tests fake the prompt (39). */
    @Test fun `the backup identity check may show Android's prompt`() {
        val app = RuntimeEnvironment.getApplication()
        val requested = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
            .requestedPermissions.orEmpty().toSet()
        assertTrue("USE_BIOMETRIC missing from the manifest", Manifest.permission.USE_BIOMETRIC in requested)
    }

    @Test fun `notifications and the work service are declared as decision 28 says`() {
        val app = RuntimeEnvironment.getApplication()
        val pm = app.packageManager
        val requested = pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toSet()
        for (needed in listOf(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.FOREGROUND_SERVICE,
            Manifest.permission.FOREGROUND_SERVICE_SPECIAL_USE,
        )) {
            assertTrue("$needed missing from the manifest", needed in requested)
        }
        val service = pm.getServiceInfo(ComponentName(app, WorkService::class.java), 0)
        assertFalse("the work service must not be exported", service.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, service.foregroundServiceType)
        val receiver = pm.getReceiverInfo(ComponentName(app, ApprovalReceiver::class.java), 0)
        assertFalse("approvals must only come from our own notifications", receiver.exported)
    }

    @Test fun `startup creates the notification channels`() {
        val app = RuntimeEnvironment.getApplication()
        val manager = app.getSystemService(NotificationManager::class.java)
        val ids = manager.notificationChannels.map { it.id }.toSet()
        assertEquals(setOf(Notifier.CH_NEEDS_YOU, Notifier.CH_FINISHED, Notifier.CH_ANSWERS, Notifier.CH_WORKING), ids)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(Notifier.CH_NEEDS_YOU).importance)
    }
}
