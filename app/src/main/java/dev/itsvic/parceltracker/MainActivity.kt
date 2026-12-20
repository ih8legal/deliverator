// SPDX-License-Identifier: GPL-3.0-or-later
package dev.itsvic.parceltracker

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.datastore.preferences.core.emptyPreferences
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.room.withTransaction
import com.squareup.moshi.JsonDataException
import dev.itsvic.parceltracker.api.APIKeyMissingException
import dev.itsvic.parceltracker.api.Parcel as APIParcel
import dev.itsvic.parceltracker.api.ParcelHistoryItem
import dev.itsvic.parceltracker.api.ParcelNonExistentException
import dev.itsvic.parceltracker.api.Service
import dev.itsvic.parceltracker.api.Status
import dev.itsvic.parceltracker.api.getParcel
import dev.itsvic.parceltracker.api.parseSharedText
import dev.itsvic.parceltracker.api.parseTrackingUrl
import dev.itsvic.parceltracker.api.websiteTrackingUrl
import dev.itsvic.parceltracker.db.Parcel
import dev.itsvic.parceltracker.db.ParcelId
import dev.itsvic.parceltracker.db.ParcelStatus
import dev.itsvic.parceltracker.db.ParcelWithStatus
import dev.itsvic.parceltracker.db.archiveParcel
import dev.itsvic.parceltracker.db.deleteParcel
import dev.itsvic.parceltracker.db.demoModeParcels
import dev.itsvic.parceltracker.db.isDuplicateOf
import dev.itsvic.parceltracker.db.parcelWriteMutex
import dev.itsvic.parceltracker.ui.components.LocalHistoryTimeFormatter
import dev.itsvic.parceltracker.ui.theme.ParcelTrackerTheme
import dev.itsvic.parceltracker.ui.views.AddEditParcelView
import dev.itsvic.parceltracker.ui.views.HomeView
import dev.itsvic.parceltracker.ui.views.ParcelView
import dev.itsvic.parceltracker.ui.views.SettingsView
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okio.IOException

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    installSplashScreen()
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) handleNotificationPermissionStuff()

    // The launching intent is only acted on for a fresh start. After recreation it was already
    // handled, and acting on it again would replay a notification or share. A share that is still
    // pending (not yet consumed by navigation) is carried over through the saved state instead.
    val fresh = savedInstanceState == null
    parcelToOpen =
        mutableIntStateOf(
            if (fresh) intent.getIntExtra("openParcel", -1)
            else savedInstanceState.getInt("pendingOpenParcel", -1))
    addParcelIntent =
        mutableStateOf(
            if (fresh) resolveAddParcelIntent(intent)
            else restorePendingAddParcel(savedInstanceState))
    // A cold start just to open a non-tracking link: hand it to the browser and don't linger on
    // the home screen behind it.
    if (fresh && forwardUnmatchedLink(intent)) {
      finish()
      return
    }

    setContent {
      val parcelToOpen by parcelToOpen
      val addParcelIntent by addParcelIntent

      val preferences by dataStore.data.collectAsState(emptyPreferences())
      ParcelTrackerTheme(amoledBlack = preferences[AMOLED_BLACK] == true) {
        CompositionLocalProvider(
            LocalHistoryTimeFormatter provides
                DateFormatOption.fromKey(preferences[DATE_FORMAT]).formatter()) {
              Box(modifier = Modifier.background(color = MaterialTheme.colorScheme.background)) {
                ParcelAppNavigation(parcelToOpen, addParcelIntent)
              }
            }
      }
    }
  }

  companion object {
    lateinit var parcelToOpen: MutableIntState
    lateinit var addParcelIntent: MutableState<AddParcelPage?>

    // Resolves a share (ACTION_SEND) or deep link (ACTION_VIEW) intent into
    // an AddParcelPage prefill, if any. Returns null for intents that aren't
    // asking to add a parcel at all (e.g. the initial MAIN/LAUNCHER intent).
    private fun resolveAddParcelIntent(intent: Intent): AddParcelPage? {
      return when (intent.action) {
        Intent.ACTION_SEND -> {
          if (intent.type != "text/plain") null
          else {
            // EXTRA_TEXT may be a styled CharSequence (e.g. Spanned), not only a String.
            val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            val match = text?.let { parseSharedText(it) }
            AddParcelPage(match?.service, match?.trackingId, match?.postalCode)
          }
        }
        Intent.ACTION_VIEW -> {
          // A link that no provider pattern recognises is not ours to handle; it is forwarded to
          // the browser by forwardUnmatchedLink instead of opening an empty form.
          val match = intent.data?.let { parseTrackingUrl(it.toString()) }
          match?.let { AddParcelPage(it.service, it.trackingId, it.postalCode) }
        }
        else -> null
      }
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    parcelToOpen.intValue = intent.getIntExtra("openParcel", -1)
    forwardUnmatchedLink(intent)
    resolveAddParcelIntent(intent)?.let { addParcelIntent.value = it }
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    // A notification's parcel that navigation has not opened yet (-1 once consumed).
    outState.putInt("pendingOpenParcel", parcelToOpen.intValue)
    // Keep a share that navigation has not consumed yet; consumed ones are null and not saved.
    addParcelIntent.value?.let {
      outState.putBoolean("pendingAddParcel", true)
      outState.putString("pendingAddParcelService", it.prefillService?.name)
      outState.putString("pendingAddParcelTrackingId", it.prefillTrackingId)
      outState.putString("pendingAddParcelPostalCode", it.prefillPostalCode)
    }
  }

  private fun restorePendingAddParcel(state: Bundle?): AddParcelPage? {
    if (state == null || !state.getBoolean("pendingAddParcel")) return null
    val service =
        state.getString("pendingAddParcelService")?.let {
          runCatching { Service.valueOf(it) }.getOrNull()
        }
    return AddParcelPage(
        service,
        state.getString("pendingAddParcelTrackingId"),
        state.getString("pendingAddParcelPostalCode"),
    )
  }

  // Must match the hosts of the VIEW intent filter in AndroidManifest.xml.
  private val claimedLinkHosts =
      setOf(
          "emonitoring.poczta-polska.pl",
          "gls-group.com",
          "gls-group.eu",
          "inpost.pl",
          "jouw.postnl.nl",
          "my.dhlparcel.nl",
          "sameday.bg",
          "sameday.hu",
          "sameday.ro",
          "www.gls-group.com",
          "www.gls-group.eu",
          "www.gls-info.nl",
          "www.inpost.pl",
          "www.sameday.bg",
          "www.sameday.hu",
          "www.sameday.ro",
          "www.ups.com",
      )

  // The manifest claims whole hosts, so some VIEW links will not be tracking links. Hand those
  // back to a browser rather than showing an empty Add Parcel form.
  // Returns true when the link was handed off to a browser.
  private fun forwardUnmatchedLink(intent: Intent): Boolean {
    if (intent.action != Intent.ACTION_VIEW) return false
    val data = intent.data ?: return false
    // Only links on the courier hosts this app claims; anything else another app hands us
    // explicitly is not forwarded.
    if (data.scheme != "https" || data.host?.lowercase() !in claimedLinkHosts) return false
    if (parseTrackingUrl(data.toString()) != null) return false
    return try {
      val browse =
          Intent(Intent.ACTION_VIEW, data).apply {
            selector = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER)
          }
      startActivity(browse)
      true
    } catch (_: ActivityNotFoundException) {
      false
    }
  }

  @RequiresApi(Build.VERSION_CODES.TIRAMISU)
  fun handleNotificationPermissionStuff() {
    val requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted: Boolean
          ->
          if (isGranted) {
            Log.d("MainActivity", "Notification permissions granted")
          } else {
            Log.d("MainActivity", "Notification permissions NOT granted")
          }
        }

    // Notification checks
    when {
      ContextCompat.checkSelfPermission(
          applicationContext,
          Manifest.permission.POST_NOTIFICATIONS,
      ) == PackageManager.PERMISSION_GRANTED -> {
        // We can post notifications
      }
      // TODO: educational UI maybe?
      else -> {
        requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
      }
    }
  }
}

@Serializable object HomePage

@Serializable object SettingsPage

@Serializable data class ParcelPage(val parcelDbId: Int)

@Serializable
data class AddParcelPage(
    val prefillService: Service? = null,
    val prefillTrackingId: String? = null,
    val prefillPostalCode: String? = null,
)

@Serializable data class EditParcelPage(val parcelDbId: Int)

@Composable
fun ParcelAppNavigation(parcelToOpen: Int, addParcelIntent: AddParcelPage?) {
  val db = ParcelApplication.db
  val navController = rememberNavController()
  val scope = rememberCoroutineScope()
  val context = LocalContext.current
  val preferences by context.dataStore.data.collectAsState(emptyPreferences())
  val demoMode = preferences[DEMO_MODE] == true
  val demoModeActionBlock = stringResource(R.string.demo_mode_action_block)
  val duplicateParcelText = stringResource(R.string.duplicate_parcel_error_text)
  val archiveNeedsUnmetered = stringResource(R.string.archive_needs_unmetered)

  LaunchedEffect(parcelToOpen) {
    if (parcelToOpen != -1) {
      navController.navigate(route = ParcelPage(parcelToOpen)) { popUpTo(HomePage) }
      // Consumed: do not replay it after a later recreation.
      MainActivity.parcelToOpen.intValue = -1
    }
  }

  LaunchedEffect(addParcelIntent) {
    if (addParcelIntent != null) {
      navController.navigate(route = addParcelIntent) { popUpTo(HomePage) }
      MainActivity.addParcelIntent.value = null
    }
  }

  val animDuration = 300

  NavHost(
      navController = navController,
      startDestination = HomePage,
      enterTransition = {
        slideIntoContainer(
            towards = AnimatedContentTransitionScope.SlideDirection.Start,
            animationSpec = tween(animDuration),
            initialOffset = { it / 4 },
        ) + fadeIn(tween(animDuration))
      },
      exitTransition = { fadeOut(tween(animDuration)) + scaleOut(tween(500), 0.9f) },
      popEnterTransition = { fadeIn(tween(animDuration)) + scaleIn(tween(500), 0.9f) },
      popExitTransition = {
        slideOutOfContainer(
            towards = AnimatedContentTransitionScope.SlideDirection.Start,
            animationSpec = tween(animDuration),
            targetOffset = { -it / 4 },
        ) + fadeOut(tween(animDuration))
      },
  ) {
    composable<HomePage> {
      val parcels =
          if (demoMode) demoModeParcels
          else db.parcelDao().getAllWithStatus().collectAsState(initial = emptyList()).value

      var refreshing by remember { mutableStateOf(false) }
      HomeView(
          parcels = parcels,
          isRefreshing = refreshing,
          onRefresh = {
            if (demoMode) return@HomeView
            refreshing = true
            scope.launch {
              try {
                context.refreshParcelsNow()
              } finally {
                refreshing = false
              }
            }
          },
          onNavigateToAddParcel = { navController.navigate(route = AddParcelPage()) },
          onNavigateToParcel = { navController.navigate(route = ParcelPage(it.id)) },
          onNavigateToSettings = { navController.navigate(route = SettingsPage) },
          onDeleteParcels = { selected ->
            if (demoMode) {
              Toast.makeText(context, demoModeActionBlock, Toast.LENGTH_SHORT).show()
              return@HomeView
            }
            scope.launch(Dispatchers.IO) { selected.forEach { deleteParcel(it) } }
          },
          onArchiveParcels = { selected ->
            if (demoMode) {
              Toast.makeText(context, demoModeActionBlock, Toast.LENGTH_SHORT).show()
              return@HomeView
            }
            // Archiving stores the full history, so each parcel is fetched first. Parcels that
            // cannot be fetched are left as they are.
            scope.launch(Dispatchers.IO) {
              // Honour "update only on unmetered networks" for these lookups too.
              val unmeteredOnly = context.dataStore.data.first()[UNMETERED_ONLY] == true
              val connectivity = context.getSystemService(ConnectivityManager::class.java)
              if (unmeteredOnly && connectivity?.isActiveNetworkMetered != false) {
                withContext(Dispatchers.Main) {
                  Toast.makeText(context, archiveNeedsUnmetered, Toast.LENGTH_LONG).show()
                }
                return@launch
              }
              var failed = 0
              selected
                  .filter { !it.isArchived }
                  .forEach { parcel ->
                    try {
                      val api =
                          context.getParcel(parcel.parcelId, parcel.postalCode, parcel.service)
                      val lastChange =
                          api.history
                              .firstOrNull()
                              ?.time
                              ?.atZone(ZoneId.systemDefault())
                              ?.toInstant()
                      // False when the parcel was deleted or edited while it was being fetched.
                      if (!archiveParcel(parcel, api.history, api.currentStatus, lastChange))
                          failed++
                    } catch (e: CancellationException) {
                      throw e
                    } catch (e: Exception) {
                      Log.w("MainActivity", "Could not archive ${parcel.id}", e)
                      failed++
                    }
                  }
              if (failed > 0)
                  withContext(Dispatchers.Main) {
                    Toast.makeText(
                            context,
                            context.resources.getQuantityString(
                                R.plurals.archive_failed_count, failed, failed),
                            Toast.LENGTH_LONG)
                        .show()
                  }
            }
          },
      )
    }

    composable<SettingsPage> { SettingsView(onBackPressed = { navController.popBackStack() }) }

    composable<ParcelPage> { backStackEntry ->
      val route: ParcelPage = backStackEntry.toRoute()
      val parcelWithStatus: ParcelWithStatus? =
          if (demoMode) demoModeParcels[route.parcelDbId]
          else db.parcelDao().getWithStatusById(route.parcelDbId).collectAsState(null).value
      val dbHistory: List<dev.itsvic.parceltracker.db.ParcelHistoryItem> by
          db.parcelHistoryDao().getAllById(route.parcelDbId).collectAsState(listOf())
      var apiParcel: APIParcel? by remember { mutableStateOf(null) }
      // True only when apiParcel holds real carrier data, not an error placeholder.
      var fetchSucceeded by remember { mutableStateOf(false) }
      val networkFailureDetail = stringResource(R.string.network_failure_detail)
      val parcelDoesntExistDetail = stringResource(R.string.parcel_doesnt_exist_detail)
      val noApiKeyProvided = stringResource(R.string.error_no_api_key_provided)
      val jsonConversionError = stringResource(R.string.error_json_conversion)
      val unexpectedErrorDetail = stringResource(R.string.error_unexpected_detail)
      val archiveNeedsRefresh = stringResource(R.string.archive_needs_refresh)

      val dbParcel = parcelWithStatus?.parcel

      LaunchedEffect(parcelWithStatus) {
        if (dbParcel != null && !dbParcel.isArchived) {
          fun apiParcelError(description: String, status: Status): APIParcel {
            return APIParcel(
                dbParcel.parcelId,
                listOf(ParcelHistoryItem(description, LocalDateTime.now(), "")),
                status,
            )
          }

          launch(Dispatchers.IO) {
            try {
              apiParcel =
                  context.getParcel(
                      dbParcel.parcelId,
                      dbParcel.postalCode,
                      dbParcel.service,
                  )
              fetchSucceeded = true

              val latestEvent = apiParcel!!.history.firstOrNull()
              if (!demoMode && latestEvent != null) {
                // update parcel status
                val zone = ZoneId.systemDefault()
                val lastChange = latestEvent.time.atZone(zone).toInstant()
                val status = ParcelStatus(dbParcel.id, apiParcel!!.currentStatus, lastChange)
                if (parcelWithStatus.status == null) {
                  db.parcelStatusDao().insert(status)
                } else {
                  db.parcelStatusDao().update(status)
                }
              }
            } catch (e: IOException) {
              Log.w("MainActivity", "Failed fetch: $e")
              apiParcel = apiParcelError(networkFailureDetail, Status.NetworkFailure)
            } catch (_: ParcelNonExistentException) {
              apiParcel = apiParcelError(parcelDoesntExistDetail, Status.NoData)
            } catch (_: APIKeyMissingException) {
              apiParcel = apiParcelError(noApiKeyProvided, Status.NetworkFailure)
            } catch (e: JsonDataException) {
              Log.w(
                  "MainActivity",
                  "Unexpected JSON response that could not be converted: ${e.message}",
              )
              apiParcel =
                  apiParcelError(
                      jsonConversionError.format(e.message),
                      Status.NetworkFailure,
                  )
            } catch (e: Exception) {
              // catchall to avoid crashes
              Log.e("MainActivity", "Unexpected error", e)
              apiParcel =
                  apiParcelError(
                      unexpectedErrorDetail.format(e.message),
                      Status.NetworkFailure,
                  )
            }
          }
        }
      }

      val fakeApiParcel =
          parcelWithStatus?.let {
            APIParcel(
                id = it.parcel.parcelId,
                currentStatus = if (it.status != null) it.status.status else Status.Unknown,
                history =
                    dbHistory.map { item ->
                      ParcelHistoryItem(item.description, item.time, item.location)
                    },
            )
          }

      if (apiParcel == null && dbParcel?.isArchived == false || dbParcel == null)
          Box(
              modifier =
                  Modifier.background(color = MaterialTheme.colorScheme.background).fillMaxSize(),
              contentAlignment = Alignment.Center,
          ) {
            CircularProgressIndicator()
          }
      else
          ParcelView(
              if (dbParcel.isArchived) fakeApiParcel!! else apiParcel!!,
              dbParcel.humanName,
              dbParcel.service,
              dbParcel.isArchived,
              dbParcel.archivePromptDismissed,
              websiteUrl =
                  websiteTrackingUrl(dbParcel.service, dbParcel.parcelId, dbParcel.postalCode),
              onBackPressed = { navController.popBackStack() },
              onEdit = { navController.navigate(EditParcelPage(dbParcel.id)) },
              onDelete = {
                if (demoMode) {
                  Toast.makeText(context, demoModeActionBlock, Toast.LENGTH_SHORT).show()
                  return@ParcelView
                }

                scope.launch(Dispatchers.IO) {
                  deleteParcel(dbParcel)
                  scope.launch { navController.popBackStack(HomePage, false) }
                }
              },
              onArchive = {
                if (dbParcel.isArchived) return@ParcelView
                if (demoMode) {
                  Toast.makeText(context, demoModeActionBlock, Toast.LENGTH_SHORT).show()
                  return@ParcelView
                }
                // Archiving replaces the saved history, so never do it with an error placeholder
                // from a failed lookup.
                val snapshot = apiParcel
                if (!fetchSucceeded || snapshot == null) {
                  Toast.makeText(context, archiveNeedsRefresh, Toast.LENGTH_LONG).show()
                  return@ParcelView
                }
                scope.launch(Dispatchers.IO) {
                  val lastChange =
                      snapshot.history
                          .firstOrNull()
                          ?.time
                          ?.atZone(ZoneId.systemDefault())
                          ?.toInstant()
                  archiveParcel(dbParcel, snapshot.history, snapshot.currentStatus, lastChange)
                }
              },
              onArchivePromptDismissal = {
                if (demoMode) {
                  Toast.makeText(context, demoModeActionBlock, Toast.LENGTH_SHORT).show()
                  return@ParcelView
                }
                scope.launch(Dispatchers.IO) {
                  db.parcelDao().update(dbParcel.copy(archivePromptDismissed = true))
                }
              },
          )
    }

    composable<AddParcelPage> { backStackEntry ->
      val route: AddParcelPage = backStackEntry.toRoute()
      val existingParcels by db.parcelDao().getAll().collectAsState(emptyList())
      AddEditParcelView(
          null,
          existingParcels = existingParcels,
          prefillService = route.prefillService ?: Service.UNDEFINED,
          prefillTrackingId = route.prefillTrackingId ?: "",
          prefillPostalCode = route.prefillPostalCode ?: "",
          onBackPressed = { navController.popBackStack() },
          onCompleted = {
            if (demoMode) {
              Toast.makeText(context, demoModeActionBlock, Toast.LENGTH_SHORT).show()
              return@AddEditParcelView
            }

            scope.launch(Dispatchers.IO) {
              // Check duplicates again at commit time: the form's list may not have loaded yet,
              // and two quick saves must not both pass.
              val id =
                  parcelWriteMutex.withLock {
                    if (isDuplicateParcel(it)) null else db.parcelDao().insert(it)
                  }
              if (id == null) {
                withContext(Dispatchers.Main) {
                  Toast.makeText(context, duplicateParcelText, Toast.LENGTH_SHORT).show()
                }
                return@launch
              }
              scope.launch {
                navController.navigate(route = ParcelPage(id.toInt())) { popUpTo(HomePage) }
              }
            }
          },
      )
    }

    composable<EditParcelPage> { backStackEntry ->
      val route: EditParcelPage = backStackEntry.toRoute()
      val parcel: Parcel? =
          if (demoMode) demoModeParcels[route.parcelDbId].parcel
          else db.parcelDao().getById(route.parcelDbId).collectAsState(null).value

      if (parcel == null)
          return@composable Box(
              modifier =
                  Modifier.background(color = MaterialTheme.colorScheme.background).fillMaxSize(),
              contentAlignment = Alignment.Center,
          ) {
            CircularProgressIndicator()
          }

      val existingParcels by db.parcelDao().getAll().collectAsState(emptyList())
      AddEditParcelView(
          parcel,
          existingParcels = existingParcels,
          onBackPressed = { navController.popBackStack() },
          onCompleted = {
            if (demoMode) {
              Toast.makeText(context, demoModeActionBlock, Toast.LENGTH_SHORT).show()
              return@AddEditParcelView
            }

            scope.launch(Dispatchers.IO) {
              // The edit form builds a fresh Parcel without the archival fields (#103). Keep them
              // when the parcel still points at the same shipment; otherwise the archived history
              // belongs to a different shipment, so drop it and track the new one live.
              // The form strips whitespace, so strip the stored ID too: parcels saved before that
              // change may contain spaces.
              val sameShipment =
                  parcel.parcelId.filterNot { c -> c.isWhitespace() } == it.parcelId &&
                      parcel.service == it.service
              val updated =
                  if (sameShipment)
                      it.copy(
                          isArchived = parcel.isArchived,
                          archivePromptDismissed = parcel.archivePromptDismissed,
                      )
                  else it
              val duplicate = parcelWriteMutex.withLock { isDuplicateParcel(it) }
              if (duplicate) {
                withContext(Dispatchers.Main) {
                  Toast.makeText(context, duplicateParcelText, Toast.LENGTH_SHORT).show()
                }
                return@launch
              }
              db.withTransaction {
                if (!sameShipment && parcel.isArchived)
                    db.parcelHistoryDao().deleteByParcelId(ParcelId(it.id))
                db.parcelDao().update(updated)
              }
              scope.launch { navController.popBackStack() }
            }
          },
      )
    }
  }
}

/** True when another saved parcel has the same carrier and tracking ID (upstream #220). */
private suspend fun isDuplicateParcel(parcel: Parcel): Boolean =
    isDuplicateOf(parcel, ParcelApplication.db.parcelDao().getAllAsync())
