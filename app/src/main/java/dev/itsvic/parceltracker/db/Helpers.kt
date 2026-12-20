package dev.itsvic.parceltracker.db

import androidx.room.withTransaction
import dev.itsvic.parceltracker.ParcelApplication

suspend fun deleteParcel(parcel: Parcel) {
  val db = ParcelApplication.db
  val parcelId = ParcelId(parcel.id)
  db.parcelDao().delete(parcel)
  db.parcelStatusDao().deleteByParcelId(parcelId)
  if (parcel.isArchived) db.parcelHistoryDao().deleteByParcelId(parcelId)
}

/**
 * Archives a parcel with the given history. Runs in one transaction: an archived parcel is never
 * refetched, so it must not end up archived without its history. Any history from an earlier
 * archival is replaced, never appended (upstream #103).
 */
suspend fun archiveParcel(
    parcel: Parcel,
    history: List<dev.itsvic.parceltracker.api.ParcelHistoryItem>
) {
  val db = ParcelApplication.db
  db.withTransaction {
    db.parcelDao().update(parcel.copy(isArchived = true))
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
  }
}
