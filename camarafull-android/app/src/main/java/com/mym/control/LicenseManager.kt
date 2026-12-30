package com.mym.control

import android.content.Context
import java.security.MessageDigest

/** Offline single-admin license shown once after installation. Only a salted hash is stored. */
object LicenseManager {
    private const val PREFS = "mym_license_v1"
    private const val KEY_HASH = "admin_hash"
    private const val KEY_ACTIVE = "active"
    private const val SALT = "CamaraFull-MyM-License-2026"
    private const val ADMIN_USER = "Mario_Ingeniero"
    private const val ADMIN_PASS = "StarmariO88.@"

    private fun sha256Hex(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest(text.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun expectedHash(user: String, pass: String): String =
        sha256Hex("$SALT|${user.trim()}|$pass")

    fun isActivated(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return false
        val stored = prefs.getString(KEY_HASH, "") ?: return false
        if (stored.length != 64) return false
        return constantTimeEquals(stored, expectedHash(ADMIN_USER, ADMIN_PASS))
    }

    fun activate(context: Context, user: String, pass: String): Boolean {
        if (!constantTimeEquals(user.trim(), ADMIN_USER) || !constantTimeEquals(pass, ADMIN_PASS)) return false
        val hash = expectedHash(user, pass)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ACTIVE, true)
            .putString(KEY_HASH, hash)
            .commit()
        return true
    }

    fun licenseLabel(): String = "MyM · Administrador"

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val x = a.toByteArray(Charsets.UTF_8)
        val y = b.toByteArray(Charsets.UTF_8)
        var diff = x.size xor y.size
        val n = minOf(x.size, y.size)
        for (i in 0 until n) diff = diff or (x[i].toInt() xor y[i].toInt())
        return diff == 0
    }
}
