// SPDX-License-Identifier: GPL-3.0-or-later
package dev.itsvic.parceltracker

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")
val DEMO_MODE = booleanPreferencesKey("demoMode")
val UNMETERED_ONLY = booleanPreferencesKey("unmeteredOnly")
val AMOLED_BLACK = booleanPreferencesKey("amoledBlack")
val DATE_FORMAT = stringPreferencesKey("dateFormat")

/** How dates in parcel history are shown (upstream #177). */
enum class DateFormatOption(val key: String) {
  SYSTEM("system"),
  ISO("iso"),
  DAY_MONTH_YEAR("dmy"),
  MONTH_DAY_YEAR("mdy");

  fun formatter(): DateTimeFormatter =
      when (this) {
        SYSTEM -> DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
        ISO -> DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        DAY_MONTH_YEAR -> DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
        MONTH_DAY_YEAR -> DateTimeFormatter.ofPattern("MM/dd/yyyy h:mm a", Locale.US)
      }

  companion object {
    fun fromKey(key: String?): DateFormatOption = entries.find { it.key == key } ?: SYSTEM
  }
}

// API key settings
val DHL_API_KEY = stringPreferencesKey("dhlApiKey")
