package com.oabsh.xrayclient

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists saved servers plus which one is selected.
 *
 * SharedPreferences holding a JSON array — deliberately boring. There is no database
 * here because there is no query to run; the list is a handful of entries read at
 * startup and rewritten on change.
 *
 * These profiles contain credentials (the UUID is the whole authentication), so the
 * file lives in the app's private storage and is never written anywhere shared.
 */
class ProfileStore(context: Context) {

    private val prefs = context.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_LIST = "list"
        private const val KEY_SELECTED = "selected"
    }

    /**
     * Returns an empty list on a fresh install — deliberately.
     *
     * There is no built-in server. Falling back to a default profile would mean shipping
     * someone's credentials inside the APK, which everyone who downloads it would then
     * share. The user starts with nothing and redeems a code.
     */
    fun load(): MutableList<Profile> {
        val raw = prefs.getString(KEY_LIST, null) ?: return mutableListOf()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<Profile>()
            for (i in 0 until arr.length()) out.add(fromJson(arr.getJSONObject(i)))
            out
        } catch (e: Exception) {
            mutableListOf()
        }
    }

    fun save(profiles: List<Profile>) {
        val arr = JSONArray()
        profiles.forEach { arr.put(toJson(it)) }
        prefs.edit().putString(KEY_LIST, arr.toString()).apply()
    }

    fun add(profile: Profile): List<Profile> {
        val list = load()
        // Same server + same user is the same profile; replace rather than duplicate.
        val existing = list.indexOfFirst {
            it.address == profile.address && it.port == profile.port && it.uuid == profile.uuid
        }
        if (existing >= 0) list[existing] = profile else list.add(profile)
        save(list)
        return list
    }

    fun remove(index: Int): List<Profile> {
        val list = load()
        if (index in list.indices) {
            list.removeAt(index)
            save(list)
            if (selectedIndex() >= list.size) select(0)
        }
        return load()
    }

    fun selectedIndex(): Int = prefs.getInt(KEY_SELECTED, 0)

    fun select(index: Int) = prefs.edit().putInt(KEY_SELECTED, index).apply()

    /** Null when nothing is saved yet, or the selection points past the end. */
    fun selected(): Profile? {
        val list = load()
        if (list.isEmpty()) return null
        return list.getOrNull(selectedIndex()) ?: list.first()
    }

    private fun toJson(p: Profile) = JSONObject().apply {
        put("name", p.name)
        put("address", p.address)
        put("port", p.port)
        put("uuid", p.uuid)
        put("publicKey", p.publicKey)
        put("shortId", p.shortId)
        put("serverName", p.serverName)
        put("fingerprint", p.fingerprint)
        put("spiderX", p.spiderX)
        put("mtu", p.mtu)
        put("dns", p.dns)
    }

    private fun fromJson(o: JSONObject): Profile {
        val d = Profile()
        return Profile(
            name = o.optString("name", d.name),
            address = o.optString("address", d.address),
            port = o.optInt("port", d.port),
            uuid = o.optString("uuid", d.uuid),
            publicKey = o.optString("publicKey", d.publicKey),
            shortId = o.optString("shortId", d.shortId),
            serverName = o.optString("serverName", d.serverName),
            fingerprint = o.optString("fingerprint", d.fingerprint),
            spiderX = o.optString("spiderX", d.spiderX),
            mtu = o.optInt("mtu", d.mtu),
            dns = o.optString("dns", d.dns)
        )
    }
}
