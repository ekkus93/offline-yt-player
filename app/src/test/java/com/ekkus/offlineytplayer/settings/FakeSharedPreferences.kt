package com.ekkus.offlineytplayer.settings

import android.content.SharedPreferences

/**
 * Small in-memory [SharedPreferences] for JVM tests. It mirrors the platform contract the settings
 * store relies on: staged edits applied atomically on apply/commit, typed getters that fall back to
 * the default for absent keys and throw [ClassCastException] on a type mismatch, and change
 * callbacks fired once per key whose value actually changed (or was removed/cleared).
 */
class FakeSharedPreferences : SharedPreferences {
    private val data = mutableMapOf<String, Any>()
    private val listeners = linkedSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()

    var commitCount = 0
        private set
    var applyCount = 0
        private set
    val registeredListenerCount: Int get() = listeners.size

    /** Seeds a raw value without notifying listeners or going through an editor. */
    fun seed(key: String, value: Any) {
        data[key] = value
    }

    fun rawValue(key: String): Any? = data[key]

    override fun getAll(): MutableMap<String, *> = data.toMutableMap()

    override fun getString(key: String, defValue: String?): String? = typed(key, defValue)

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        typed<Set<String>?>(key, defValues)?.toMutableSet()

    override fun getInt(key: String, defValue: Int): Int = typed(key, defValue)

    override fun getLong(key: String, defValue: Long): Long = typed(key, defValue)

    override fun getFloat(key: String, defValue: Float): Float = typed(key, defValue)

    override fun getBoolean(key: String, defValue: Boolean): Boolean = typed(key, defValue)

    override fun contains(key: String): Boolean = data.containsKey(key)

    override fun edit(): SharedPreferences.Editor = FakeEditor()

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        listeners += listener
    }

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener,
    ) {
        listeners -= listener
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> typed(key: String, default: T): T {
        val stored = data[key] ?: return default
        return stored as T
    }

    private inner class FakeEditor : SharedPreferences.Editor {
        private val staged = linkedMapOf<String, Any?>()
        private var clearRequested = false

        override fun putString(key: String, value: String?) = stage(key, value)
        override fun putStringSet(key: String, values: MutableSet<String>?) = stage(key, values?.toSet())
        override fun putInt(key: String, value: Int) = stage(key, value)
        override fun putLong(key: String, value: Long) = stage(key, value)
        override fun putFloat(key: String, value: Float) = stage(key, value)
        override fun putBoolean(key: String, value: Boolean) = stage(key, value)

        override fun remove(key: String): SharedPreferences.Editor = stage(key, null)

        override fun clear(): SharedPreferences.Editor {
            clearRequested = true
            return this
        }

        override fun commit(): Boolean {
            commitCount++
            flush()
            return true
        }

        override fun apply() {
            applyCount++
            flush()
        }

        private fun stage(key: String, value: Any?): SharedPreferences.Editor {
            staged[key] = value
            return this
        }

        private fun flush() {
            val changed = linkedSetOf<String>()
            if (clearRequested) {
                changed += data.keys
                data.clear()
            }
            for ((key, value) in staged) {
                if (value == null) {
                    if (data.remove(key) != null) changed += key
                } else if (data[key] != value) {
                    data[key] = value
                    changed += key
                }
            }
            staged.clear()
            clearRequested = false
            for (key in changed) {
                listeners.toList().forEach { it.onSharedPreferenceChanged(this@FakeSharedPreferences, key) }
            }
        }
    }
}
