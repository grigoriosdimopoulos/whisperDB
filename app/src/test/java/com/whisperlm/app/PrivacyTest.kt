package com.whisperlm.app

import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The promise of the app is that nothing leaves the phone. Libraries must not break it with a permission of their own. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = android.app.Application::class)
class PrivacyTest {
    private val info = ApplicationProvider.getApplicationContext<android.app.Application>().let {
        it.packageManager.getPackageInfo(it.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS)
    }

    @Test fun hasNoWayToTheInternet() = assertEquals(emptyList<String>(), info.requestedPermissions.orEmpty().filter { "INTERNET" in it || "NETWORK" in it || "WIFI" in it })

    @Test fun reportsToNobody() = assertEquals(emptyList<String>(), info.providers.orEmpty().map { it.name }.filter { "elemetry" in it || "nalytics" in it })
}
