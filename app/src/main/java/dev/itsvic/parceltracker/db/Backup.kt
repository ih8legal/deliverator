// SPDX-License-Identifier: GPL-3.0-or-later
package dev.itsvic.parceltracker.db

import androidx.room.withTransaction
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import dev.itsvic.parceltracker.ParcelApplication
import dev.itsvic.parceltracker.api.Service
import dev.itsvic.parceltracker.api.Status
import dev.itsvic.parceltracker.api.serviceOptions
import java.time.Instant
import java.time.LocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.withLock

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
    // Saved status of an archived parcel (Status enum name and ISO-8601 instant), since an
    // archived parcel is never refreshed to get it back.
    val status: String? = null,
    val statusTime: String? = null,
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

data class ImportResult(val imported: Int, val skipped: Int, val incomplete: Int = 0)

/**
 * Runs backup work outside any screen, so rotating the device or leaving Settings does not cancel
 * an export or import halfway.
 */
val backupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

suspend fun exportParcels(): String {
  val db = ParcelApplication.db
  // One transaction, so each parcel and its history come from the same snapshot.
  val parcels =
      db.withTransaction {
        db.parcelDao().getAllAsync().map { parcel ->
          val status = if (parcel.isArchived) db.parcelStatusDao().getOrNull(parcel.id) else null
          BackupParcel(
              name = parcel.humanName,
              trackingId = parcel.parcelId,
              postalCode = parcel.postalCode,
              service = parcel.service.name,
              archived = parcel.isArchived,
              history =
                  if (!parcel.isArchived) emptyList()
                  else
                      db.parcelHistoryDao().getAllByIdAsync(parcel.id).map {
                        BackupHistoryItem(it.description, it.location, it.time.toString())
                      },
              status = status?.status?.name,
              statusTime = status?.lastChange?.toString(),
          )
        }
      }
  return encodeBackup(BackupFile(parcels = parcels))
}

/**
 * Adds the parcels from a backup. Parcels already tracked with the same carrier, and parcels for
 * carriers this version does not support, are skipped. Archived parcels whose history could not be
 * read completely are counted in [ImportResult.incomplete].
 */
suspend fun importParcels(json: String): ImportResult {
  val backup = decodeBackup(json)
  val db = ParcelApplication.db
  val supported = serviceOptions.map { it.name }.toSet()
  var imported = 0
  var skipped = 0
  var incomplete = 0
  parcelWriteMutex.withLock {
    db.withTransaction {
      // Read inside the transaction, so a concurrent import or save is seen.
      val existing = db.parcelDao().getAllAsync().toMutableList()
      for (entry in backup.parcels) {
        // UNDEFINED and EXAMPLE are enum members but not real carriers.
        val service = entry.service.takeIf { it in supported }?.let { Service.valueOf(it) }
        if (service == null) {
          skipped++
          continue
        }
        val candidate =
            Parcel(
                humanName = entry.name,
                parcelId = entry.trackingId,
                postalCode = entry.postalCode,
                service = service,
            )
        if (isDuplicateOf(candidate, existing)) {
          skipped++
          continue
        }
        val history =
            entry.history.mapNotNull { item ->
              runCatching { LocalDateTime.parse(item.time) }.getOrNull()?.let { item to it }
            }
        if (entry.archived && history.size < entry.history.size) incomplete++
        // An archived parcel without history could never show anything, so import it as active.
        val archived = entry.archived && history.isNotEmpty()
        val parcel = candidate.copy(isArchived = archived)
        val id = db.parcelDao().insert(parcel).toInt()
        if (archived) {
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
          val status = entry.status?.let { runCatching { Status.valueOf(it) }.getOrNull() }
          if (status != null) {
            val time =
                entry.statusTime?.let { runCatching { Instant.parse(it) }.getOrNull() }
                    ?: Instant.now()
            db.parcelStatusDao().upsert(ParcelStatus(id, status, time))
          }
        }
        existing += parcel.copy(id = id)
        imported++
      }
    }
  }
  return ImportResult(imported, skipped, incomplete)
}
