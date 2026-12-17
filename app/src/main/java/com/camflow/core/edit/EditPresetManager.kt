package com.camflow.core.edit

import com.camflow.core.data.db.PhotoDao
import com.camflow.core.data.db.PresetDao
import com.camflow.core.data.db.PresetEntity
import com.camflow.core.data.db.PresetType
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Manages imported `.xmp` and `.cube` presets (Room `PresetDao` + internal `presetsDir`),
 * bounded LRU LUT caching, and atomic Copy-Paste / Reset Edit recipe persistence on `PhotoDao`.
 */
class EditPresetManager(
    private val presetDao: PresetDao,
    private val photoDao: PhotoDao,
    private val presetsDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
    private val lutCacheMutex = Mutex()
    private var cacheEpoch: Long = 0L
    private val lutCache = object : LinkedHashMap<Long, CubeLut3D>(
        MAX_CACHED_LUTS + 1,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CubeLut3D>?): Boolean =
            size > MAX_CACHED_LUTS
    }

    suspend fun importXmpPreset(
        name: String,
        sourceFile: File,
    ): Result<PresetEntity> = withContext(ioDispatcher) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Preset name must not be blank"))
        }

        val parsedTone = XmpBasicParser.parseFile(sourceFile).getOrElse { err ->
            return@withContext Result.failure(err)
        }

        val createdAt = nowMillis()
        val destFile = copyFileAtomically(sourceFile, prefix = "xmp_$createdAt", extension = "xmp")
            .getOrElse { err -> return@withContext Result.failure(err) }

        val entity = PresetEntity(
            name = trimmedName,
            type = PresetType.XMP_BASIC,
            filePath = destFile.absolutePath,
            parsedParamsJson = EditRecipeCodec.encodeToneParams(parsedTone),
            createdAtMillis = createdAt,
        )

        var inserted = false
        return@withContext try {
            val insertedId = presetDao.insert(entity)
            inserted = true
            Result.success(entity.copy(id = insertedId))
        } catch (ce: CancellationException) {
            if (!inserted) runCatching { destFile.delete() }
            throw ce
        } catch (t: Throwable) {
            if (!inserted) runCatching { destFile.delete() }
            Result.failure(t)
        }
    }

    suspend fun importCubeLutPreset(
        name: String,
        sourceFile: File,
    ): Result<PresetEntity> = withContext(ioDispatcher) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Preset name must not be blank"))
        }

        val parsedLut = CubeLutParser.parseFile(sourceFile).getOrElse { err ->
            return@withContext Result.failure(err)
        }

        val createdAt = nowMillis()
        val destFile = copyFileAtomically(sourceFile, prefix = "lut_$createdAt", extension = "cube")
            .getOrElse { err -> return@withContext Result.failure(err) }

        val metadataJson = EditRecipeCodec.encodeCubeLutMetadata(
            title = parsedLut.title.ifBlank { trimmedName },
            size = parsedLut.size,
            domainMin = parsedLut.domainMin,
            domainMax = parsedLut.domainMax,
        )

        val entity = PresetEntity(
            name = trimmedName,
            type = PresetType.CUBE_LUT,
            filePath = destFile.absolutePath,
            parsedParamsJson = metadataJson,
            createdAtMillis = createdAt,
        )

        var inserted = false
        val insertedId = try {
            presetDao.insert(entity).also { inserted = true }
        } catch (ce: CancellationException) {
            if (!inserted) runCatching { destFile.delete() }
            throw ce
        } catch (t: Throwable) {
            if (!inserted) runCatching { destFile.delete() }
            return@withContext Result.failure(t)
        }

        lutCacheMutex.withLock {
            lutCache[insertedId] = parsedLut
        }
        Result.success(entity.copy(id = insertedId))
    }

    suspend fun deletePreset(presetId: Long): Boolean = withContext(ioDispatcher) {
        val existing = presetDao.getById(presetId) ?: return@withContext false

        // DB-first delete so UI/DB never points at a deleted file
        val deletedRows = presetDao.deleteById(presetId)
        if (deletedRows <= 0) return@withContext false

        lutCacheMutex.withLock {
            lutCache.remove(presetId)
            cacheEpoch++
        }

        val candidate = File(existing.filePath)
        if (isStrictlyInsidePresetsDir(candidate) && candidate.exists() && candidate.isFile) {
            candidate.delete()
        }
        true
    }

    fun observePresets(): Flow<List<PresetEntity>> = presetDao.observeAll()

    suspend fun getAllPresets(): List<PresetEntity> = withContext(ioDispatcher) {
        presetDao.getAll()
    }

    suspend fun getPresetById(presetId: Long): PresetEntity? = withContext(ioDispatcher) {
        presetDao.getById(presetId)
    }

    suspend fun loadCubeLut(presetId: Long): CubeLut3D? {
        val snapshotEpoch = lutCacheMutex.withLock {
            lutCache[presetId]?.let { return it }
            cacheEpoch
        }

        val loaded = withContext(ioDispatcher) {
            val preset = presetDao.getById(presetId) ?: return@withContext null
            if (preset.type != PresetType.CUBE_LUT) return@withContext null
            CubeLutParser.parseFile(File(preset.filePath)).getOrNull()
        } ?: return null

        lutCacheMutex.withLock {
            if (cacheEpoch == snapshotEpoch) {
                lutCache[presetId] = loaded
            }
        }
        return loaded
    }

    suspend fun applyRecipeToPhoto(
        photoId: Long,
        recipe: EditRecipe,
    ): Boolean = withContext(ioDispatcher) {
        val encoded = encodeOrNullForIdentity(recipe)
        photoDao.updateEditRecipe(photoId = photoId, editRecipeJson = encoded) > 0
    }

    suspend fun copyEditRecipe(sourcePhotoId: Long): Result<EditRecipe> = withContext(ioDispatcher) {
        val source = photoDao.getById(sourcePhotoId)
            ?: return@withContext Result.failure(NoSuchElementException("Photo not found: $sourcePhotoId"))
        EditRecipeCodec.decode(source.editRecipeJson)
    }

    suspend fun pasteEditRecipe(
        recipe: EditRecipe,
        targetPhotoIds: List<Long>,
    ): Int = withContext(ioDispatcher) {
        val distinctIds = targetPhotoIds.distinct()
        if (distinctIds.isEmpty()) return@withContext 0
        val encoded = encodeOrNullForIdentity(recipe)
        var totalUpdated = 0
        for (chunk in distinctIds.chunked(SQLITE_BIND_CHUNK_SIZE)) {
            totalUpdated += photoDao.updateEditRecipeBatch(photoIds = chunk, editRecipeJson = encoded)
        }
        totalUpdated
    }

    suspend fun copyAndPasteEdit(
        sourcePhotoId: Long,
        targetPhotoIds: List<Long>,
    ): Result<Int> = withContext(ioDispatcher) {
        val recipe = copyEditRecipe(sourcePhotoId).getOrElse { err ->
            return@withContext Result.failure(err)
        }
        Result.success(pasteEditRecipe(recipe = recipe, targetPhotoIds = targetPhotoIds))
    }

    suspend fun resetEdit(photoIds: List<Long>): Int = withContext(ioDispatcher) {
        val distinctIds = photoIds.distinct()
        if (distinctIds.isEmpty()) return@withContext 0
        var totalUpdated = 0
        for (chunk in distinctIds.chunked(SQLITE_BIND_CHUNK_SIZE)) {
            totalUpdated += photoDao.updateEditRecipeBatch(photoIds = chunk, editRecipeJson = null)
        }
        totalUpdated
    }

    private fun encodeOrNullForIdentity(recipe: EditRecipe): String? {
        val normalized = recipe.normalized()
        return if (normalized.isIdentity) null else EditRecipeCodec.encode(normalized)
    }

    private fun copyFileAtomically(
        sourceFile: File,
        prefix: String,
        extension: String,
    ): Result<File> = runCatching {
        if (!presetsDir.exists() && !presetsDir.mkdirs() && !presetsDir.isDirectory) {
            throw IllegalStateException("Failed to create presets directory: ${presetsDir.absolutePath}")
        }
        val uniqueSuffix = UUID.randomUUID().toString().replace("-", "").take(8)
        val targetFile = File(presetsDir, "${prefix}_${uniqueSuffix}.$extension")
        val tempFile = File(presetsDir, "${targetFile.name}.tmp")
        try {
            FileInputStream(sourceFile).use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output, bufferSize = 16_384)
                    output.fd.sync()
                }
            }
            if (!tempFile.renameTo(targetFile)) {
                if (targetFile.exists() && targetFile.delete() && tempFile.renameTo(targetFile)) {
                    return@runCatching targetFile
                }
                throw IllegalStateException("Atomic rename failed for preset file ${targetFile.name}")
            }
            targetFile
        } catch (t: Throwable) {
            runCatching { tempFile.delete() }
            throw t
        }
    }

    private fun isStrictlyInsidePresetsDir(candidate: File): Boolean = runCatching {
        val canonicalRoot = presetsDir.canonicalPath.trimEnd(File.separatorChar) + File.separatorChar
        val canonicalTarget = candidate.canonicalPath
        canonicalTarget.startsWith(canonicalRoot)
    }.getOrDefault(false)

    companion object {
        const val MAX_CACHED_LUTS: Int = 4
        const val SQLITE_BIND_CHUNK_SIZE: Int = 500
    }
}
