package io.github.mariogarcia79.oledlink.adapter.outbound.prefs

import android.content.Context
import io.github.mariogarcia79.oledlink.adapter.inbound.ui.view.Palette
import io.github.mariogarcia79.oledlink.domain.model.Apart
import io.github.mariogarcia79.oledlink.domain.model.OwnedKeychain
import io.github.mariogarcia79.oledlink.domain.model.ThemeMode
import io.github.mariogarcia79.oledlink.domain.port.outbound.AppPreferences

/** App preferences in SharedPreferences. */
class AndroidPreferences(context: Context) : AppPreferences {
    private val sp = context.getSharedPreferences("ojos", Context.MODE_PRIVATE)

    override var owned: OwnedKeychain?
        get() {
            val address = sp.getString("owned.address", null) ?: return null
            return OwnedKeychain(address, sp.getLong("owned.id", 0), sp.getString("owned.name", null) ?: "Ojos")
        }
        set(value) {
            val e = sp.edit()
            if (value == null) {
                e.remove("owned.address").remove("owned.id").remove("owned.name")
            } else {
                e.putString("owned.address", value.address).putLong("owned.id", value.deviceId).putString("owned.name", value.name)
            }
            e.apply()
        }

    override var theme: ThemeMode
        get() = ThemeMode.entries.getOrElse(sp.getInt("theme", 0)) { ThemeMode.SYSTEM }
        set(value) = sp.edit().putInt("theme", value.ordinal).apply()

    override var accent: Int
        get() = sp.getInt("accent", Palette.ACCENTS[0])
        set(value) = sp.edit().putInt("accent", value).apply()

    override var apart: Apart
        get() = Apart(sp.getBoolean("apart.together", false), sp.getLong("apart.since", -1).takeIf { it >= 0 })
        set(value) = sp.edit().putBoolean("apart.together", value.together).putLong("apart.since", value.sinceEpochMs ?: -1).apply()
}
