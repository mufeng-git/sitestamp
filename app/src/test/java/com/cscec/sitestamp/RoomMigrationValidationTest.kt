package com.cscec.sitestamp

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.cscec.sitestamp.data.AppDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.SQLiteMode

/**
 * 实测：v1 数据库经 Room 真实升级路径（databaseBuilder → onUpgrade → onValidateSchema）打开，
 * 验证 MIGRATION_1_2 与当前实体/Schema 校验是否通过。
 *
 * 与 MigrationTest 的区别：MigrationTest 直接调用 MIGRATION_1_2.migrate(db)，
 * 不经过 RoomOpenHelper 的 schema 校验；本测试走真实 Room 打开链路。
 */
@RunWith(RobolectricTestRunner::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RoomMigrationValidationTest {

    private lateinit var context: Context
    private var room: AppDatabase? = null

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.deleteDatabase(DB_NAME)
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(DB_NAME)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(V1_PROJECTS)
                        db.execSQL(V1_TEMPLATES)
                        db.execSQL(V1_TEMPLATE_FIELDS)
                        db.execSQL(V1_PHOTO_RECORDS)
                    }

                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()
        )
        val db = helper.writableDatabase
        db.execSQL(
            "INSERT INTO projects (id,name,company,logoPath,isDefault,createdAt) " +
                "VALUES (1,'博物馆项目','中建国际乌兹公司',NULL,1,1762700000000)"
        )
        db.execSQL(
            "INSERT INTO templates (id,projectId,name,layoutConfig,styleConfig,isDefault,sortOrder) " +
                "VALUES (1,1,'三段式','{}','{}',1,0)"
        )
        db.execSQL(
            "INSERT INTO template_fields (id,templateId,fieldKey,label,defaultValue,fieldType,options,isVisible,sortOrder) " +
                "VALUES (1,1,'area','施工区域',NULL,'select','4A,4B',1,0)"
        )
        db.execSQL(
            "INSERT INTO template_fields (id,templateId,fieldKey,label,defaultValue,fieldType,options,isVisible,sortOrder) " +
                "VALUES (2,1,'item','检查事项',NULL,'text',NULL,1,1)"
        )
        db.execSQL(
            "INSERT INTO photo_records (id,projectId,templateId,originalUri,watermarkedUri,capturedAt,latitude,longitude,accuracy,fieldSnapshot) " +
                "VALUES (1,1,1,'/dcim/a.jpg','/dcim/a_wm.jpg',1762700000000,41.2995,69.2401,5.0,'{}')"
        )
        db.close()
        helper.close()
    }

    @After
    fun tearDown() {
        room?.close()
        room = null
        context.deleteDatabase(DB_NAME)
    }

    @Test
    fun v1DatabaseOpensThroughRoomWithMigration1To2() {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
            .addMigrations(AppDatabase.MIGRATION_1_2)
            .allowMainThreadQueries()
            .build()
        room = db

        // 这一行触发真实打开链路：RoomOpenHelper.onOpen → checkIdentity → onValidateSchema
        val sql = db.openHelper.writableDatabase

        sql.query("SELECT COUNT(*) FROM template_fields").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(2, c.getInt(0))
        }
        sql.query("SELECT name FROM projects WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("博物馆项目", c.getString(0))
        }
        sql.query("SELECT isFixed, contractKey FROM template_fields WHERE id = 1").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(0, c.getInt(0))
            assertTrue(c.isNull(1))
        }
        println("ROOM_MIGRATION_VALIDATION_PASSED")
    }

    @Test
    fun withoutMigrationRoomFailsOnV1Database() {
        // 负向对照：证明本测试确实经过 Room 的迁移/校验链，而不是静默通过
        val db = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
            .allowMainThreadQueries()
            .build()
        room = db
        try {
            db.openHelper.writableDatabase
            fail("expected IllegalStateException when migration is not provided")
        } catch (e: IllegalStateException) {
            assertTrue(
                "unexpected message: ${e.message}",
                e.message?.contains("migration", ignoreCase = true) == true
            )
        }
    }

    @Test
    fun incompleteMigrationFailsRoomSchemaValidation() {
        // 负向对照 2：只补一列的坏迁移必须被 Room 的 schema 校验拦下，
        // 证明上面的正向用例确实走了 onValidateSchema。
        val bad = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE template_fields ADD COLUMN contractKey TEXT")
            }
        }
        val db = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
            .addMigrations(bad)
            .allowMainThreadQueries()
            .build()
        room = db
        try {
            db.openHelper.writableDatabase
            fail("expected schema validation failure for incomplete migration")
        } catch (e: IllegalStateException) {
            assertTrue(
                "unexpected message: ${e.message}",
                e.message?.contains("template_fields", ignoreCase = true) == true
            )
        }
    }

    private companion object {
        const val DB_NAME = "room-migration-validation.db"

        const val V1_PROJECTS =
            "CREATE TABLE IF NOT EXISTS `projects` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`name` TEXT NOT NULL, `company` TEXT NOT NULL, `logoPath` TEXT, " +
                "`isDefault` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL)"

        const val V1_TEMPLATES =
            "CREATE TABLE IF NOT EXISTS `templates` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `projectId` INTEGER NOT NULL, " +
                "`name` TEXT NOT NULL, `layoutConfig` TEXT NOT NULL, `styleConfig` TEXT NOT NULL, " +
                "`isDefault` INTEGER NOT NULL, `sortOrder` INTEGER NOT NULL)"

        const val V1_TEMPLATE_FIELDS =
            "CREATE TABLE IF NOT EXISTS `template_fields` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `templateId` INTEGER NOT NULL, " +
                "`fieldKey` TEXT NOT NULL, `label` TEXT NOT NULL, `defaultValue` TEXT, " +
                "`fieldType` TEXT NOT NULL, `options` TEXT, `isVisible` INTEGER NOT NULL, " +
                "`sortOrder` INTEGER NOT NULL)"

        const val V1_PHOTO_RECORDS =
            "CREATE TABLE IF NOT EXISTS `photo_records` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `projectId` INTEGER NOT NULL, " +
                "`templateId` INTEGER NOT NULL, `originalUri` TEXT NOT NULL, " +
                "`watermarkedUri` TEXT NOT NULL, `capturedAt` INTEGER NOT NULL, " +
                "`latitude` REAL, `longitude` REAL, `accuracy` REAL, `fieldSnapshot` TEXT NOT NULL)"
    }
}
