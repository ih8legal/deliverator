// SPDX-License-Identifier: GPL-3.0-or-later
package dev.itsvic.parceltracker.ui.views

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import dev.itsvic.parceltracker.AMOLED_BLACK
import dev.itsvic.parceltracker.BuildConfig
import dev.itsvic.parceltracker.DATE_FORMAT
import dev.itsvic.parceltracker.DEMO_MODE
import dev.itsvic.parceltracker.DHL_API_KEY
import dev.itsvic.parceltracker.DateFormatOption
import dev.itsvic.parceltracker.R
import dev.itsvic.parceltracker.UNMETERED_ONLY
import dev.itsvic.parceltracker.api.ParcelHistoryItem
import dev.itsvic.parceltracker.api.Service
import dev.itsvic.parceltracker.api.Status
import dev.itsvic.parceltracker.dataStore
import dev.itsvic.parceltracker.db.Parcel
import dev.itsvic.parceltracker.db.backupScope
import dev.itsvic.parceltracker.db.exportParcels
import dev.itsvic.parceltracker.db.importParcels
import dev.itsvic.parceltracker.enqueueNotificationWorker
import dev.itsvic.parceltracker.sendNotification
import dev.itsvic.parceltracker.ui.components.LogcatButton
import dev.itsvic.parceltracker.ui.theme.ParcelTrackerTheme
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsView(
    onBackPressed: () -> Unit,
) {
  val context = LocalContext.current
  val preferences by context.dataStore.data.collectAsState(emptyPreferences())
  val demoMode = preferences[DEMO_MODE] == true
  val unmeteredOnly = preferences[UNMETERED_ONLY] == true
  val amoledBlack = preferences[AMOLED_BLACK] == true
  val dateFormat = DateFormatOption.fromKey(preferences[DATE_FORMAT])
  var dateFormatMenuOpen by remember { mutableStateOf(false) }

  // Each option is shown as an example of what it looks like, so it needs no translation.
  val sampleTime = remember { LocalDateTime.now() }
  @Composable
  fun dateFormatLabel(option: DateFormatOption): String =
      if (option == DateFormatOption.SYSTEM)
          stringResource(R.string.date_format_system, sampleTime.format(option.formatter()))
      else sampleTime.format(option.formatter())
  val coroutineScope = rememberCoroutineScope()

  // Backup (upstream #206, #242)
  // Backup work runs in backupScope, not the screen's scope, so rotating or leaving Settings does
  // not cancel it; results are shown with the application context.
  val appContext = context.applicationContext
  val exportLauncher =
      rememberLauncherForActivityResult(
          ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            backupScope.launch {
              val ok =
                  try {
                    val json = exportParcels()
                    appContext.contentResolver.openOutputStream(uri, "wt")!!.use {
                      it.write(json.toByteArray())
                    }
                    true
                  } catch (e: CancellationException) {
                    throw e
                  } catch (e: Exception) {
                    false
                  }
              withContext(Dispatchers.Main) {
                Toast.makeText(
                        appContext,
                        if (ok) R.string.backup_export_done else R.string.backup_export_failed,
                        Toast.LENGTH_SHORT)
                    .show()
              }
            }
          }
  val importLauncher =
      rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        backupScope.launch {
          val result =
              try {
                val json =
                    appContext.contentResolver.openInputStream(uri)!!.use {
                      it.readBytes().decodeToString()
                    }
                importParcels(json)
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                null
              }
          val res = appContext.resources
          val message =
              if (result == null) appContext.getString(R.string.backup_import_failed)
              else
                  listOfNotNull(
                          res.getQuantityString(
                              R.plurals.backup_imported_count, result.imported, result.imported),
                          result.skipped
                              .takeIf { it > 0 }
                              ?.let {
                                res.getQuantityString(R.plurals.backup_skipped_count, it, it)
                              },
                          // Tell the user before they discard the file.
                          result.incomplete
                              .takeIf { it > 0 }
                              ?.let {
                                res.getQuantityString(R.plurals.backup_incomplete_count, it, it)
                              },
                      )
                      .joinToString(" ")
          withContext(Dispatchers.Main) {
            Toast.makeText(appContext, message, Toast.LENGTH_LONG).show()
          }
        }
      }
  val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

  val dhlApiKey = preferences[DHL_API_KEY] ?: ""

  fun <T> setValue(key: Preferences.Key<T>, value: T) {
    coroutineScope.launch { context.dataStore.edit { it[key] = value } }
  }

  val setUnmeteredOnly: (Boolean) -> Unit = { value ->
    coroutineScope.launch {
      context.dataStore.edit { it[UNMETERED_ONLY] = value }
      // reschedule notification worker to update constraints
      context.enqueueNotificationWorker()
    }
  }

  Scaffold(
      topBar = {
        LargeTopAppBar(
            title = { Text(stringResource(R.string.settings)) },
            navigationIcon = {
              IconButton(onClick = onBackPressed) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.go_back))
              }
            },
            scrollBehavior = scrollBehavior,
        )
      },
      modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
  ) { innerPadding ->
    Column(Modifier.padding(innerPadding).verticalScroll(rememberScrollState())) {
      Row(
          modifier =
              Modifier.clickable { setUnmeteredOnly(unmeteredOnly.not()) }
                  .padding(16.dp, 12.dp)
                  .fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.fillMaxWidth(0.8f)) {
          Text(stringResource(R.string.unmetered_only_setting))
          Text(
              stringResource(R.string.unmetered_only_setting_detail),
              style = MaterialTheme.typography.bodyMedium)
        }
        SettingsSwitch(checked = unmeteredOnly, onCheckedChange = setUnmeteredOnly)
      }

      Row(
          modifier =
              Modifier.clickable { setValue(AMOLED_BLACK, amoledBlack.not()) }
                  .padding(16.dp, 12.dp)
                  .fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.fillMaxWidth(0.8f)) {
          Text(stringResource(R.string.amoled_black_setting))
          Text(
              stringResource(R.string.amoled_black_setting_detail),
              style = MaterialTheme.typography.bodyMedium)
        }
        SettingsSwitch(checked = amoledBlack, onCheckedChange = { setValue(AMOLED_BLACK, it) })
      }

      Box {
        Column(
            modifier =
                Modifier.clickable { dateFormatMenuOpen = true }
                    .padding(16.dp, 12.dp)
                    .fillMaxWidth()) {
              Text(stringResource(R.string.date_format_setting))
              Text(dateFormatLabel(dateFormat), style = MaterialTheme.typography.bodyMedium)
            }
        DropdownMenu(
            expanded = dateFormatMenuOpen,
            onDismissRequest = { dateFormatMenuOpen = false },
        ) {
          DateFormatOption.entries.forEach { option ->
            DropdownMenuItem(
                text = { Text(dateFormatLabel(option)) },
                onClick = {
                  dateFormatMenuOpen = false
                  setValue(DATE_FORMAT, option.key)
                },
            )
          }
        }
      }

      Text(
          stringResource(R.string.settings_backup),
          modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 2.dp),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      Row(
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        FilledTonalButton(
            onClick = { exportLauncher.launch("deliveries-backup.json") },
            modifier = Modifier.weight(1f)) {
              Text(stringResource(R.string.backup_export))
            }
        FilledTonalButton(
            onClick = {
              // Demo mode must not touch real parcels.
              if (demoMode)
                  Toast.makeText(context, R.string.demo_mode_action_block, Toast.LENGTH_SHORT)
                      .show()
              else importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
            },
            modifier = Modifier.weight(1f)) {
              Text(stringResource(R.string.backup_import))
            }
      }

      Text(
          stringResource(R.string.settings_api_keys),
          modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 2.dp),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      OutlinedTextField(
          dhlApiKey,
          { setValue(DHL_API_KEY, it) },
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
          label = { Text(stringResource(R.string.service_dhl)) },
          singleLine = true,
          visualTransformation = PasswordVisualTransformation(),
      )

      Text(
          AnnotatedString.fromHtml(
              stringResource(R.string.dhl_api_key_flavor_text),
              linkStyles =
                  TextLinkStyles(
                      style =
                          SpanStyle(
                              textDecoration = TextDecoration.Underline,
                              color = MaterialTheme.colorScheme.primary))),
          style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

      Text(
          stringResource(R.string.settings_experimental),
          modifier = Modifier.padding(16.dp, 16.dp, 16.dp, 2.dp),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Row(
          modifier =
              Modifier.clickable { setValue(DEMO_MODE, demoMode.not()) }
                  .padding(16.dp, 12.dp)
                  .fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.fillMaxWidth(0.8f)) {
          Text(stringResource(R.string.demo_mode))
          Text(
              stringResource(R.string.demo_mode_detail),
              style = MaterialTheme.typography.bodyMedium)
        }
        SettingsSwitch(checked = demoMode, onCheckedChange = { setValue(DEMO_MODE, it) })
      }

      if (BuildConfig.DEBUG)
          FilledTonalButton(
              onClick = {
                context.sendNotification(
                    Parcel(0xf100f, "Cool stuff", "", null, Service.EXAMPLE),
                    Status.OutForDelivery,
                    ParcelHistoryItem(
                        "The courier has picked up the package", LocalDateTime.now(), ""))
              },
              modifier = Modifier.padding(16.dp, 12.dp).fillMaxWidth()) {
                Text("Send test notification")
              }

      LogcatButton(modifier = Modifier.padding(16.dp, 12.dp).fillMaxWidth())

      Text(
          "${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME}",
          modifier = Modifier.padding(16.dp, 8.dp),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun SettingsSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
  Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      thumbContent = {
        Icon(
            imageVector = if (checked) Icons.Filled.Check else Icons.Filled.Close,
            contentDescription = null,
            modifier = Modifier.size(SwitchDefaults.IconSize),
        )
      },
  )
}

@Composable
@PreviewLightDark
private fun SettingsViewPreview() {
  ParcelTrackerTheme {
    SettingsView(
        onBackPressed = {},
    )
  }
}
