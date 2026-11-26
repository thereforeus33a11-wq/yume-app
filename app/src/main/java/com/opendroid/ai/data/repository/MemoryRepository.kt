package com.opendroid.ai.data.repository

import com.opendroid.ai.data.db.dao.MemoryDao
import com.opendroid.ai.data.db.dao.TaskHistoryDao
import com.opendroid.ai.data.db.dao.MacroDao
import com.opendroid.ai.data.db.entities.MemoryEntity
import com.opendroid.ai.data.db.entities.TaskHistoryEntity
import com.opendroid.ai.data.db.entities.MacroEntity
import com.opendroid.ai.data.models.Memory
import com.opendroid.ai.data.models.MemoryType
import com.opendroid.ai.data.models.Macro
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.core.memory.ExecutionHistoryPrivacy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MemoryRepository @Inject constructor(
    private val memoryDao: MemoryDao,
    private val taskHistoryDao: TaskHistoryDao,
    private val macroDao: MacroDao
) {
    private val json = Json { ignoreUnknownKeys = true }

    // Memory operations
    val allMemories: Flow<List<Memory>> = memoryDao.getAllMemoriesFlow().map { entities ->
        entities.map { entity ->
            Memory(
                key = entity.key,
                value = entity.value,
                type = MemoryType.valueOf(entity.type),
                timestamp = entity.timestamp
            )
        }
    }

    /**
     * The rows a screen may list: everything but the persona's notebook and what the app
     * keeps beside it under the same prefix. Her notebook is hers. It is not put in front
     * of the owner row by row; what he can do with it he does on the card screen.
     */
    val listedMemories: Flow<List<Memory>> = allMemories.map { rows -> rows.filterNot { isPersonaRow(it.key) } }

    /**
     * Rows of one type, for the assistant's own readers (recall, notes, facts, social).
     * The persona's notebook is left out here, at the source, so that no reader can hand
     * it to the planner, to an action result or to text meant for another person. It is
     * read only through [getMemoriesByKeyPrefix].
     */
    suspend fun getMemoriesByType(type: MemoryType): List<Memory> {
        return memoryDao.getMemoriesByType(type.name).filterNot { isPersonaRow(it.key) }.map { entity ->
            Memory(
                key = entity.key,
                value = entity.value,
                type = MemoryType.valueOf(entity.type),
                timestamp = entity.timestamp
            )
        }
    }

    suspend fun getValidMemoriesByType(type: MemoryType): List<Memory> {
        return memoryDao.getValidMemoriesByType(type.name).filterNot { isPersonaRow(it.key) }.map { entity ->
            Memory(
                key = entity.key,
                value = entity.value,
                type = MemoryType.valueOf(entity.type),
                timestamp = entity.timestamp
            )
        }
    }

    private fun isPersonaRow(key: String): Boolean =
        key.startsWith(com.opendroid.ai.core.persona.PersonaNotes.KEY_PREFIX)

    suspend fun saveMemory(memory: Memory) {
        memoryDao.insertOrUpdateMemory(
            MemoryEntity(
                key = memory.key,
                value = memory.value,
                type = memory.type.name,
                timestamp = memory.timestamp
            )
        )
    }

    suspend fun getMemory(key: String): Memory? {
        val entity = memoryDao.getMemoryByKey(key) ?: return null
        return Memory(
            key = entity.key,
            value = entity.value,
            type = MemoryType.valueOf(entity.type),
            timestamp = entity.timestamp
        )
    }

    suspend fun deleteMemory(key: String) {
        memoryDao.deleteMemory(key)
    }

    /**
     * Wipes one category of the assistant's memory. The persona's notebook is stored in
     * the same table and is left where it is (see [MemoryDao.clearMemoryByType]).
     */
    suspend fun clearMemoryByType(type: MemoryType) {
        memoryDao.clearMemoryByType(type.name)
    }

    suspend fun getMemoriesByKeyPrefix(prefix: String): List<Memory> {
        return memoryDao.getMemoriesByKeyPrefix(prefix).map { entity ->
            Memory(
                key = entity.key,
                value = entity.value,
                type = MemoryType.valueOf(entity.type),
                timestamp = entity.timestamp
            )
        }
    }

    suspend fun deleteExpiredMemories() {
        memoryDao.deleteExpiredMemories()
    }

    // Task History operations
    val taskHistory: Flow<List<TaskHistoryEntity>> = taskHistoryDao.getTaskHistoryFlow()

    suspend fun logTaskExecution(
        stepId: String,
        planId: String,
        description: String,
        actionType: String,
        params: Map<String, String>,
        success: Boolean,
        resultData: String?,
        errorMessage: String?
    ) {
        val safeParams = ExecutionHistoryPrivacy.sanitizeParams(actionType, params)
        val paramsJson = json.encodeToString(safeParams)
        taskHistoryDao.insertHistory(
            TaskHistoryEntity(
                stepId = stepId,
                planId = planId,
                description = ExecutionHistoryPrivacy.sanitizeDescription(actionType, description),
                actionType = actionType,
                paramsJson = paramsJson,
                success = success,
                resultData = resultData?.let(com.opendroid.ai.core.crash.CrashLogRedactor::redact),
                errorMessage = errorMessage?.let(com.opendroid.ai.core.crash.CrashLogRedactor::redact)
            )
        )
    }

    // Macro operations. The Macros tab lists and deletes them (MacroViewModel).
    suspend fun getMacroByName(name: String): Macro? {
        val entity = macroDao.getMacroByName(name) ?: return null
        return mapEntityToMacro(entity)
    }

    suspend fun saveMacro(macro: Macro) {
        val stepsJson = json.encodeToString(macro.steps)
        macroDao.insertMacro(
            MacroEntity(
                id = macro.id,
                name = macro.name,
                trigger = macro.trigger,
                stepsJson = stepsJson,
                isSystem = macro.isSystem,
                isEnabled = macro.isEnabled
            )
        )
    }

    suspend fun clearAllMacros() {
        macroDao.clearAllMacros()
    }

    private fun mapEntityToMacro(entity: MacroEntity): Macro {
        val steps = try {
            json.decodeFromString<List<PlanStep>>(entity.stepsJson)
        } catch (e: Exception) {
            emptyList()
        }
        return Macro(
            id = entity.id,
            name = entity.name,
            trigger = entity.trigger,
            steps = steps,
            isSystem = entity.isSystem,
            isEnabled = entity.isEnabled
        )
    }
}
