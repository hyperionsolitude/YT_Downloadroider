package com.ytmusicdl.app

import android.content.Context
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.edit
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject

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

    private data class PresentFile(
        val name: String,
        val canonicalBase: String,
        val titleTokens: Set<String>,
        val artistTokens: Set<String>,
        val artistCompact: String,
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

    fun fileNameOf(
        context: Context,
        videoId: String,
    ): String? {
        val entries = readEntries(context)
        return entries[keyOf(videoId, DownloadMode.AUDIO)]?.fileName
            ?: entries[keyOf(videoId, DownloadMode.VIDEO)]?.fileName
            ?: entries[videoId]?.fileName
    }

    /**
     * Drops entries whose files no longer exist anywhere in the current destination.
     * Called once when the UI starts so deleted test downloads do not linger as
     * phantom "downloaded" entries. A failed/empty scan never rewrites history.
     */
    @Synchronized
    fun pruneMissing(context: Context) {
        runCatching {
            val allNames = allNamesInDestination(context)
            if (allNames.isEmpty()) {
                Log.d(TAG, "Skipping history cleanup: destination scan returned no files")
                return
            }
            val keys = allNames.map { canonicalName(it) }.toSet()
            val entries = readEntries(context)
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
        val presentNames =
            runCatching { namesInDestination(context, folder, mode) }
                .getOrDefault(emptySet())
        if (presentNames.isEmpty()) {
            Log.d(TAG, "Destination folder '$folder' has no files; nothing can be recognized")
            return emptySet()
        }

        // Canonical keys absorb naming drift between separate metadata fetches:
        // HTML entities, Unicode composition, separators and letter case.
        val presentByKey = presentNames.associateBy { canonicalName(it) }
        val presentFiles = presentNames.map { presentFile(it) }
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
                    presentByKey[canonicalName(entry.fileName)]
                }
            if (actual != null && modeMatchesFile(mode, actual)) {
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
                val match = findNameMatch(presentFiles, expected, titleOnly, claimed, mode)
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
    ): String? {
        val candidates = presentFiles.filter { it.name !in claimed && modeMatchesFile(mode, it.name) }
        return candidates.firstOrNull { it.canonicalBase == expected }?.name
            ?: candidates.firstOrNull { titleOnly.isNotBlank() && it.canonicalBase == titleOnly }?.name
            ?: candidates.firstOrNull { matchesPrefix(it.canonicalBase, expected, titleOnly) }?.name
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
     * fetch than the playlist (extra featured artists, missing "(feat. ...)" and so
     * on). It only accepts a unique best candidate with a clear margin.
     */
    private fun matchBySimilarity(
        presentFiles: List<PresentFile>,
        tracks: List<Track>,
        claimed: Set<String>,
        mode: DownloadMode,
    ): List<Pair<Track, String>> {
        val available = presentFiles.filter { it.name !in claimed && modeMatchesFile(mode, it.name) }
        if (tracks.isEmpty() || available.isEmpty()) return emptyList()

        val proposals =
            tracks.mapNotNull { track ->
                val titleTokens = tokensOf(track.title)
                val artistTokens = tokensOf(track.artist)
                val artistCompact = compactOf(track.artist)
                val scored =
                    available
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
                val top = scored.first()
                val margin = top.score - (scored.getOrNull(1)?.score ?: 0.0)
                if (isConfidentMatch(top, margin, track.title)) {
                    MatchProposal(track, top.file.name, top.score)
                } else {
                    null
                }
            }

        val taken = mutableSetOf<String>()
        val matches = mutableListOf<Pair<Track, String>>()
        proposals.sortedByDescending { it.score }.forEach { proposal ->
            if (taken.add(proposal.fileName)) matches += proposal.track to proposal.fileName
        }
        return matches
    }

    private fun isConfidentMatch(
        candidate: ScoredFile,
        margin: Double,
        trackTitle: String,
    ): Boolean =
        isConfidentNameMatch(
            score = candidate.score,
            titleScore = candidate.titleScore,
            artistScore = candidate.artistScore,
            margin = margin,
            trackTitle = trackTitle,
        )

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
    ): Boolean {
        if (titleScore < FUZZY_MIN_TITLE_SCORE) return false
        if (margin < FUZZY_MIN_MARGIN) return false
        val titleTokens = tokensOf(trackTitle)
        val distinctive = titleTokens.size >= 2 || trackTitle.length >= 10
        if (titleScore >= 0.999 && distinctive) return true
        if (score < FUZZY_MIN_SCORE) return false
        return artistScore >= FUZZY_ARTIST_HINT
    }

    private fun presentFile(name: String): PresentFile {
        val base = fileBaseName(name)
        val artist = if (base.contains(ARTIST_SEPARATOR)) base.substringBeforeLast(ARTIST_SEPARATOR) else ""
        val title = if (base.contains(ARTIST_SEPARATOR)) base.substringAfterLast(ARTIST_SEPARATOR) else base
        return PresentFile(
            name = name,
            canonicalBase = canonicalName(base),
            titleTokens = tokensOf(title),
            artistTokens = tokensOf(artist),
            artistCompact = compactOf(artist),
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
        context.contentResolver
            .query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.Files.FileColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                val column = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) cursor.getString(column)?.let { names += it }
            }
        return names
    }

    private fun namesInDestination(
        context: Context,
        folder: String?,
        mode: DownloadMode,
    ): Set<String> {
        val tree = DownloadSettings.treeUri(context)
        if (tree != null) {
            val root = DocumentFile.fromTreeUri(context, tree) ?: return emptySet()
            val dir = if (folder == null) root else root.findFile(folder)?.takeIf { it.isDirectory } ?: return emptySet()
            return dir.listFiles().mapNotNull { it.name }.toSet()
        }

        val names = mutableSetOf<String>()
        val root = if (mode == DownloadMode.VIDEO) "Movies" else DownloadSettings.DEFAULT_ROOT
        val relativePath = if (folder == null) "$root/" else "$root/$folder/"
        val projection = arrayOf(MediaStore.Files.FileColumns.DISPLAY_NAME)
        val selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ?"
        val args = arrayOf(relativePath)
        context.contentResolver
            .query(
                MediaStore.Files.getContentUri("external"),
                projection,
                selection,
                args,
                null,
            )?.use { cursor ->
                val column = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    cursor.getString(column)?.let { names += it }
                }
            }
        return names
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
