package com.gamemodstudio.app.data

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.gamemodstudio.core.model.ValueDataType
import com.gamemodstudio.core.parser.UniversalSaveCodec
import java.io.File

/**
 * Android SQLite save database inspector & safe transactional editor.
 * Allows GameModStudio's Universal Save Editor to read and modify numeric/boolean columns
 * inside `.db` / `.sqlite` / `.sqlite3` game save files.
 */
object SqliteSaveCodec {

    private val sqliteHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
    private val priorityHints = listOf(
        "money", "gold", "coin", "cash", "yen", "point", "credit", "gem", "diamond",
        "hp", "mp", "atk", "exp", "level", "affection", "love", "stamina", "unlock", "day"
    )

    fun isSqliteFile(file: File): Boolean {
        if (!file.isFile || file.length() < 100L) return false
        val header = ByteArray(16)
        val read = file.inputStream().use { it.read(header) }
        return read == 16 && header.contentEquals(sqliteHeader)
    }

    fun decodeSqliteFile(dbFile: File): UniversalSaveCodec.DecodedUniversalSave {
        val fields = mutableListOf<UniversalSaveCodec.SaveField>()
        val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        try {
            val tables = mutableListOf<String>()
            db.rawQuery(
                "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata'",
                null
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    tables += cursor.getString(0)
                }
            }

            for (table in tables.take(24)) {
                val safeTable = quoteIdent(table)
                runCatching {
                    db.rawQuery("SELECT rowid, * FROM $safeTable LIMIT 50", null).use { c ->
                        val colNames = c.columnNames
                        while (c.moveToNext() && fields.size < 400) {
                            val rowId = c.getLong(0)
                            for (colIdx in 1 until colNames.size) {
                                val colName = colNames[colIdx]
                                val type = c.getType(colIdx)
                                when (type) {
                                    Cursor.FIELD_TYPE_INTEGER -> {
                                        val v = c.getLong(colIdx)
                                        val label = "$table[#$rowId].$colName"
                                        fields += UniversalSaveCodec.SaveField(
                                            key = "sql:$table:$rowId:$colName:INT",
                                            displayLabel = label,
                                            dataType = ValueDataType.INT,
                                            currentValue = v.toString(),
                                            isHighPriority = isPriority(label)
                                        )
                                    }
                                    Cursor.FIELD_TYPE_FLOAT -> {
                                        val v = c.getDouble(colIdx)
                                        val label = "$table[#$rowId].$colName"
                                        fields += UniversalSaveCodec.SaveField(
                                            key = "sql:$table:$rowId:$colName:DOUBLE",
                                            displayLabel = label,
                                            dataType = ValueDataType.DOUBLE,
                                            currentValue = v.toString(),
                                            isHighPriority = isPriority(label)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            db.close()
        }

        val sorted = fields.sortedWith(
            compareByDescending<UniversalSaveCodec.SaveField> { it.isHighPriority }
                .thenBy { it.displayLabel }
        )
        return UniversalSaveCodec.DecodedUniversalSave(
            format = UniversalSaveCodec.UniversalFormat.SQLITE_TABLE,
            rawText = dbFile.absolutePath,
            fields = sorted
        )
    }

    fun applyEditsToSqliteCopy(sourceDbFile: File, updatedFields: Map<String, String>): ByteArray {
        val workCopy = File(sourceDbFile.parentFile, "${sourceDbFile.name}.edit_${System.currentTimeMillis()}")
        sourceDbFile.copyTo(workCopy, overwrite = true)
        val db = SQLiteDatabase.openDatabase(workCopy.absolutePath, null, SQLiteDatabase.OPEN_READWRITE)
        try {
            db.beginTransaction()
            try {
                for ((key, rawVal) in updatedFields) {
                    if (!key.startsWith("sql:")) continue
                    val parts = key.split(":")
                    if (parts.size < 5) continue
                    val table = parts[1]
                    val rowId = parts[2].toLongOrNull() ?: continue
                    val col = parts[3]
                    val typeTag = parts[4]
                    val cv = ContentValues()
                    when (typeTag) {
                        "INT" -> {
                            val v = rawVal.trim().toLongOrNull()
                                ?: rawVal.trim().toDoubleOrNull()?.toLong()
                                ?: continue
                            cv.put(quoteIdent(col), v)
                        }
                        "DOUBLE" -> {
                            val v = rawVal.trim().toDoubleOrNull() ?: continue
                            cv.put(quoteIdent(col), v)
                        }
                        else -> continue
                    }
                    db.update(quoteIdent(table), cv, "rowid = ?", arrayOf(rowId.toString()))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        } finally {
            db.close()
        }
        val bytes = workCopy.readBytes()
        workCopy.delete()
        return bytes
    }

    private fun quoteIdent(ident: String): String = "\"" + ident.replace("\"", "\"\"") + "\""

    private fun isPriority(label: String): Boolean {
        val low = label.lowercase()
        return priorityHints.any { low.contains(it) }
    }
}
