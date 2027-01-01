package com.ermao.library.shared.modules.offline

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One connection per app. Non-suspending blocks keep network and file checks outside a transaction. */
internal class CatalogDatabase(private val path: String) {
    private val lock = Mutex()
    private var connection: SQLiteConnection? = null
    private var closed = false

    suspend fun <T> read(block: SQLiteConnection.() -> T): T = withContext(Dispatchers.IO) {
        lock.withLock {
            check(!closed) { "Catalog is closed" }
            val db = connection ?: open().also { connection = it }
            db.block()
        }
    }

    suspend fun <T> write(block: SQLiteConnection.() -> T): T = read { atomic(block) }

    suspend fun close() = lock.withLock {
        closed = true
        connection?.close()
        connection = null
    }

    private fun open(): SQLiteConnection {
        val db = BundledSQLiteDriver().open(path)
        try {
            db.execSQL("PRAGMA journal_mode=WAL")
            val version = db.rows("PRAGMA user_version") { getInt(0) }.single()
            if (version < 2) db.atomic {
                if (version == 0) schema.forEach { execSQL(it) }
                execSQL("ALTER TABLE resource ADD COLUMN source TEXT")
                execSQL("CREATE INDEX resource_source ON resource(owner,book,source)")
                execSQL(
                    """CREATE TABLE node(owner TEXT NOT NULL, book TEXT NOT NULL, id TEXT NOT NULL,
                        parent TEXT, payload TEXT NOT NULL, PRIMARY KEY(owner,book,id))""",
                )
                execSQL("CREATE INDEX node_children ON node(owner,book,parent)")
                execSQL("UPDATE sync SET scope='reload-tree'")
                execSQL("PRAGMA user_version=2")
            }
            if (version < 3) db.atomic {
                execSQL("ALTER TABLE shelf ADD COLUMN smart INTEGER NOT NULL DEFAULT 0")
                execSQL("CREATE TABLE shelf_sync(owner TEXT PRIMARY KEY,revision INTEGER NOT NULL)")
                execSQL("""CREATE TABLE incoming_member(
                    owner TEXT NOT NULL, shelf TEXT NOT NULL, book TEXT NOT NULL, ordinal INTEGER NOT NULL,
                    PRIMARY KEY(owner,shelf,book))""")
                execSQL("""CREATE VIEW effective_member AS
                    SELECT m.owner,m.shelf,m.book,m.ordinal FROM member m
                    LEFT JOIN membership_edit e ON e.owner=m.owner AND e.shelf=m.shelf AND e.book=m.book
                    WHERE e.selected IS NULL OR e.selected=1
                    UNION ALL
                    SELECT e.owner,e.shelf,e.book,9223372036854775807 FROM membership_edit e
                    WHERE e.selected=1 AND NOT EXISTS (
                        SELECT 1 FROM member m WHERE m.owner=e.owner AND m.shelf=e.shelf AND m.book=e.book
                    )""")
                execSQL("UPDATE sync SET shelvesDirty=1")
                execSQL("PRAGMA user_version=3")
            }
            if (version < 4) db.atomic {
                execSQL("CREATE TABLE preference(owner TEXT PRIMARY KEY, downloads TEXT NOT NULL)")
                execSQL("PRAGMA user_version=4")
            }
            if (version < 5) db.atomic {
                execSQL("ALTER TABLE reading ADD COLUMN mutation TEXT")
                execSQL("ALTER TABLE reading ADD COLUMN prepared INTEGER NOT NULL DEFAULT 0")
                execSQL("PRAGMA user_version=5")
            }
            if (version < 6) db.atomic {
                execSQL("""CREATE TABLE kept_shelf(
                    owner TEXT NOT NULL, shelf TEXT NOT NULL, PRIMARY KEY(owner,shelf))""")
                execSQL("""CREATE TABLE shelf_choice(
                    owner TEXT NOT NULL, resource TEXT NOT NULL, requested INTEGER NOT NULL,
                    PRIMARY KEY(owner,resource))""")
                execSQL("PRAGMA user_version=6")
            }
            if (version < 7) db.atomic {
                execSQL("ALTER TABLE sync ADD COLUMN succeeded INTEGER NOT NULL DEFAULT 0")
                execSQL("PRAGMA user_version=7")
            }
            return db
        } catch (failure: Throwable) {
            db.close()
            throw failure
        }
    }
}

private fun <T> SQLiteConnection.atomic(block: SQLiteConnection.() -> T): T {
    execSQL("BEGIN IMMEDIATE")
    try {
        val result = block()
        execSQL("COMMIT")
        return result
    } catch (error: Throwable) {
        execSQL("ROLLBACK")
        throw error
    }
}

private fun SQLiteStatement.bind(values: Array<out Any?>) {
    values.forEachIndexed { index, value ->
        val pos = index + 1
        when (value) {
            null -> bindNull(pos)
            is String -> bindText(pos, value)
            is Long -> bindLong(pos, value)
            is Int -> bindInt(pos, value)
            is Double -> bindDouble(pos, value)
            is Boolean -> bindInt(pos, if (value) 1 else 0)
            is ByteArray -> bindBlob(pos, value)
            else -> error("Unsupported catalog parameter")
        }
    }
}

internal fun SQLiteConnection.runSql(sql: String, vararg args: Any?) {
    prepare(sql).use {
        it.bind(args)
        it.step()
    }
}

internal fun <T> SQLiteConnection.rows(
    sql: String,
    vararg args: Any?,
    read: SQLiteStatement.() -> T,
): List<T> = prepare(sql).use { statement ->
    statement.bind(args)
    buildList {
        while (statement.step()) add(statement.read())
    }
}

internal fun SQLiteStatement.textOrNull(column: Int): String? = if (isNull(column)) null else getText(column)
internal fun SQLiteStatement.longOrNull(column: Int): Long? = if (isNull(column)) null else getLong(column)

// A resource may arrive before its parent in a paged delta. Only joined, authorized rows are shown.
private val schema = listOf(
    """CREATE TABLE sync(
        owner TEXT PRIMARY KEY, scope TEXT NOT NULL, cursor INTEGER NOT NULL,
        boundary INTEGER, ready INTEGER NOT NULL, shelvesDirty INTEGER NOT NULL)""",
    """CREATE TABLE library(
        owner TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, ordinal INTEGER NOT NULL,
        PRIMARY KEY(owner,id))""",
    """CREATE TABLE book(
        owner TEXT NOT NULL, id TEXT NOT NULL, recordKey TEXT, library TEXT NOT NULL,
        title TEXT NOT NULL, author TEXT NOT NULL, search TEXT NOT NULL, added INTEGER NOT NULL,
        seriesIndex REAL, cover TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(owner,id))""",
    "CREATE UNIQUE INDEX book_key ON book(owner,recordKey)",
    "CREATE INDEX book_added ON book(owner,added DESC,id DESC)",
    "CREATE INDEX book_title ON book(owner,title,id)",
    """CREATE TABLE facet(
        owner TEXT NOT NULL, book TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL,
        name TEXT NOT NULL, search TEXT NOT NULL, PRIMARY KEY(owner,book,kind,id))""",
    "CREATE INDEX grouped_books ON facet(owner,kind,id,book)",
    """CREATE TABLE resource(
        owner TEXT NOT NULL, id TEXT NOT NULL, book TEXT NOT NULL, recordKey TEXT, ordinal REAL,
        version TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(owner,id))""",
    "CREATE UNIQUE INDEX resource_key ON resource(owner,recordKey)",
    "CREATE INDEX volumes ON resource(owner,book,ordinal,id)",
    """CREATE TABLE reading(
        owner TEXT NOT NULL, resource TEXT NOT NULL, revision INTEGER NOT NULL,
        progress REAL NOT NULL, completed INTEGER NOT NULL, lastRead INTEGER, chapter TEXT,
        PRIMARY KEY(owner,resource))""",
    "CREATE INDEX last_read ON reading(owner,lastRead DESC)",
    """CREATE TABLE local_reading(
        owner TEXT NOT NULL, resource TEXT NOT NULL, progress REAL NOT NULL, lastRead INTEGER NOT NULL,
        chapter TEXT, PRIMARY KEY(owner,resource))""",
    """CREATE VIEW position AS SELECT r.owner,r.book,r.id,r.ordinal,
        coalesce(l.progress,s.progress,0.0) AS progress,
        CASE WHEN l.resource IS NOT NULL THEN l.progress>=100 ELSE coalesce(s.completed,0) END AS completed,
        coalesce(l.lastRead,s.lastRead) AS lastRead,
        CASE WHEN l.resource IS NOT NULL THEN l.chapter ELSE s.chapter END AS chapter
        FROM resource r LEFT JOIN reading s ON s.owner=r.owner AND s.resource=r.id
        LEFT JOIN local_reading l ON l.owner=r.owner AND l.resource=r.id""",
    """CREATE TABLE book_state(
        owner TEXT NOT NULL, book TEXT NOT NULL, resume TEXT NOT NULL, progress REAL NOT NULL,
        lastRead INTEGER, status TEXT NOT NULL, total INTEGER NOT NULL, PRIMARY KEY(owner,book))""",
    "CREATE INDEX recent ON book_state(owner,lastRead DESC)",
    """CREATE TABLE available(
        owner TEXT NOT NULL, resource TEXT NOT NULL, book TEXT NOT NULL,
        PRIMARY KEY(owner,resource))""",
    "CREATE INDEX available_book ON available(owner,book)",
    """CREATE TABLE cover(
        owner TEXT NOT NULL, path TEXT NOT NULL, mime TEXT, etag TEXT, data BLOB NOT NULL,
        PRIMARY KEY(owner,path))""",
    """CREATE TABLE navigation(
        owner TEXT NOT NULL, resource TEXT NOT NULL, part TEXT NOT NULL, payload TEXT NOT NULL,
        PRIMARY KEY(owner,resource,part))""",
    """CREATE TABLE shelf(
        owner TEXT NOT NULL, id TEXT NOT NULL, ordinal INTEGER NOT NULL, payload TEXT NOT NULL,
        PRIMARY KEY(owner,id))""",
    """CREATE TABLE member(
        owner TEXT NOT NULL, shelf TEXT NOT NULL, book TEXT NOT NULL, ordinal INTEGER NOT NULL,
        PRIMARY KEY(owner,shelf,book))""",
    "CREATE INDEX book_shelf ON member(owner,book)",
    """CREATE TABLE membership_edit(
        owner TEXT NOT NULL, shelf TEXT NOT NULL, book TEXT NOT NULL, selected INTEGER NOT NULL,
        token TEXT NOT NULL, PRIMARY KEY(owner,shelf,book))""",
)
