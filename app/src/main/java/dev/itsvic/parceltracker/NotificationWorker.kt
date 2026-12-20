// SPDX-License-Identifier: GPL-3.0-or-later
package dev.itsvic.parceltracker

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import dev.itsvic.parceltracker.api.getParcel
import dev.itsvic.parceltracker.db.ParcelStatus
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class NotificationWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
  override suspend fun doWork(): Result {
    val db = ParcelApplication.db
    val parcelDao = db.parcelDao()
    val statusDao = db.parcelStatusDao()
    val zone = ZoneId.systemDefault()
    Log.d("NotificationWorker", "I ran!")

    // Manual and periodic runs share one process; run them one at a time so neither overwrites a
    // newer status or notification with an older response.
    workerRunMutex.withLock {
      withContext(Dispatchers.IO) {
        val parcels = parcelDao.getAllNonArchivedWithStatusAsync()
        Log.d("NotificationWorker", "Got parcels: $parcels")

        for (parcelWithStatus in parcels) {
          val parcel = parcelWithStatus.parcel
          val oldStatus = parcelWithStatus.status

          Log.d("NotificationWorker", "Fetching parcel status for $parcel")
          val apiParcel =
              try {
                applicationContext.getParcel(parcel.parcelId, parcel.postalCode, parcel.service)
              } catch (e: Exception) {
                Log.d("NotificationWorker", "Failed to fetch, skipping", e)
                continue
              }

          val latestEvent = apiParcel.history.firstOrNull()
          if (latestEvent == null) {
            Log.d("NotificationWorker", "Parcel has no history events yet, skipping")
            continue
          }
          val lastChange = latestEvent.time.atZone(zone).toInstant()

          when {
            oldStatus == null -> {
              Log.d("NotificationWorker", "Parcel did not have a status before, will only add one.")
              statusDao.insert(ParcelStatus(parcel.id, apiParcel.currentStatus, lastChange))
            }

            oldStatus.lastChange != lastChange -> {
              Log.d("NotificationWorker", "Parcel has had updates since then, push a notification!")
              applicationContext.sendNotification(parcel, apiParcel.currentStatus, latestEvent)
              statusDao.update(ParcelStatus(parcel.id, apiParcel.currentStatus, lastChange))
            }

            else -> Log.d("NotificationWorker", "Parcel has not had any updates yet.")
          }
        }
      }
    }
    return Result.success()
  }
}

private const val WORK_NAME = "ParcelTrackerNotificationWorker"

suspend fun Context.enqueueNotificationWorker() {
  val unmeteredOnly = this.dataStore.data.map { it[UNMETERED_ONLY] ?: false }.first()

  val constraints =
      Constraints.Builder()
          .setRequiredNetworkType(
              if (unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
          .build()

  val request =
      PeriodicWorkRequestBuilder<NotificationWorker>(15, TimeUnit.MINUTES)
          .setConstraints(constraints)
          .build()

  WorkManager.getInstance(this)
      .enqueueUniquePeriodicWork(
          WORK_NAME, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, request)
}

suspend fun Context.enqueueWorkerIfNotQueued() {
  val wm = WorkManager.getInstance(this)
  val infos = wm.getWorkInfosForUniqueWork(WORK_NAME).await()
  if (infos.isEmpty() ||
      (infos.first().state != WorkInfo.State.ENQUEUED &&
          infos.first().state != WorkInfo.State.RUNNING)) {
    this.enqueueNotificationWorker()
  } else {
    Log.d("NotificationWorker", "Already enqueued/running, not doing it again")
  }
}

private val workerRunMutex = Mutex()

private const val MANUAL_WORK_NAME = "ParcelTrackerManualRefresh"

/**
 * Runs the parcel update worker once now (pull to refresh, upstream #165) and suspends until it
 * finishes. The periodic schedule is left untouched.
 */
suspend fun Context.refreshParcelsNow() {
  // Honour the "unmetered only" setting, like the periodic schedule does.
  val unmeteredOnly = this.dataStore.data.map { it[UNMETERED_ONLY] ?: false }.first()
  val request =
      OneTimeWorkRequestBuilder<NotificationWorker>()
          .setConstraints(
              Constraints.Builder()
                  .setRequiredNetworkType(
                      if (unmeteredOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
                  .build())
          .build()
  val wm = WorkManager.getInstance(this)
  // Enqueuing is asynchronous: wait until the request is stored, so the work info below cannot
  // be an empty list from before it existed.
  wm.enqueueUniqueWork(MANUAL_WORK_NAME, ExistingWorkPolicy.KEEP, request).await()
  // KEEP may have kept an earlier run instead of ours, so wait on the unique work, not the id.
  // Offline, the run waits for a network; stop waiting after a minute so the spinner goes away
  // while the run itself stays queued.
  withTimeoutOrNull(60_000) {
    wm.getWorkInfosForUniqueWorkFlow(MANUAL_WORK_NAME).first { infos ->
      infos.isNotEmpty() && infos.none { !it.state.isFinished }
    }
  }
}
