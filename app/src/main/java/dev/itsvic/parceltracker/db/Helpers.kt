package dev.itsvic.parceltracker.db

import androidx.room.withTransaction
import dev.itsvic.parceltracker.ParcelApplication
import dev.itsvic.parceltracker.api.Status
import java.time.Instant
import kotlinx.coroutines.sync.Mutex

/**
 * Serializes every path that adds or changes parcels (add, edit, import), so a duplicate check and
 * the write that follows it cannot interleave with another such write. There is no unique index on
 * carrier and tracking ID, so this is what keeps duplicates out (upstream #220).
 */
val parcelWriteMutex = Mutex()

private fun normalizedTrackingId(id: String) = id.filterNot { it.isWhitespace() }

/** True when both parcels point at the same carrier shipment. */
fun isSameShipment(a: Parcel, b: Parcel): Boolean =
    a.service == b.service &&
        normalizedTrackingId(a.parcelId).equals(normalizedTrackingId(b.parcelId), ignoreCase = true)

/** True when another parcel in [existing] is the same shipment as [parcel]. */
fun isDuplicateOf(parcel: Parcel, existing: List<Parcel>): Boolean =
    existing.any { it.id != parcel.id && isSameShipment(it, parcel) }

suspend fun deleteParcel(parcel: Parcel) {
  val db = ParcelApplication.db
  val parcelId = ParcelId(parcel.id)
  db.withTransaction {
    db.parcelDao().delete(parcel)
    db.parcelStatusDao().deleteByParcelId(parcelId)
    // Only archived parcels have stored history, but decide by what is stored, not by a
    // possibly outdated snapshot of the parcel.
    db.parcelHistoryDao().deleteByParcelId(parcelId)
  }
}

/**
 * Archives a parcel with the given history, and its latest status when given. Runs in one
 * transaction: an archived parcel is never refetched, so it must not end up archived without its
 * history. Any history from an earlier archival is replaced, never appended (upstream #103).
 *
 * Returns false without changing anything when the parcel was deleted, or now points at a different
 * shipment (edited while its data was being fetched).
 */
suspend fun archiveParcel(
    parcel: Parcel,
    history: List<dev.itsvic.parceltracker.api.ParcelHistoryItem>,
    status: Status? = null,
    lastChange: Instant? = null,
): Boolean {
  val db = ParcelApplication.db
  return db.withTransaction {
    val current = db.parcelDao().getByIdAsync(parcel.id)
    if (current == null || !isSameShipment(current, parcel)) return@withTransaction false
    db.parcelDao().update(current.copy(isArchived = true))
    db.parcelHistoryDao().deleteByParcelId(ParcelId(parcel.id))
    db.parcelHistoryDao()
        .insert(
            history.map {
              ParcelHistoryItem(
                  description = it.description,
                  location = it.location,
                  time = it.time,
                  parcelId = parcel.id,
              )
            })
    if (status != null)
        db.parcelStatusDao().upsert(ParcelStatus(parcel.id, status, lastChange ?: Instant.now()))
    true
  }
}
