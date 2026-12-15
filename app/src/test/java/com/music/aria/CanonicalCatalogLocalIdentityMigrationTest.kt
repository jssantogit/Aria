package com.music.aria

import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.music.aria.data.catalog.CanonicalCatalogDatabase
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

/** The v18→v19 additive migration must preserve assets and force a fresh tag probe. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
class CanonicalCatalogLocalIdentityMigrationTest {
    @Test fun migrationCreatesFingerprintBoundEvidenceAndInvalidatesOldParseCompletion() {
        val context = RuntimeEnvironment.getApplication()
        val name = "catalog-local-identity-v18.db"
        context.deleteDatabase(name)
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(file, null)
        raw.execSQL("PRAGMA foreign_keys=ON")
        raw.execSQL("CREATE TABLE catalog_media_asset (id TEXT NOT NULL PRIMARY KEY)")
        raw.execSQL("""CREATE TABLE catalog_media_asset_tags (
            mediaAssetId TEXT NOT NULL PRIMARY KEY,
            localSourceFingerprint TEXT,
            localParsedFingerprint TEXT
        )""")
        raw.execSQL("INSERT INTO catalog_media_asset(id) VALUES ('asset')")
        raw.execSQL("""INSERT INTO catalog_media_asset_tags
            (mediaAssetId,localSourceFingerprint,localParsedFingerprint)
            VALUES ('asset','v3:10:100','v3:10:100')""")
        val migrationDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { _, method, arguments ->
            check(method.name == "execSQL") { "Unexpected migration API: ${method.name}" }
            raw.execSQL(arguments!![0] as String)
            null
        } as SupportSQLiteDatabase
        try {
            CanonicalCatalogDatabase.MIGRATION_18_19.migrate(migrationDb)
            raw.rawQuery("PRAGMA table_info(catalog_local_recording_identity_evidence)", null).use { cursor ->
                val columns = buildList {
                    while (cursor.moveToNext()) add(cursor.getString(1))
                }
                assertEquals(listOf("mediaAssetId", "kind", "externalId", "sourceFingerprint"), columns)
            }
            raw.rawQuery("SELECT localSourceFingerprint,localParsedFingerprint " +
                "FROM catalog_media_asset_tags WHERE mediaAssetId='asset'", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("v3:10:100", cursor.getString(0))
                assertNull(cursor.getString(1))
            }
            raw.rawQuery("PRAGMA index_list(catalog_local_recording_identity_evidence)", null).use { cursor ->
                val names = buildList { while (cursor.moveToNext()) add(cursor.getString(1)) }
                assertTrue("identity lookup index must exist",
                    "index_catalog_local_recording_identity_evidence_kind_externalId" in names)
            }
            raw.execSQL("""INSERT INTO catalog_local_recording_identity_evidence
                (mediaAssetId,kind,externalId,sourceFingerprint)
                VALUES ('asset','isrc','USABC2412345','v3:10:100')""")
            raw.execSQL("DELETE FROM catalog_media_asset WHERE id='asset'")
            raw.rawQuery("SELECT COUNT(*) FROM catalog_local_recording_identity_evidence", null).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(0, cursor.getInt(0))
            }
        } finally {
            raw.close()
            context.deleteDatabase(name)
        }
    }
}
