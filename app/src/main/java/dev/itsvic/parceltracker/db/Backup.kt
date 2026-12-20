// SPDX-License-Identifier: GPL-3.0-or-later
package dev.itsvic.parceltracker.db

import androidx.room.withTransaction
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import dev.itsvic.parceltracker.ParcelApplication
import dev.itsvic.parceltracker.api.Service
import java.time.LocalDateTime
import kotlinx.coroutines.flow.first

// Export and import of the user's parcels as a JSON file (upstream #206, #242). Archived parcels
// carry their stored history, because it cannot be fetched again.

@JsonClass(generateAdapter = true)
data class BackupFile(
    val version: Int = BACKUP_VERSION,
    val parcels: List<BackupParcel>,
)

@JsonClass(generateAdapter = true)
data class BackupParcel(
    val name: String,
    val trackingId: String,
    val postalCode: String? = null,
    // Service enum name, e.g. "UPS"
    val service: String,
    val archived: Boolean = false,
    val history: List<BackupHistoryItem> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class BackupHistoryItem(
    val description: String,
    val location: String,
    // ISO-8601 local date-time, e.g. "2026-12-19T14:05"
    val time: String,
)

const val BACKUP_VERSION = 1

private val backupAdapter = Moshi.Builder().build().adapter(BackupFile::class.java).indent("  ")

fun encodeBackup(backup: BackupFile): String = backupAdapter.toJson(backup)

/** Throws if the text is not a Deliveries backup this version can read. */
fun decodeBackup(json: String): BackupFile {
  val backup = backupAdapter.fromJson(json) ?: throw IllegalArgumentException("Empty backup")
  require(backup.version <= BACKUP_VERSION) { "Backup version ${backup.version} is too new" }
  return backup
}

data class ImportResult(val imported: Int, val skipped: Int)

private fun sameTrackingId(a: String, b: String) =
    a.filterNot { it.isWhitespace() }.equals(b.filterNot { it.isWhitespace() }, ignoreCase = true)

suspend fun exportParcels(): String {
  val db = ParcelApplication.db
  val parcels = db.parcelDao().getAll().first()
  return encodeBackup(
      BackupFile(
          parcels =
              parcels.map { parcel ->
                BackupParcel(
                    name = parcel.humanName,
                    trackingId = parcel.parcelId,
                    postalCode = parcel.postalCode,
                    service = parcel.service.name,
                    archived = parcel.isArchived,
                    history =
                        if (!parcel.isArchived) emptyList()
                        else
                            db.parcelHistoryDao().getAllById(parcel.id).first().map {
                              BackupHistoryItem(it.description, it.location, it.time.toString())
                            },
                )
              }))
}

/**
 * Adds the parcels from a backup. Parcels already tracked with the same carrier, and parcels for
 * carriers this version does not know, are skipped.
 */
suspend fun importParcels(json: String): ImportResult {
  val backup = decodeBackup(json)
  val db = ParcelApplication.db
  var imported = 0
  var skipped = 0
  // Read before the transaction: collecting a Room Flow inside one can deadlock.
  val existing = db.parcelDao().getAll().first().toMutableList()
  db.withTransaction {
    for (entry in backup.parcels) {
      val service = Service.entries.find { it.name == entry.service }
      if (service == null ||
          existing.any { it.service == service && sameTrackingId(it.parcelId, entry.trackingId) }) {
        skipped++
        continue
      }
      val history =
          entry.history.mapNotNull { item ->
            runCatching { LocalDateTime.parse(item.time) }.getOrNull()?.let { item to it }
          }
      // An archived parcel without history could never show anything, so import it as active.
      val archived = entry.archived && history.isNotEmpty()
      val parcel =
          Parcel(
              humanName = entry.name,
              parcelId = entry.trackingId,
              postalCode = entry.postalCode,
              service = service,
              isArchived = archived,
          )
      val id = db.parcelDao().insert(parcel).toInt()
      if (archived)
          db.parcelHistoryDao()
              .insert(
                  history.map { (item, time) ->
                    ParcelHistoryItem(
                        parcelId = id,
                        description = item.description,
                        time = time,
                        location = item.location,
                    )
                  })
      existing += parcel.copy(id = id)
      imported++
    }
  }
  return ImportResult(imported, skipped)
}
