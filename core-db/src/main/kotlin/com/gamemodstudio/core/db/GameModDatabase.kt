package com.gamemodstudio.core.db

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import com.gamemodstudio.core.model.EventCommandType
import com.gamemodstudio.core.model.EventNode
import com.gamemodstudio.core.model.GameEngine
import com.gamemodstudio.core.model.GameProject
import com.gamemodstudio.core.model.GameValueRecord
import com.gamemodstudio.core.model.GlossaryTerm
import com.gamemodstudio.core.model.ProjectSourceType
import com.gamemodstudio.core.model.TranslationEntry
import com.gamemodstudio.core.model.TranslationStatus
import com.gamemodstudio.core.model.ValueDataType
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "projects")
data class ProjectEntity(
    @PrimaryKey val id: String,
    val name: String,
    val engine: String,
    val sourceType: String,
    val sourcePath: String,
    val internalWorkspacePath: String,
    val totalEntries: Int,
    val translatedEntries: Int,
    val moddedValues: Int,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "event_nodes",
    indices = [Index(value = ["projectId", "sourceFile", "eventId"])]
)
data class EventNodeEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val sourceFile: String,
    val mapOrSectionName: String,
    val eventId: Int,
    val eventName: String,
    val pageIndex: Int,
    val commandIndex: Int,
    val commandCode: Int,
    val commandType: String,
    val rawSummary: String
)

@Entity(
    tableName = "translation_entries",
    indices = [
        Index(value = ["projectId", "status"]),
        Index(value = ["projectId", "sourceFile"]),
        Index(value = ["projectId", "originalText"])
    ]
)
data class TranslationEntryEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val eventNodeId: String?,
    val sourceFile: String,
    val jsonOrBinaryPath: String,
    val speaker: String?,
    val originalText: String,
    val translatedText: String?,
    val status: String
)

/**
 * Full-Text Search virtual table for sub-10ms search across 100,000+ game dialogue lines.
 */
@Fts4(contentEntity = TranslationEntryEntity::class)
@Entity(tableName = "translation_entries_fts")
data class TranslationEntryFtsEntity(
    val speaker: String?,
    val originalText: String,
    val translatedText: String?
)

@Entity(
    tableName = "game_values",
    indices = [Index(value = ["projectId", "category", "displayName"])]
)
data class GameValueEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val category: String,
    val sourceFile: String,
    val pathKey: String,
    val displayName: String,
    val dataType: String,
    val originalValue: String,
    val moddedValue: String?
)

@Entity(
    tableName = "glossary_terms",
    indices = [Index(value = ["projectId", "sourceTerm"], unique = true)]
)
data class GlossaryTermEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val sourceTerm: String,
    val targetTerm: String,
    val category: String,
    val note: String?
)

object FtsQuerySanitizer {
    /**
     * Escapes SQLite FTS4 operators (`"`, `*`, `-`, `\`, `[`, `]`, `:`, `(` , `)`)
     * so user searches like `\C[1]` or `Map001.json` execute safely without SQL errors.
     */
    fun toSafeMatchQuery(raw: String): String {
        val tokens = raw.trim()
            .split(Regex("""\s+"""))
            .map { it.replace(Regex("""["*\-\\()\[\]:^]"""), " ").trim() }
            .filter { it.isNotEmpty() }
            .flatMap { it.split(Regex("""\s+""")) }
            .filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return ""
        return tokens.joinToString(" ") { "\"$it\"*" }
    }
}

@Dao
interface ProjectDao {
    @Query("SELECT * FROM projects ORDER BY updatedAtEpochMs DESC")
    fun observeProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM projects WHERE id = :projectId LIMIT 1")
    suspend fun getProjectById(projectId: String): ProjectEntity?

    @Upsert
    suspend fun upsertProject(project: ProjectEntity)

    @Query(
        """
        UPDATE projects
        SET totalEntries = :totalEntries,
            translatedEntries = :translatedEntries,
            moddedValues = :moddedValues,
            updatedAtEpochMs = :updatedAtEpochMs
        WHERE id = :projectId
        """
    )
    suspend fun updateCounts(
        projectId: String,
        totalEntries: Int,
        translatedEntries: Int,
        moddedValues: Int,
        updatedAtEpochMs: Long
    )

    @Query("DELETE FROM projects WHERE id = :projectId")
    suspend fun deleteProjectById(projectId: String)
}

@Dao
interface TranslationDao {
    @Query(
        """
        SELECT * FROM translation_entries
        WHERE projectId = :projectId
          AND (:statusFilter IS NULL OR status = :statusFilter)
        ORDER BY sourceFile ASC, id ASC
        """
    )
    fun pagingEntries(projectId: String, statusFilter: String?): PagingSource<Int, TranslationEntryEntity>

    @Query(
        """
        SELECT t.* FROM translation_entries t
        JOIN translation_entries_fts fts ON t.rowid = fts.rowid
        WHERE t.projectId = :projectId
          AND (:statusFilter IS NULL OR t.status = :statusFilter)
          AND translation_entries_fts MATCH :ftsQuery
        ORDER BY t.sourceFile ASC, t.id ASC
        """
    )
    fun searchEntries(
        projectId: String,
        ftsQuery: String,
        statusFilter: String?
    ): PagingSource<Int, TranslationEntryEntity>

    @Query("SELECT * FROM translation_entries WHERE projectId = :projectId ORDER BY sourceFile ASC, id ASC")
    suspend fun getAllEntries(projectId: String): List<TranslationEntryEntity>

    @Query(
        """
        SELECT * FROM translation_entries
        WHERE projectId = :projectId AND (translatedText IS NULL OR translatedText = '')
        ORDER BY sourceFile ASC, id ASC
        LIMIT :limit
        """
    )
    suspend fun getUntranslatedBatch(projectId: String, limit: Int): List<TranslationEntryEntity>

    @Query(
        """
        SELECT * FROM translation_entries
        WHERE projectId = :projectId AND (translatedText IS NULL OR translatedText = '')
        ORDER BY sourceFile ASC, id ASC
        """
    )
    suspend fun getAllUntranslatedEntries(projectId: String): List<TranslationEntryEntity>

    @Query("SELECT COUNT(*) FROM translation_entries WHERE projectId = :projectId")
    suspend fun countTotal(projectId: String): Int

    @Query("SELECT COUNT(*) FROM translation_entries WHERE projectId = :projectId AND translatedText IS NOT NULL AND translatedText != ''")
    suspend fun countTranslated(projectId: String): Int

    @Query("UPDATE translation_entries SET translatedText = :translatedText, status = :status WHERE id = :id")
    suspend fun updateTranslation(id: String, translatedText: String?, status: String)

    @Upsert
    suspend fun upsertAll(entries: List<TranslationEntryEntity>)

    @Query("DELETE FROM translation_entries WHERE projectId = :projectId")
    suspend fun deleteForProject(projectId: String)
}

data class ProjectValueCount(
    val projectId: String,
    val totalValues: Int
)

@Dao
interface ModValueDao {
    @Query(
        """
        SELECT * FROM game_values
        WHERE projectId = :projectId
          AND (:category IS NULL OR category = :category)
          AND (:query IS NULL OR :query = '' OR displayName LIKE '%' || :query || '%' OR pathKey LIKE '%' || :query || '%' OR sourceFile LIKE '%' || :query || '%')
        ORDER BY category ASC, displayName ASC
        """
    )
    fun pagingValues(
        projectId: String,
        category: String?,
        query: String?
    ): PagingSource<Int, GameValueEntity>

    @Query("SELECT DISTINCT category FROM game_values WHERE projectId = :projectId ORDER BY category ASC")
    fun observeCategories(projectId: String): Flow<List<String>>

    @Query("SELECT * FROM event_nodes WHERE projectId = :projectId ORDER BY sourceFile ASC, eventId ASC, pageIndex ASC, commandIndex ASC")
    fun observeEventsForProject(projectId: String): Flow<List<EventNodeEntity>>

    @Query("SELECT * FROM event_nodes WHERE projectId = :projectId AND sourceFile = :sourceFile ORDER BY eventId, pageIndex, commandIndex")
    fun observeEventsForFile(projectId: String, sourceFile: String): Flow<List<EventNodeEntity>>

    @Query("SELECT * FROM game_values WHERE projectId = :projectId")
    suspend fun getAllValues(projectId: String): List<GameValueEntity>

    @Query("SELECT * FROM game_values WHERE projectId = :projectId ORDER BY category ASC, displayName ASC LIMIT 1500")
    fun observeTopValues(projectId: String): Flow<List<GameValueEntity>>

    @Query("SELECT COUNT(*) FROM game_values WHERE projectId = :projectId AND moddedValue IS NOT NULL AND moddedValue != originalValue")
    suspend fun countModded(projectId: String): Int

    @Query("SELECT COUNT(*) FROM game_values WHERE projectId = :projectId")
    suspend fun countTotalValues(projectId: String): Int

    @Query("SELECT projectId, COUNT(*) AS totalValues FROM game_values GROUP BY projectId")
    fun observeTotalValueCounts(): Flow<List<ProjectValueCount>>

    @Query("SELECT COUNT(*) FROM event_nodes WHERE projectId = :projectId")
    suspend fun countTotalEvents(projectId: String): Int

    @Query("UPDATE game_values SET moddedValue = :moddedValue WHERE id = :id")
    suspend fun updateModdedValue(id: String, moddedValue: String?)

    @Query("UPDATE game_values SET displayName = :displayName WHERE id = :id")
    suspend fun updateDisplayName(id: String, displayName: String)

    @Query("UPDATE game_values SET moddedValue = NULL WHERE projectId = :projectId")
    suspend fun resetAllModdedValues(projectId: String)

    @Upsert
    suspend fun upsertValues(values: List<GameValueEntity>)

    @Upsert
    suspend fun upsertEvents(events: List<EventNodeEntity>)

    @Query("DELETE FROM game_values WHERE projectId = :projectId")
    suspend fun deleteValuesForProject(projectId: String)

    @Query("DELETE FROM event_nodes WHERE projectId = :projectId")
    suspend fun deleteEventsForProject(projectId: String)
}

@Dao
interface GlossaryDao {
    @Query("SELECT * FROM glossary_terms WHERE projectId = :projectId ORDER BY sourceTerm ASC")
    fun observeGlossary(projectId: String): Flow<List<GlossaryTermEntity>>

    @Query("SELECT * FROM glossary_terms WHERE projectId = :projectId ORDER BY sourceTerm ASC")
    suspend fun getAllTerms(projectId: String): List<GlossaryTermEntity>

    @Upsert
    suspend fun upsertTerm(term: GlossaryTermEntity)

    @Query("DELETE FROM glossary_terms WHERE id = :id")
    suspend fun deleteTermById(id: String)

    @Query("DELETE FROM glossary_terms WHERE projectId = :projectId")
    suspend fun deleteForProject(projectId: String)
}

@Database(
    entities = [
        ProjectEntity::class,
        EventNodeEntity::class,
        TranslationEntryEntity::class,
        TranslationEntryFtsEntity::class,
        GameValueEntity::class,
        GlossaryTermEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class GameModDatabase : RoomDatabase() {
    abstract fun projectDao(): ProjectDao
    abstract fun translationDao(): TranslationDao
    abstract fun modValueDao(): ModValueDao
    abstract fun glossaryDao(): GlossaryDao

    companion object {
        @Volatile
        private var INSTANCE: GameModDatabase? = null

        fun getInstance(context: Context): GameModDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    GameModDatabase::class.java,
                    "gamemodstudio.db"
                ).fallbackToDestructiveMigration().build().also { INSTANCE = it }
            }
        }
    }
}

// ---- Entity <-> Domain Mappers ----

fun ProjectEntity.toDomain() = GameProject(
    id = id,
    name = name,
    engine = runCatching { GameEngine.valueOf(engine) }.getOrDefault(GameEngine.UNKNOWN),
    sourceType = runCatching { ProjectSourceType.valueOf(sourceType) }.getOrDefault(ProjectSourceType.PC_FOLDER),
    sourcePath = sourcePath,
    internalWorkspacePath = internalWorkspacePath,
    totalEntries = totalEntries,
    translatedEntries = translatedEntries,
    moddedValues = moddedValues,
    createdAtEpochMs = createdAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs
)

fun GameProject.toEntity() = ProjectEntity(
    id = id,
    name = name,
    engine = engine.name,
    sourceType = sourceType.name,
    sourcePath = sourcePath,
    internalWorkspacePath = internalWorkspacePath,
    totalEntries = totalEntries,
    translatedEntries = translatedEntries,
    moddedValues = moddedValues,
    createdAtEpochMs = createdAtEpochMs,
    updatedAtEpochMs = updatedAtEpochMs
)

fun EventNodeEntity.toDomain() = EventNode(
    id = id,
    projectId = projectId,
    sourceFile = sourceFile,
    mapOrSectionName = mapOrSectionName,
    eventId = eventId,
    eventName = eventName,
    pageIndex = pageIndex,
    commandIndex = commandIndex,
    commandCode = commandCode,
    commandType = runCatching { EventCommandType.valueOf(commandType) }.getOrDefault(EventCommandType.OTHER),
    rawSummary = rawSummary
)

fun EventNode.toEntity() = EventNodeEntity(
    id = id,
    projectId = projectId,
    sourceFile = sourceFile,
    mapOrSectionName = mapOrSectionName,
    eventId = eventId,
    eventName = eventName,
    pageIndex = pageIndex,
    commandIndex = commandIndex,
    commandCode = commandCode,
    commandType = commandType.name,
    rawSummary = rawSummary
)

fun TranslationEntryEntity.toDomain() = TranslationEntry(
    id = id,
    projectId = projectId,
    eventNodeId = eventNodeId,
    sourceFile = sourceFile,
    jsonOrBinaryPath = jsonOrBinaryPath,
    speaker = speaker,
    originalText = originalText,
    translatedText = translatedText,
    status = runCatching { TranslationStatus.valueOf(status) }.getOrDefault(TranslationStatus.UNTRANSLATED)
)

fun TranslationEntry.toEntity() = TranslationEntryEntity(
    id = id,
    projectId = projectId,
    eventNodeId = eventNodeId,
    sourceFile = sourceFile,
    jsonOrBinaryPath = jsonOrBinaryPath,
    speaker = speaker,
    originalText = originalText,
    translatedText = translatedText,
    status = status.name
)

fun GameValueEntity.toDomain() = GameValueRecord(
    id = id,
    projectId = projectId,
    category = category,
    sourceFile = sourceFile,
    pathKey = pathKey,
    displayName = displayName,
    dataType = runCatching { ValueDataType.valueOf(dataType) }.getOrDefault(ValueDataType.INT),
    originalValue = originalValue,
    moddedValue = moddedValue
)

fun GameValueRecord.toEntity() = GameValueEntity(
    id = id,
    projectId = projectId,
    category = category,
    sourceFile = sourceFile,
    pathKey = pathKey,
    displayName = displayName,
    dataType = dataType.name,
    originalValue = originalValue,
    moddedValue = moddedValue
)

fun GlossaryTermEntity.toDomain() = GlossaryTerm(
    id = id,
    projectId = projectId,
    sourceTerm = sourceTerm,
    targetTerm = targetTerm,
    category = category,
    note = note
)

fun GlossaryTerm.toEntity() = GlossaryTermEntity(
    id = id,
    projectId = projectId,
    sourceTerm = sourceTerm,
    targetTerm = targetTerm,
    category = category,
    note = note
)
