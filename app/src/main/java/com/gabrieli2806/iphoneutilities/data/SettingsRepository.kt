package com.gabrieli2806.iphoneutilities.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

private val Context.store: DataStore<Preferences> by preferencesDataStore(name = "settings")

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** An iPhone this phone has a pairing file of. Its own facts are empty until it answers the first time. */
data class SavedPhone(val udid: String, val name: String = "", val model: String = "", val ios: String = "", val custom: String = "") {
    val title get() = custom.ifEmpty { name.ifEmpty { "iPhone" } }
}

data class AppSettings(val theme: ThemeMode = ThemeMode.SYSTEM, val dynamicColor: Boolean = true)

class SettingsRepository(context: Context) {
    private val store = context.applicationContext.store

    private object Keys {
        val THEME = stringPreferencesKey("theme_mode")
        val DYNAMIC = booleanPreferencesKey("dynamic_color")
        val PHONES = stringPreferencesKey("phones")
        val HOSTS = stringSetPreferencesKey("last_hosts")
    }

    private val data = store.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }

    val settings: Flow<AppSettings> = data.map { p ->
        AppSettings(ThemeMode.entries.firstOrNull { it.name == p[Keys.THEME] } ?: ThemeMode.SYSTEM, p[Keys.DYNAMIC] ?: true)
    }.distinctUntilChanged()

    val phones: Flow<List<SavedPhone>> = data.map { read(it[Keys.PHONES]) }.distinctUntilChanged()

    /** Where an iPhone last answered: the network does not always announce it at once. */
    val hosts: Flow<Set<String>> = data.map { it[Keys.HOSTS].orEmpty() }.distinctUntilChanged()

    suspend fun setTheme(v: ThemeMode) { store.edit { it[Keys.THEME] = v.name } }
    suspend fun setDynamicColor(v: Boolean) { store.edit { it[Keys.DYNAMIC] = v } }
    suspend fun setHosts(v: Set<String>) { store.edit { it[Keys.HOSTS] = v } }

    /** Remembers what an iPhone says of itself, and keeps the name the person gave it. */
    suspend fun remember(phone: SavedPhone) {
        store.edit { p ->
            val known = read(p[Keys.PHONES])
            val custom = known.firstOrNull { it.udid == phone.udid }?.custom.orEmpty()
            p[Keys.PHONES] = write(known.filter { it.udid != phone.udid } + phone.copy(custom = custom))
        }
    }

    suspend fun rename(udid: String, custom: String) {
        store.edit { p -> p[Keys.PHONES] = write(read(p[Keys.PHONES]).map { if (it.udid == udid) it.copy(custom = custom.trim()) else it }) }
    }

    suspend fun forget(udid: String) { store.edit { p -> p[Keys.PHONES] = write(read(p[Keys.PHONES]).filter { it.udid != udid }) } }

    private fun read(json: String?): List<SavedPhone> = try {
        val a = JSONArray(json ?: "[]")
        List(a.length()) { i -> a.getJSONObject(i).run { SavedPhone(getString("udid"), optString("name"), optString("model"), optString("ios"), optString("custom")) } }
    } catch (_: JSONException) {
        emptyList()
    }

    private fun write(phones: List<SavedPhone>) = JSONArray(
        phones.map { JSONObject(mapOf("udid" to it.udid, "name" to it.name, "model" to it.model, "ios" to it.ios, "custom" to it.custom)) },
    ).toString()
}
