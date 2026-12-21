package com.ytmusicdl.app

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.edit
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import java.io.File

/**
 * Remembers which tracks were published successfully and checks whether their
 * files are still present in the current destination, so repeat runs of the
 * same playlist can skip them.
 */
object DownloadHistory {
    private const val TAG = "DownloadHistory"
    private const val PREFS = "download_history"
    private const val KEY_ENTRIES = "entries"
    private const val ARTIST_SEPARATOR = " - "
    private const val FUZZY_TITLE_WEIGHT = 0.7
    private const val FUZZY_ARTIST_WEIGHT = 0.3
    private const val FUZZY_MIN_SCORE = 0.78
    private const val FUZZY_MIN_TITLE_SCORE = 0.85
    private const val FUZZY_MIN_MARGIN = 0.12
    private const val FUZZY_ARTIST_HINT = 0.3

    private val TOKEN_REGEX = Regex("[\\p{L}\\p{N}]+")
    private val NOISE_WORDS =
        setOf(
            "official",
            "video",
            "audio",
            "lyrics",
            "lyric",
            "hd",
            "4k",
            "mv",
            "music",
            "visualizer",
            "visualiser",
            "premiere",
            "performance",
            "feat",
            "ft",
            "featuring",
        )

    private data class Entry(
        val fileName: String,
        val mode: DownloadMode,
    )

    private data class EntryUpdate(
        val videoId: String,
        val fileName: String,
        val mode: DownloadMode,
    )

    private data class PresentMedia(
        val name: String,
        val durationSeconds: Long? = null,
    )

    private data class PresentFile(
        val name: String,
        val canonicalBase: String,
        val titleTokens: Set<String>,
        val artistTokens: Set<String>,
        val artistCompact: String,
        val durationSeconds: Long? = null,
    )

    private data class ScoredFile(
        val score: Double,
        val titleScore: Double,
        val artistScore: Double,
        val file: PresentFile,
    )

    private data class MatchProposal(
        val track: Track,
        val fileName: String,
        val score: Double,
    )

    internal data class NameMatchScore(
        val score: Double,
        val titleScore: Double,
        val artistScore: Double,
    )

    /** One entry per video and mode, so an audio and video copy can coexist. */
    private fun keyOf(
        videoId: String,
        mode: DownloadMode,
    ) = "$videoId:${mode.name}"

    @Synchronized
    fun record(
        context: Context,
        videoId: String,
        fileName: String,
        mode: DownloadMode,
    ) {
        if (videoId.isBlank() || fileName.isBlank()) return
        runCatching {
            val entries = readEntries(context)
            entries[keyOf(videoId, mode)] = Entry(fileName, mode)
            writeEntries(context, entries)
        }.onFailure { Log.w(TAG, "Could not record downloaded file $fileName", it) }
    }

    /** Video id that recorded [fileName] for [mode], if any (used to avoid overwriting other tracks). */
    @Synchronized
    fun ownerOf(
        context: Context,
        fileName: String,
        mode: DownloadMode,
    ): String? =
        readEntries(context)
            .entries
            .firstOrNull { (_, entry) -> entry.mode == mode && entry.fileName == fileName }
            ?.key
            ?.let { key -> key.substringBeforeLast(':', key) }

    /**
     * Content URI of a published file, preferring the current SAF tree and
     * falling back to MediaStore. Null when the file was moved or deleted.
     */
    fun resolveFileUri(
        context: Context,
        videoId: String,
        mode: DownloadMode,
        playlistName: String?,
    ): Uri? {
        val entry = readEntries(context)[keyOf(videoId, mode)] ?: return null
        val tree = DownloadSettings.treeUri(context)
        if (tree != null) {
            val fromTree =
                runCatching {
                    val root = DocumentFile.fromTreeUri(context, tree) ?: return@runCatching null
                    val folderName = DownloadSettings.playlistFolder(playlistName)
                    val folder =
                        if (folderName == null) {
                            root
                        } else {
                            root.findFile(folderName)?.takeIf { it.isDirectory } ?: return@runCatching null
                        }
                    folder.findFile(entry.fileName)?.uri
                }.getOrNull()
            if (fromTree != null) return fromTree
        }

        val collection =
            if (mode == DownloadMode.VIDEO) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            }
        context.contentResolver
            .query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
                arrayOf(entry.fileName),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) return ContentUris.withAppendedId(collection, cursor.getLong(0))
            }
        return null
    }

    /** Stores many discoveries with one preference commit instead of one write per track. */
    @Synchronized
    private fun recordAll(
        context: Context,
        updates: List<EntryUpdate>,
    ) {
        if (updates.isEmpty()) return
        runCatching {
            val entries = readEntries(context)
            updates.forEach { update ->
                entries[keyOf(update.videoId, update.mode)] = Entry(update.fileName, update.mode)
            }
            writeEntries(context, entries)
        }.onFailure { Log.w(TAG, "Could not record ${updates.size} downloaded files", it) }
    }

    /**
     * Drops entries whose files no longer exist anywhere in the current destination.
     * Called once when the UI starts so deleted test downloads do not linger as
     * phantom "downloaded" entries. A failed/empty scan never rewrites history.
     */
    @Synchronized
    fun pruneMissing(context: Context) {
        runCatching {
            // Check the history first: a fresh install has nothing to prune and
            // should not pay for a full destination scan at startup.
            val entries = readEntries(context)
            if (entries.isEmpty()) return
            val allNames = allNamesInDestination(context)
            if (allNames.isEmpty()) {
                Log.d(TAG, "Skipping history cleanup: destination scan returned no files")
                return
            }
            val keys = allNames.map { canonicalName(it) }.toSet()
            val kept =
                entries.filter { (_, entry) ->
                    entry.fileName in allNames || canonicalName(entry.fileName) in keys
                }
            if (kept.size != entries.size) {
                writeEntries(context, kept)
                Log.i(TAG, "Pruned ${entries.size - kept.size} stale history entries")
            }
        }.onFailure { Log.w(TAG, "Could not clean download history", it) }
    }

    /**
     * Video IDs whose files exist in `<destination>/<playlist folder>` right now
     * for the requested [mode]. Uses recorded history first, then exact file names,
     * and finally a conservative similarity pass so files downloaded before the
     * history existed are still recognised after metadata drift.
     */
    fun existingVideoIds(
        context: Context,
        playlistName: String?,
        tracks: List<Track> = emptyList(),
        mode: DownloadMode = DownloadMode.AUDIO,
    ): Set<String> {
        val folder = DownloadSettings.playlistFolder(playlistName)
        val presentMedia =
            runCatching { namesInDestination(context, folder, mode) }
                .getOrDefault(emptyList())
        if (presentMedia.isEmpty()) {
            Log.d(TAG, "Destination folder '$folder' has no files; nothing can be recognized")
            return emptySet()
        }

        // Canonical keys absorb naming drift between separate metadata fetches:
        // HTML entities, Unicode composition, separators and letter case.
        val presentNames = presentMedia.map { it.name }.toSet()
        val presentByKey = presentMedia.associateBy { canonicalName(it.name) }
        val presentFiles = presentMedia.map { presentFile(it) }
        val presentFileByName = presentFiles.associateBy { it.name }
        val trackById = tracks.associateBy { it.videoId }
        val entries = readEntries(context)
        val wanted = tracks.takeIf { it.isNotEmpty() }?.map { it.videoId }?.toSet()
        val downloaded = mutableSetOf<String>()
        val claimed = mutableSetOf<String>()
        entries.forEach { (key, entry) ->
            if (entry.mode != mode) return@forEach
            // New keys are "<videoId>:<MODE>"; plain keys are legacy entries.
            val videoId = key.substringBeforeLast(':', key)
            if (wanted != null && videoId !in wanted) return@forEach
            val actual =
                if (entry.fileName in presentNames) {
                    entry.fileName
                } else {
                    presentByKey[canonicalName(entry.fileName)]?.name
                }
            if (actual != null && modeMatchesFile(mode, actual)) {
                val track = trackById[videoId]
                val pf = presentFileByName[actual]
                if (track != null && pf != null && !isHistoryEntryPlausible(track, pf)) {
                    return@forEach
                }
                downloaded += videoId
                claimed += actual
            }
        }

        val newMatches = mutableListOf<EntryUpdate>()
        val pendingTracks = mutableListOf<Track>()
        if (tracks.isNotEmpty()) {
            tracks.forEach { track ->
                if (track.videoId in downloaded) return@forEach
                val expected = canonicalName(sanitizeFileName("${track.artist} - ${track.title}"))
                val titleOnly = canonicalName(sanitizeFileName(track.title))
                val match = findNameMatch(presentFiles, expected, titleOnly, claimed, mode, track.durationSeconds)
                if (match != null) {
                    downloaded += track.videoId
                    claimed += match
                    newMatches += EntryUpdate(track.videoId, match, mode)
                } else {
                    pendingTracks += track
                }
            }

            matchBySimilarity(presentFiles, pendingTracks, claimed, mode).forEach { (track, fileName) ->
                downloaded += track.videoId
                claimed += fileName
                newMatches += EntryUpdate(track.videoId, fileName, mode)
            }
        }
        // Persist the real file names so later lookups do not depend on naming again.
        recordAll(context, newMatches)
        Log.d(TAG, "folder='$folder' files=${presentNames.size} history=${entries.size} recognized=${downloaded.size}")
        if (pendingTracks.isNotEmpty()) {
            val sample =
                pendingTracks.take(5).joinToString(" || ") { t ->
                    val expected = canonicalName(sanitizeFileName("${t.artist} - ${t.title}"))
                    "${t.title} [${t.durationSeconds}s] -> expected='$expected'"
                }
            Log.d(TAG, "unmatched sample: $sample")
            Log.d(TAG, "present sample: ${presentFiles.take(5).joinToString(" || ") { "${it.name} [${it.durationSeconds}s]" }}")
        }
        return downloaded
    }

    private fun modeMatchesFile(
        mode: DownloadMode,
        fileName: String,
    ): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (mode) {
            DownloadMode.AUDIO -> ext in setOf("m4a", "mp3", "opus", "ogg", "flac", "wav")
            DownloadMode.VIDEO -> ext in setOf("mp4", "webm", "mkv")
        }
    }

    /** Exact full name first, then title-only, then a suffix such as "(Official Video)". */
    private fun findNameMatch(
        presentFiles: List<PresentFile>,
        expected: String,
        titleOnly: String,
        claimed: Set<String>,
        mode: DownloadMode,
        trackDurationSeconds: Long? = null,
    ): String? {
        val candidates =
            presentFiles.filter { it.name !in claimed && modeMatchesFile(mode, it.name) }
        val durationOk = candidates.filter { durationMatches(trackDurationSeconds, it.durationSeconds) }

        fun pick(pool: List<PresentFile>): String? =
            pool.firstOrNull { it.canonicalBase == expected }?.name
                ?: pool.firstOrNull { titleOnly.isNotBlank() && it.canonicalBase == titleOnly }?.name
                ?: pool.firstOrNull { matchesPrefix(it.canonicalBase, expected, titleOnly) }?.name
        return pick(durationOk) ?: pick(candidates)
    }

    internal fun durationMatches(
        trackSeconds: Long?,
        fileSeconds: Long?,
    ): Boolean {
        val t = trackSeconds?.takeIf { it > 0 } ?: return true
        val f = fileSeconds?.takeIf { it > 0 } ?: return true
        val diff = kotlin.math.abs(t - f)
        val tolerance = maxOf(6L, (maxOf(t, f) * 0.12).toLong())
        return diff <= tolerance
    }

    private fun isHistoryEntryPlausible(
        track: Track,
        file: PresentFile,
    ): Boolean {
        val titleTokens = tokensOf(track.title)
        val artistTokens = tokensOf(track.artist)
        val artistCompact = compactOf(track.artist)
        val score =
            nameMatchScore(
                file.titleTokens,
                file.artistTokens,
                file.artistCompact,
                titleTokens,
                artistTokens,
                artistCompact,
            )
        val common = file.titleTokens.count { it in titleTokens }
        val trackCoverage = if (titleTokens.isEmpty()) 1.0 else common.toDouble() / titleTokens.size
        val fileCoverage = if (file.titleTokens.isEmpty()) 1.0 else common.toDouble() / file.titleTokens.size
        val strongTitle = score.titleScore >= 0.999 && trackCoverage >= 0.8 && fileCoverage >= 0.8
        val titleOk = trackCoverage >= 0.5 && fileCoverage >= 0.5

        if (!durationMatches(track.durationSeconds, file.durationSeconds)) {
            // Duration metadata can disagree (different source/tag). Only reject when
            // name evidence is weak.
            return strongTitle && score.artistScore >= FUZZY_ARTIST_HINT
        }
        if (score.artistScore >= FUZZY_ARTIST_HINT) return titleOk || strongTitle
        return titleOk
    }

    private fun matchesPrefix(
        base: String,
        expected: String,
        titleOnly: String,
    ): Boolean =
        base.startsWith("$expected (") ||
            (titleOnly.isNotBlank() && base.startsWith("$titleOnly ("))

    /**
     * Conservative fuzzy pass for files whose names came from a different metadata
     * fetch than the playlist (extra featured artists, missing "(feat. ...)", channel
     * name instead of song artist, etc.). Accepts only a unique best candidate with a
     * clear margin; duration mismatch blocks a candidate when both sides are known.
     */
    private fun matchBySimilarity(
        presentFiles: List<PresentFile>,
        tracks: List<Track>,
        claimed: Set<String>,
        mode: DownloadMode,
    ): List<Pair<Track, String>> {
        val available = presentFiles.filter { it.name !in claimed && modeMatchesFile(mode, it.name) }
        if (tracks.isEmpty() || available.isEmpty()) return emptyList()

        val proposals = mutableListOf<MatchProposal>()
        tracks.forEach { track ->
            val titleTokens = tokensOf(track.title)
            val artistTokens = tokensOf(track.artist)
            val artistCompact = compactOf(track.artist)
            if (titleTokens.isEmpty()) return@forEach

            fun scorePool(pool: List<PresentFile>): List<ScoredFile> =
                pool
                    .map { file ->
                        val score =
                            nameMatchScore(
                                file.titleTokens,
                                file.artistTokens,
                                file.artistCompact,
                                titleTokens,
                                artistTokens,
                                artistCompact,
                            )
                        ScoredFile(score.score, score.titleScore, score.artistScore, file)
                    }.sortedWith(compareByDescending<ScoredFile> { it.score }.thenBy { it.file.name })

            fun bestMatch(pool: List<PresentFile>): ScoredFile? {
                val scored = scorePool(pool)
                val top = scored.firstOrNull() ?: return null
                val margin = top.score - (scored.getOrNull(1)?.score ?: 0.0)
                val titleIdentical = top.file.titleTokens == titleTokens
                return top.takeIf {
                    isConfidentNameMatch(
                        score = top.score,
                        titleScore = top.titleScore,
                        artistScore = top.artistScore,
                        margin = margin,
                        trackTitle = track.title,
                        titleTokensIdentical = titleIdentical,
                    )
                }
            }

            val durationPool = available.filter { durationMatches(track.durationSeconds, it.durationSeconds) }
            val top = bestMatch(durationPool) ?: bestMatch(available) ?: return@forEach
            proposals += MatchProposal(track, top.file.name, top.score)
        }

        val taken = mutableSetOf<String>()
        val matches = mutableListOf<Pair<Track, String>>()
        proposals.sortedByDescending { it.score }.forEach { proposal ->
            if (taken.add(proposal.fileName)) matches += proposal.track to proposal.fileName
        }
        return matches
    }

    /**
     * Accepts either a strong artist match, or an exact distinctive title even when
     * the playlist stored the YouTube channel name instead of the song artist.
     * Ambiguous candidates (small margin) are always rejected.
     */
    internal fun isConfidentNameMatch(
        score: Double,
        titleScore: Double,
        artistScore: Double,
        margin: Double,
        trackTitle: String,
        titleTokensIdentical: Boolean = true,
    ): Boolean {
        if (titleScore < FUZZY_MIN_TITLE_SCORE) return false
        if (margin < FUZZY_MIN_MARGIN) return false
        val titleTokens = tokensOf(trackTitle)
        // Short/common titles (e.g. "NO FEAR", "You") can collide across different songs.
        // Require a more distinctive title before allowing a no-artist title-only match.
        val distinctive =
            titleTokens.size >= 3 ||
                (titleTokens.size >= 2 && trackTitle.length >= 8) ||
                trackTitle.length >= 12
        // Title-only exception is only safe when the title tokens are identical
        // (not just a one-way containment like "Fear" inside "NO FEAR").
        if (titleScore >= 0.999 && distinctive && titleTokensIdentical) return true
        if (score < FUZZY_MIN_SCORE) return false
        return artistScore >= FUZZY_ARTIST_HINT
    }

    private fun presentFile(media: PresentMedia): PresentFile {
        val base = fileBaseName(media.name)
        val artist = if (base.contains(ARTIST_SEPARATOR)) base.substringBeforeLast(ARTIST_SEPARATOR) else ""
        val title = if (base.contains(ARTIST_SEPARATOR)) base.substringAfterLast(ARTIST_SEPARATOR) else base
        return PresentFile(
            name = media.name,
            canonicalBase = canonicalName(base),
            titleTokens = tokensOf(title),
            artistTokens = tokensOf(artist),
            artistCompact = compactOf(artist),
            durationSeconds = media.durationSeconds,
        )
    }

    private fun fileBaseName(name: String): String = name.substringBeforeLast('.', name)

    private fun tokensOf(value: String): Set<String> =
        TOKEN_REGEX
            .findAll(canonicalName(value))
            .map { it.value }
            .filterNot { it in NOISE_WORDS }
            .toSet()

    private fun compactOf(value: String): String = TOKEN_REGEX.findAll(canonicalName(value)).joinToString("") { it.value }

    private fun containment(
        first: Set<String>,
        second: Set<String>,
    ): Double {
        if (first.isEmpty() || second.isEmpty()) return 0.0
        val common = first.count { it in second }
        return common.toDouble() / minOf(first.size, second.size)
    }

    private fun compactScore(
        first: String,
        second: String,
    ): Double {
        if (first.length < 4 || second.length < 4) return 0.0
        return if (first.contains(second) || second.contains(first)) 1.0 else 0.0
    }

    private fun nameMatchScore(
        fileTitleTokens: Set<String>,
        fileArtistTokens: Set<String>,
        fileArtistCompact: String,
        trackTitleTokens: Set<String>,
        trackArtistTokens: Set<String>,
        trackArtistCompact: String,
    ): NameMatchScore {
        val titleScore = containment(fileTitleTokens, trackTitleTokens)
        val artistScore =
            maxOf(
                containment(fileArtistTokens, trackArtistTokens),
                compactScore(fileArtistCompact, trackArtistCompact),
            )
        return NameMatchScore(
            score = titleScore * FUZZY_TITLE_WEIGHT + artistScore * FUZZY_ARTIST_WEIGHT,
            titleScore = titleScore,
            artistScore = artistScore,
        )
    }

    /** Pure scoring helper used by unit tests; the matcher uses cached token sets. */
    internal fun nameMatchScore(
        fileArtist: String,
        fileTitle: String,
        trackArtist: String,
        trackTitle: String,
    ): NameMatchScore =
        nameMatchScore(
            tokensOf(fileTitle),
            tokensOf(fileArtist),
            compactOf(fileArtist),
            tokensOf(trackTitle),
            tokensOf(trackArtist),
            compactOf(trackArtist),
        )

    /** All file names under the current destination tree (used only for cleanup). */
    private fun allNamesInDestination(context: Context): Set<String> {
        val tree = DownloadSettings.treeUri(context)
        if (tree != null) {
            val root = DocumentFile.fromTreeUri(context, tree) ?: return emptySet()
            val names = mutableSetOf<String>()

            fun walk(
                dir: DocumentFile,
                depth: Int,
            ) {
                if (depth > 4) return
                dir.listFiles().forEach { file ->
                    if (file.isDirectory) walk(file, depth + 1) else file.name?.let { names += it }
                }
            }
            walk(root, 0)
            return names
        }

        val names = mutableSetOf<String>()
        val selection = StringBuilder()
        val args = mutableListOf<String>()

        @Suppress("DEPRECATION")
        val storageRoot = Environment.getExternalStorageDirectory().absolutePath
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            mediaRoots().forEach { root ->
                if (selection.isNotEmpty()) selection.append(" OR ")
                selection.append("${MediaStore.Files.FileColumns.RELATIVE_PATH} LIKE ?")
                args += "$root/%"
            }
        } else {
            mediaRoots().forEach { root ->
                if (selection.isNotEmpty()) selection.append(" OR ")
                selection.append("${MediaStore.MediaColumns.DATA} LIKE ?")
                args += "$storageRoot/$root/%"
            }
        }
        context.contentResolver
            .query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.Files.FileColumns.DISPLAY_NAME),
                selection.toString(),
                args.toTypedArray(),
                null,
            )?.use { cursor ->
                val column = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) cursor.getString(column)?.let { names += it }
            }
        return names
    }

    /** Shared-storage media roots the app writes to. */
    private fun mediaRoots(): List<String> = listOf(DownloadSettings.DEFAULT_ROOT, Environment.DIRECTORY_MOVIES)

    private fun namesInDestination(
        context: Context,
        folder: String?,
        mode: DownloadMode,
    ): List<PresentMedia> {
        val tree = DownloadSettings.treeUri(context)
        if (tree != null) {
            val root = DocumentFile.fromTreeUri(context, tree) ?: return emptyList()
            val dir = if (folder == null) root else root.findFile(folder)?.takeIf { it.isDirectory } ?: return emptyList()
            // Skip per-file metadata reads (slow on SAF). Name/history matching is used.
            return dir.listFiles().mapNotNull { file ->
                val name = file.name ?: return@mapNotNull null
                PresentMedia(name = name, durationSeconds = null)
            }
        }

        val items = linkedMapOf<String, Long?>()
        val root = if (mode == DownloadMode.VIDEO) Environment.DIRECTORY_MOVIES else DownloadSettings.DEFAULT_ROOT
        // DURATION is not guaranteed on the files table before Android 10; the
        // parser already tolerates a missing column.
        val projection =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                arrayOf(
                    MediaStore.Files.FileColumns.DISPLAY_NAME,
                    MediaStore.Files.FileColumns.DURATION,
                )
            } else {
                arrayOf(MediaStore.Files.FileColumns.DISPLAY_NAME)
            }
        val resolver = context.contentResolver
        val cursor =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                resolver.query(
                    MediaStore.Files.getContentUri("external"),
                    projection,
                    "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ?",
                    arrayOf(if (folder == null) "$root/" else "$root/$folder/"),
                    null,
                )
            } else {
                // RELATIVE_PATH only exists on Android 10+; older versions filter by path.
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(root), folder.orEmpty())
                // Escape LIKE wildcards so "My_Playlist" cannot match "MyXPlaylist".
                val prefix =
                    "${dir.absolutePath}/"
                        .replace("\\", "\\\\")
                        .replace("%", "\\%")
                        .replace("_", "\\_")
                resolver.query(
                    MediaStore.Files.getContentUri("external"),
                    projection,
                    "${MediaStore.MediaColumns.DATA} LIKE ? ESCAPE '\\'",
                    arrayOf("$prefix%"),
                    null,
                )
            }
        cursor
            ?.use { cursor ->
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val durCol = cursor.getColumnIndex(MediaStore.Files.FileColumns.DURATION)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameCol) ?: continue
                    val durationMs = if (durCol >= 0 && !cursor.isNull(durCol)) cursor.getLong(durCol) else null
                    val seconds = durationMs?.takeIf { it > 0 }?.div(1000)
                    items[name] = seconds ?: items[name]
                }
            }
        return items.map { (name, durationSeconds) -> PresentMedia(name, durationSeconds) }
    }

    private fun readEntries(context: Context): MutableMap<String, Entry> {
        val raw =
            prefs(context).getString(KEY_ENTRIES, null)
                ?: return mutableMapOf()
        return runCatching {
            val json = JSONObject(raw)
            buildMap {
                json.keys().forEach { key ->
                    val value = json.opt(key)
                    val entry =
                        when (value) {
                            is String -> if (value.isNotBlank()) Entry(value, guessMode(value)) else null
                            is JSONObject -> {
                                val f = value.optString("f")
                                val m =
                                    runCatching { DownloadMode.valueOf(value.optString("m")) }
                                        .getOrDefault(guessMode(f))
                                if (f.isNotBlank()) Entry(f, m) else null
                            }
                            else -> null
                        }
                    if (entry != null) put(key, entry)
                }
            }.toMutableMap()
        }.getOrElse { e ->
            Log.w(TAG, "Failed to parse download history; starting fresh", e)
            mutableMapOf()
        }
    }

    private fun guessMode(fileName: String): DownloadMode {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return if (ext in setOf("mp4", "mkv")) DownloadMode.VIDEO else DownloadMode.AUDIO
    }

    private fun writeEntries(
        context: Context,
        entries: Map<String, Entry>,
    ) {
        val json = JSONObject()
        entries.forEach { (id, entry) ->
            json.put(
                id,
                JSONObject().apply {
                    put("f", entry.fileName)
                    put("m", entry.mode.name)
                },
            )
        }
        // Synchronous write: downloads run in parallel, and a kill right after a
        // successful publish must not lose the entry for that track.
        prefs(context).edit(commit = true) {
            putString(KEY_ENTRIES, json.toString())
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
