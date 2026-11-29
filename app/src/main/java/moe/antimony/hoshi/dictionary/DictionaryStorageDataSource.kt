package moe.antimony.hoshi.dictionary

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID
import javax.inject.Inject
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import moe.antimony.hoshi.di.FilesDir
import moe.antimony.hoshi.profiles.ProfileRepository

internal class DictionaryStorageDataSource(
    filesDir: File,
    private val json: Json = defaultJson(),
    private val profileRepository: ProfileRepository? = null,
) {
    @Inject
    constructor(@FilesDir filesDir: File, profileRepository: ProfileRepository) : this(
        filesDir = filesDir,
        json = defaultJson(),
        profileRepository = profileRepository,
    )

    private val dictionariesDir = File(filesDir, "Dictionaries")
    private val configFile: File
        get() = configFile()

    fun loadDictionaries(type: DictionaryType): List<DictionaryInfo> {
        return loadDictionaries(
            type = type,
            config = activeSchemeConfig(),
            unconfiguredDictionariesEnabled = true,
        )
    }

    fun currentConfig(): DictionaryConfig = currentConfig(
        config = activeSchemeConfig(),
        unconfiguredDictionariesEnabled = true,
    )

    fun loadSchemes(): List<DictionaryScheme> = loadSchemeStore().schemes.map { it.toDictionaryScheme() }

    fun loadDictionaries(type: DictionaryType, schemeId: String): List<DictionaryInfo> {
        val scheme = loadSchemeStore().schemes.firstOrNull { it.id == schemeId } ?: return emptyList()
        return loadDictionaries(
            type = type,
            config = scheme.config,
            unconfiguredDictionariesEnabled = false,
        )
    }

    fun activeSchemeId(): String = loadSchemeStore().activeSchemeId

    fun createScheme(name: String): DictionaryScheme {
        val trimmedName = name.trim()
        require(trimmedName.isNotEmpty()) { "Dictionary scheme name must not be blank." }
        val store = loadSchemeStore()
        val activeScheme = store.schemes.first { it.id == store.activeSchemeId }
        val scheme = StoredDictionaryScheme(
            id = UUID.randomUUID().toString(),
            name = trimmedName,
            config = currentConfig(),
            collapsedDictionaries = activeScheme.collapsedDictionaries,
        )
        saveSchemeStore(store.copy(schemes = store.schemes + scheme))
        return scheme.toDictionaryScheme()
    }

    fun renameScheme(id: String, name: String): Boolean {
        val trimmedName = name.trim()
        require(trimmedName.isNotEmpty()) { "Dictionary scheme name must not be blank." }
        val store = loadSchemeStore()
        if (store.schemes.none { it.id == id }) return false
        saveSchemeStore(
            store.copy(
                schemes = store.schemes.map { scheme ->
                    if (scheme.id == id) scheme.copy(name = trimmedName) else scheme
                },
            ),
        )
        return true
    }

    fun deleteScheme(id: String): Boolean {
        val store = loadSchemeStore()
        if (store.schemes.size <= 1 || store.schemes.none { it.id == id }) return false
        val schemes = store.schemes.filterNot { it.id == id }
        val activeSchemeId = store.activeSchemeId.takeIf { it != id } ?: schemes.first().id
        saveSchemeStore(store.copy(activeSchemeId = activeSchemeId, schemes = schemes))
        return true
    }

    fun activateScheme(id: String): Boolean {
        val store = loadSchemeStore()
        if (store.activeSchemeId == id) return false
        require(store.schemes.any { it.id == id }) { "Unknown dictionary scheme: $id" }
        saveSchemeStore(store.copy(activeSchemeId = id))
        return true
    }

    fun updateSchemeCollapsedDictionaries(id: String, collapsedDictionaries: Set<String>): Boolean {
        val store = loadSchemeStore()
        val normalized = collapsedDictionaries.filter { it.isNotBlank() }.toSet()
        val scheme = store.schemes.firstOrNull { it.id == id } ?: return false
        if (scheme.collapsedDictionaries == normalized) return false
        saveSchemeStore(
            store.copy(
                schemes = store.schemes.map { current ->
                    if (current.id == id) current.copy(collapsedDictionaries = normalized) else current
                },
            ),
        )
        return true
    }

    fun removeDictionaryFromSchemeCollapsedDictionaries(title: String): Boolean {
        if (title.isBlank()) return false
        val store = loadSchemeStore()
        val updatedSchemes = store.schemes.map { scheme ->
            scheme.copy(collapsedDictionaries = scheme.collapsedDictionaries - title)
        }
        if (updatedSchemes == store.schemes) return false
        saveSchemeStore(store.copy(schemes = updatedSchemes))
        return true
    }

    fun updatableDictionaries(): List<DictionaryUpdateCandidate> =
        DictionaryType.entries.flatMap { type ->
            loadDictionaries(type)
                .filter { dictionary ->
                    dictionary.index.isUpdatable &&
                        dictionary.index.indexUrl.isNotBlank() &&
                        dictionary.index.downloadUrl.isNotBlank()
                }
                .map { dictionary -> DictionaryUpdateCandidate(dictionary, type) }
        }

    fun configWithDictionaryEnabled(
        type: DictionaryType,
        fileName: String,
        enabled: Boolean,
    ): DictionaryConfig =
        currentConfig().copyForType(type) { entries ->
            entries.map { entry ->
                if (entry.fileName == fileName) {
                    entry.copy(isEnabled = enabled)
                } else {
                    entry
                }
            }
        }

    fun configWithDictionaryMoved(
        type: DictionaryType,
        fromIndex: Int,
        toIndex: Int,
    ): DictionaryConfig =
        currentConfig().copyForType(type) {
            DictionaryManager.moveDictionaries(loadDictionaries(type), fromIndex, toIndex)
        }

    fun configWithDictionaryCategory(
        fileName: String,
        category: DictionaryCategory,
    ): DictionaryConfig =
        currentConfig().copyForType(DictionaryType.Term) { entries ->
            entries.map { entry ->
                if (entry.fileName == fileName) entry.copy(category = category) else entry
            }
        }

    fun configWithImportedDictionaryReplacing(
        type: DictionaryType,
        replacementFileName: String,
        enabled: Boolean,
        order: Int,
        category: DictionaryCategory,
    ): DictionaryConfig =
        currentConfig().copyForType(type) {
            val dictionaries = loadDictionaries(type)
            val replacement = dictionaries.firstOrNull { dictionary ->
                dictionary.path.name == replacementFileName
            } ?: return@copyForType it
            val ordered = dictionaries
                .filterNot { dictionary -> dictionary.path.name == replacementFileName }
                .toMutableList()
            ordered.add(
                order.coerceIn(0, ordered.size),
                replacement.copy(isEnabled = enabled, category = category),
            )
            ordered.mapIndexed { index, dictionary ->
                DictionaryConfig.DictionaryEntry(
                    fileName = dictionary.path.name,
                    isEnabled = if (dictionary.path.name == replacementFileName) enabled else dictionary.isEnabled,
                    order = index,
                    category = dictionary.category,
                )
            }
        }

    fun saveConfigsWithUpdatedDictionaryReplacement(
        type: DictionaryType,
        oldFileName: String,
        replacementFileName: String,
        oldTitle: String,
        replacementTitle: String,
        enabled: Boolean,
        order: Int,
        category: DictionaryCategory,
    ) {
        val profiles = profileRepository?.state?.value?.profiles
        if (profiles == null) {
            val store = loadSchemeStore()
            val updatedSchemes = store.schemes.map { scheme ->
                scheme.copy(
                    config = if (scheme.id == store.activeSchemeId) {
                        configWithImportedDictionaryReplacing(type, replacementFileName, enabled, order, category)
                    } else {
                        scheme.config.withUpdatedDictionaryReplacement(type, oldFileName, replacementFileName)
                    },
                    collapsedDictionaries = scheme.collapsedDictionaries.renamedBy(oldTitle, replacementTitle),
                )
            }
            saveSchemeStore(store.copy(schemes = updatedSchemes))
            return
        }

        profiles.forEach { profile ->
            val store = loadSchemeStore(profile.id)
            val updatedSchemes = store.schemes.map { scheme ->
                scheme.copy(
                    config = scheme.config.withUpdatedDictionaryReplacement(type, oldFileName, replacementFileName),
                    collapsedDictionaries = scheme.collapsedDictionaries.renamedBy(oldTitle, replacementTitle),
                )
            }
            if (updatedSchemes != store.schemes) {
                saveSchemeStore(store.copy(schemes = updatedSchemes), profile.id)
            }
        }
    }

    fun saveConfigFromStorage() {
        val profiles = profileRepository?.state?.value?.profiles
        if (profiles == null) {
            saveConfig(currentConfig())
            return
        }

        val activeProfileId = profileRepository.currentEffectiveProfileId
        profiles.forEach { profile ->
            val store = loadSchemeStore(profile.id)
            val updatedSchemes = store.schemes.map { scheme ->
                scheme.copy(
                    config = currentConfig(
                        config = scheme.config,
                        unconfiguredDictionariesEnabled = profile.id == activeProfileId &&
                            scheme.id == store.activeSchemeId,
                    ),
                )
            }
            saveSchemeStore(store.copy(schemes = updatedSchemes), profile.id)
        }
    }

    fun saveConfig(config: DictionaryConfig) {
        val store = loadSchemeStore()
        saveSchemeStore(
            store.copy(
                schemes = store.schemes.map { scheme ->
                    if (scheme.id == store.activeSchemeId) scheme.copy(config = config) else scheme
                },
            ),
        )
    }

    private fun saveConfig(config: DictionaryConfig, file: File) {
        dictionariesDir.mkdirs()
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(config))
    }

    fun deleteDictionary(type: DictionaryType, fileName: String) {
        File(typeDirectory(type), fileName).deleteRecursively()
    }

    fun hasDictionaryWithIndex(type: DictionaryType, index: DictionaryIndex): Boolean =
        loadDictionaries(type).any { dictionary ->
            dictionary.index.title == index.title
        }

    fun manualImportTarget(type: DictionaryType, imported: ImportedDictionary): File {
        val target = typeDirectory(type).resolve(imported.fileName)
        val installed = storedDictionaries(type)
        val atTarget = installed.firstOrNull { it.path == target }
        if (atTarget?.index?.title == imported.index.title) return target

        val matching = installed.filter { it.index.title == imported.index.title }.minByOrNull { it.path.name }
        if (matching != null) return matching.path
        if (Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw DictionaryImportException(
                DictionaryImportFailureKind.WriteFiles,
                "Dictionary directory ${target.name} does not have a matching index title",
            )
        }
        return target
    }

    fun enabledDictionaryPaths(profileId: String): Map<DictionaryType, List<File>> {
        val config = activeSchemeConfig(profileId)
        return DictionaryType.entries.associateWith { type ->
            DictionaryManager.collectDictionaries(storedDictionaries(type), config.entriesForType(type))
                .filter { it.isEnabled }
                .map { it.path }
        }
    }

    fun typeDirectory(type: DictionaryType): File =
        File(dictionariesDir, type.directoryName)

    fun importRootDirectory(): File = dictionariesDir

    private fun storedDictionaries(type: DictionaryType): List<DictionaryInfo> {
        val directory = typeDirectory(type)
        directory.mkdirs()
        return directory.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dictionaryDir ->
                val index = runCatching {
                    json.decodeFromString<DictionaryIndex>(File(dictionaryDir, "index.json").readText())
                }.getOrNull() ?: return@mapNotNull null
                DictionaryInfo(index = index, path = dictionaryDir)
            }
            .orEmpty()
    }

    private fun currentConfig(
        config: DictionaryConfig,
        unconfiguredDictionariesEnabled: Boolean,
    ): DictionaryConfig = DictionaryConfig(
        termDictionaries = configEntries(
            type = DictionaryType.Term,
            config = config,
            unconfiguredDictionariesEnabled = unconfiguredDictionariesEnabled,
        ),
        frequencyDictionaries = configEntries(
            type = DictionaryType.Frequency,
            config = config,
            unconfiguredDictionariesEnabled = unconfiguredDictionariesEnabled,
        ),
        pitchDictionaries = configEntries(
            type = DictionaryType.Pitch,
            config = config,
            unconfiguredDictionariesEnabled = unconfiguredDictionariesEnabled,
        ),
        kanjiDictionaries = configEntries(
            type = DictionaryType.Kanji,
            config = config,
            unconfiguredDictionariesEnabled = unconfiguredDictionariesEnabled,
        ),
    )

    private fun configEntries(
        type: DictionaryType,
        config: DictionaryConfig,
        unconfiguredDictionariesEnabled: Boolean,
    ): List<DictionaryConfig.DictionaryEntry> =
        loadDictionaries(
            type = type,
            config = config,
            unconfiguredDictionariesEnabled = unconfiguredDictionariesEnabled,
        ).mapIndexed { index, dictionary ->
            DictionaryConfig.DictionaryEntry(
                fileName = dictionary.path.name,
                isEnabled = dictionary.isEnabled,
                order = index,
                category = dictionary.category,
            )
        }

    private fun loadDictionaries(
        type: DictionaryType,
        config: DictionaryConfig,
        unconfiguredDictionariesEnabled: Boolean,
    ): List<DictionaryInfo> {
        val stored = storedDictionaries(type)
        return DictionaryManager.collectDictionaries(
            storedDicts = stored,
            configDicts = config.entriesForType(type),
            unconfiguredDictionariesEnabled = unconfiguredDictionariesEnabled,
        )
    }

    private fun configFile(profileId: String? = null): File =
        if (profileRepository != null) {
            if (profileId == null) {
                profileRepository.dictionaryConfigFile()
            } else {
                profileRepository.dictionaryConfigFile(profileId)
            }
        } else {
            File(dictionariesDir, "config.json")
        }

    private fun schemeFile(profileId: String? = null): File =
        if (profileRepository != null) {
            if (profileId == null) {
                profileRepository.dictionarySchemesFile()
            } else {
                profileRepository.dictionarySchemesFile(profileId)
            }
        } else {
            File(dictionariesDir, "dictionary_schemes.json")
        }

    private fun activeSchemeConfig(profileId: String? = null): DictionaryConfig {
        val store = loadSchemeStore(profileId)
        return store.schemes.first { it.id == store.activeSchemeId }.config
    }

    private fun loadSchemeStore(profileId: String? = null): StoredDictionarySchemeStore {
        val file = schemeFile(profileId)
        val stored = runCatching {
            if (!file.isFile) null else json.decodeFromString<StoredDictionarySchemeStore>(file.readText())
        }.getOrNull()
        return stored?.normalized() ?: StoredDictionarySchemeStore(
            activeSchemeId = DefaultSchemeId,
            schemes = listOf(
                StoredDictionaryScheme(
                    id = DefaultSchemeId,
                    name = DefaultSchemeName,
                    config = loadConfig(configFile(profileId)),
                ),
            ),
        )
    }

    private fun saveSchemeStore(store: StoredDictionarySchemeStore, profileId: String? = null) {
        val normalized = store.normalized()
        val file = schemeFile(profileId)
        file.parentFile?.mkdirs()
        file.writeText(json.encodeToString(StoredDictionarySchemeStore.serializer(), normalized))
        saveConfig(
            config = normalized.schemes.first { it.id == normalized.activeSchemeId }.config,
            file = configFile(profileId),
        )
    }

    private fun loadConfig(file: File = configFile): DictionaryConfig =
        runCatching {
            if (!file.exists()) return EmptyDictionaryConfig
            json.decodeFromString<DictionaryConfig>(file.readText())
        }.getOrDefault(EmptyDictionaryConfig)

    @Serializable
    private data class StoredDictionarySchemeStore(
        val activeSchemeId: String,
        val schemes: List<StoredDictionaryScheme>,
    ) {
        fun normalized(): StoredDictionarySchemeStore {
            val normalizedSchemes = schemes
                .distinctBy { it.id }
                .map { it.copy(name = it.name.trim().ifBlank { DefaultSchemeName }) }
                .ifEmpty {
                    listOf(
                        StoredDictionaryScheme(
                            id = DefaultSchemeId,
                            name = DefaultSchemeName,
                            config = EmptyDictionaryConfig,
                        ),
                    )
                }
            return copy(
                activeSchemeId = activeSchemeId.takeIf { id -> normalizedSchemes.any { it.id == id } }
                    ?: normalizedSchemes.first().id,
                schemes = normalizedSchemes,
            )
        }
    }

    @Serializable
    private data class StoredDictionaryScheme(
        val id: String,
        val name: String,
        val config: DictionaryConfig,
        val collapsedDictionaries: Set<String> = emptySet(),
    )

    private fun StoredDictionaryScheme.toDictionaryScheme(): DictionaryScheme =
        DictionaryScheme(
            id = id,
            name = name,
            collapsedDictionaries = collapsedDictionaries,
        )

    private companion object {
        const val DefaultSchemeId = "default"
        const val DefaultSchemeName = "Default"

        fun defaultJson(): Json = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
        }
    }
}

private val EmptyDictionaryConfig = DictionaryConfig(
    termDictionaries = emptyList(),
    frequencyDictionaries = emptyList(),
    pitchDictionaries = emptyList(),
    kanjiDictionaries = emptyList(),
)

private fun DictionaryConfig.entriesForType(type: DictionaryType): List<DictionaryConfig.DictionaryEntry> =
    when (type) {
        DictionaryType.Term -> termDictionaries
        DictionaryType.Frequency -> frequencyDictionaries
        DictionaryType.Pitch -> pitchDictionaries
        DictionaryType.Kanji -> kanjiDictionaries
    }

private fun DictionaryConfig.copyForType(
    type: DictionaryType,
    transform: (List<DictionaryConfig.DictionaryEntry>) -> List<DictionaryConfig.DictionaryEntry>,
): DictionaryConfig = when (type) {
    DictionaryType.Term -> copy(termDictionaries = transform(termDictionaries))
    DictionaryType.Frequency -> copy(frequencyDictionaries = transform(frequencyDictionaries))
    DictionaryType.Pitch -> copy(pitchDictionaries = transform(pitchDictionaries))
    DictionaryType.Kanji -> copy(kanjiDictionaries = transform(kanjiDictionaries))
}

private fun Set<String>.renamedBy(oldTitle: String, newTitle: String): Set<String> =
    mapTo(mutableSetOf()) { title -> if (title == oldTitle) newTitle else title }

private fun DictionaryConfig.withUpdatedDictionaryReplacement(
    type: DictionaryType,
    oldFileName: String,
    replacementFileName: String,
): DictionaryConfig = copyForType(type) { entries ->
    if (entries.none { it.fileName == oldFileName }) return@copyForType entries
    var replaced = false
    entries.mapNotNull { entry ->
        when {
            entry.fileName == oldFileName && !replaced -> {
                replaced = true
                entry.copy(fileName = replacementFileName)
            }
            entry.fileName == oldFileName -> null
            entry.fileName == replacementFileName -> null
            else -> entry
        }
    }
}
