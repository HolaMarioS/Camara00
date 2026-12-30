package com.mym.control

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class LicenseTest {
    @Test
    fun offlineAdminLicenseIsHashedAndRequiredOnce() {
        val app = RuntimeEnvironment.getApplication()
        assertFalse(LicenseManager.isActivated(app))
        assertFalse(LicenseManager.activate(app, "Mario_Ingeniero", "wrong"))
        assertFalse(LicenseManager.isActivated(app))
        assertTrue(LicenseManager.activate(app, "Mario_Ingeniero", "StarmariO88.@"))
        assertTrue(LicenseManager.isActivated(app))
        val prefs = app.getSharedPreferences("mym_license_v1", 0)
        val all = prefs.all.values.joinToString("|")
        assertTrue(prefs.getBoolean("active", false))
        assertFalse("Plain password must not be stored", all.contains("StarmariO88"))
        assertFalse("Plain user must not be stored", all.contains("Mario_Ingeniero"))
    }
}
