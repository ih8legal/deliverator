// SPDX-License-Identifier: GPL-3.0-or-later
package dev.itsvic.parceltracker.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupTest {
  @Test
  fun roundTrip() {
    val backup =
        BackupFile(
            parcels =
                listOf(
                    BackupParcel("Shoes", "1Z999AA10123456784", null, "UPS"),
                    BackupParcel(
                        "Old order",
                        "00000000000000",
                        "1234AB",
                        "GLS_NETHERLANDS",
                        archived = true,
                        history =
                            listOf(BackupHistoryItem("Delivered", "Amsterdam", "2026-12-19T14:05")),
                    ),
                ))
    assertEquals(backup, decodeBackup(encodeBackup(backup)))
  }

  @Test
  fun missingOptionalFieldsDefault() {
    val backup = decodeBackup("""{"parcels":[{"name":"A","trackingId":"123","service":"UPS"}]}""")
    assertEquals(BACKUP_VERSION, backup.version)
    assertEquals(BackupParcel("A", "123", null, "UPS"), backup.parcels.single())
  }

  @Test
  fun newerVersionIsRejected() {
    assertThrows(IllegalArgumentException::class.java) {
      decodeBackup("""{"version":${BACKUP_VERSION + 1},"parcels":[]}""")
    }
  }
}
