package com.ps4smartcheat.core.cheat

import com.ps4smartcheat.platform.exists
import com.ps4smartcheat.platform.readText
import com.ps4smartcheat.platform.fileSystem
import com.ps4smartcheat.core.util.sibling
import okio.Path
import com.ps4smartcheat.platform.currentTimeMillis
import com.ps4smartcheat.platform.ioDispatcher
import com.ps4smartcheat.platform.randomId
import kotlin.concurrent.Volatile
import com.ps4smartcheat.core.util.AtomicFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class ImportResult(val added: Int, val replaced: Int, val skipped: List<String>)

/**
 * Persistent cheat library stored as a single JSON file (the same format used for export).
 * Writes are atomic: data is written to a temp file and renamed over the old one.
 */
class CheatRepository(
    private val file: Path,
    private val io: CoroutineDispatcher = ioDispatcher,
    private val clock: () -> Long = ::currentTimeMillis,
    private val idGenerator: () -> String = { randomId() },
) {
    private val _profiles = MutableStateFlow<List<CheatProfile>>(emptyList())
    val profiles: StateFlow<List<CheatProfile>> = _profiles.asStateFlow()
    private val mutex = Mutex()
    private var loaded = false

    /** Non-null if the stored file could not be read; the broken file was preserved next to it. */
    @Volatile var loadError: String? = null
        private set

    suspend fun load() = mutex.withLock { loadLocked() }

    private suspend fun loadLocked() {
        withContext(io) {
            loaded = true
            if (!file.exists()) { _profiles.value = emptyList(); return@withContext }
            try {
                _profiles.value = CheatJson.decode(file.readText()).profiles
                loadError = null
            } catch (e: Exception) {
                val backup = file.sibling(file.name + ".corrupt-" + clock())
                fileSystem.copy(file, backup)
                loadError = "Cheat library could not be read (${e.message}). A copy was saved as ${backup.name}."
                _profiles.value = emptyList()
            }
        }
    }

    fun newId(): String = idGenerator()

    fun profile(id: String): CheatProfile? = _profiles.value.firstOrNull { it.id == id }

    /** Profiles for one game (title/version/process); other games are never mixed in. */
    fun profilesForGame(titleId: String?, gameVersion: String?, processName: String): List<CheatProfile> =
        _profiles.value.filter {
            it.processName == processName && it.titleId == titleId && (gameVersion == null || it.gameVersion == gameVersion)
        }

    suspend fun createProfile(name: String, titleId: String?, gameVersion: String?, processName: String): CheatProfile {
        val now = clock()
        val p = CheatProfile(
            id = idGenerator(), name = name.trim(), titleId = titleId?.trim()?.ifBlank { null },
            gameVersion = gameVersion?.trim()?.ifBlank { null }, processName = processName,
            createdAtMillis = now, updatedAtMillis = now,
        )
        mutate { it + p }
        return p
    }

    suspend fun updateProfile(profile: CheatProfile) = mutate { list ->
        require(list.any { it.id == profile.id }) { "Unknown profile ${profile.id}" }
        list.map { if (it.id == profile.id) profile.copy(updatedAtMillis = clock()) else it }
    }

    suspend fun deleteProfile(id: String) = mutate { list -> list.filterNot { it.id == id } }

    /**
     * Creates a profile that already contains [entry], in one atomic write: a failure leaves neither an empty profile
     * nor a half-saved cheat behind.
     */
    suspend fun createProfileWithCheat(name: String, titleId: String?, gameVersion: String?, processName: String, entry: CheatEntry): CheatProfile =
        createProfileWithCheats(name, titleId, gameVersion, processName, listOf(entry))

    /** Like [createProfileWithCheat] for several entries (e.g. the parts of a code-cave injection), in one write. */
    suspend fun createProfileWithCheats(name: String, titleId: String?, gameVersion: String?, processName: String, entries: List<CheatEntry>): CheatProfile {
        require(name.isNotBlank()) { "Enter a profile name" }
        require(entries.isNotEmpty()) { "Nothing to save" }
        val now = clock()
        val p = CheatProfile(
            id = idGenerator(), name = name.trim(), titleId = titleId?.trim()?.ifBlank { null },
            gameVersion = gameVersion?.trim()?.ifBlank { null }, processName = processName,
            createdAtMillis = now, updatedAtMillis = now, cheats = entries,
        )
        mutate { it + p }
        return p
    }

    /** Adds or replaces [entries] in profile [profileId] in one atomic write (all or nothing), keeping their order. */
    suspend fun upsertCheats(profileId: String, entries: List<CheatEntry>) = mutate { list ->
        require(list.any { it.id == profileId }) { "Unknown profile $profileId" }
        list.map { p ->
            if (p.id != profileId) p
            else {
                val byId = entries.associateBy { it.id }
                val kept = p.cheats.map { byId[it.id] ?: it }
                p.copy(cheats = kept + entries.filter { e -> p.cheats.none { it.id == e.id } }, updatedAtMillis = clock())
            }
        }
    }

    /**
     * Removes the entries [removeIds] and adds [entries] to profile [profileId] in one atomic write — used when a
     * cheat made of several parts (a code-cave injection) is saved again under the same name, so that the old parts
     * never stay next to the new ones.
     */
    suspend fun replaceCheats(profileId: String, removeIds: Set<String>, entries: List<CheatEntry>) = mutate { list ->
        require(list.any { it.id == profileId }) { "Unknown profile $profileId" }
        list.map { p ->
            if (p.id != profileId) p
            else p.copy(cheats = p.cheats.filterNot { it.id in removeIds } + entries, updatedAtMillis = clock())
        }
    }

    /**
     * Reads the library file back from storage and checks that [cheatId] is in profile [profileId] and that the whole
     * file still passes validation (a file that fails it would be set aside at the next start). Does not change state.
     */
    suspend fun verifyStored(profileId: String, cheatId: String): Boolean = verifyStored(profileId, listOf(cheatId))

    /** [verifyStored] for several entries: true only when all of them are in the stored file. */
    suspend fun verifyStored(profileId: String, cheatIds: List<String>): Boolean = mutex.withLock {
        withContext(io) {
            try {
                val stored = CheatJson.decode(file.readText()).profiles.firstOrNull { it.id == profileId }?.cheats?.map { it.id }?.toSet()
                stored != null && cheatIds.all { it in stored }
            } catch (e: Exception) {
                false
            }
        }
    }

    suspend fun upsertCheat(profileId: String, entry: CheatEntry) = mutate { list ->
        require(list.any { it.id == profileId }) { "Unknown profile $profileId" }
        list.map { p ->
            if (p.id != profileId) p
            else {
                val exists = p.cheats.any { it.id == entry.id }
                p.copy(
                    cheats = if (exists) p.cheats.map { if (it.id == entry.id) entry else it } else p.cheats + entry,
                    updatedAtMillis = clock(),
                )
            }
        }
    }

    suspend fun deleteCheat(profileId: String, cheatId: String) = mutate { list ->
        list.map { p -> if (p.id == profileId) p.copy(cheats = p.cheats.filterNot { it.id == cheatId }, updatedAtMillis = clock()) else p }
    }

    fun exportJson(profileIds: Collection<String>? = null): String {
        val sel = _profiles.value.filter { profileIds == null || it.id in profileIds }
        return CheatJson.encodeProfiles(sel)
    }

    /** Imports profiles. Same id → replaced; otherwise added. Invalid files throw [CheatFormatException]. */
    suspend fun importJson(text: String): ImportResult {
        val incoming = CheatJson.decode(text).profiles
        var added = 0
        var replaced = 0
        mutate { list ->
            val byId = list.associateBy { it.id }.toMutableMap()
            val order = list.map { it.id }.toMutableList()
            for (p in incoming) {
                if (byId.containsKey(p.id)) replaced++ else { added++; order += p.id }
                byId[p.id] = p
            }
            order.map { byId.getValue(it) }
        }
        return ImportResult(added, replaced, emptyList())
    }

    /**
     * Applies [transform] and persists the result before publishing it: if writing fails, the in-memory state is
     * unchanged and the exception reaches the caller. A save right after app start waits for the stored library to
     * be loaded first instead of overwriting it.
     */
    private suspend fun mutate(transform: (List<CheatProfile>) -> List<CheatProfile>) = mutex.withLock {
        if (!loaded) loadLocked()
        val next = transform(_profiles.value)
        CheatJson.validate(CheatLibraryFile(profiles = next)) // never write a file that would fail to load
        withContext(io) { persist(next) }
        _profiles.value = next
    }

    private fun persist(profiles: List<CheatProfile>) = AtomicFiles.writeText(file, CheatJson.encodeProfiles(profiles))
}
