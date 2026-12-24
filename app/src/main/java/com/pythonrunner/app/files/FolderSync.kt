package com.pythonrunner.app.files

import java.io.File
import java.security.MessageDigest

/** Files that differ in the shared folder since the last sync, as paths relative to the bot folder. */
data class SyncChanges(
    val added: List<String>,
    val modified: List<String>,
    val removed: List<String>,
    /** Content hash of each added/modified file as the user saw it; anything else is not imported. */
    val hashes: Map<String, String> = emptyMap(),
) {
    val isEmpty: Boolean get() = added.isEmpty() && modified.isEmpty() && removed.isEmpty()
}

/**
 * Keeps a shared copy of the private bot folder that other apps and a PC can see.
 *
 * The private folder is what runs. Changes made in the shared folder are never trusted
 * automatically: [pendingImports] lists them and only [importChanges] (after the user
 * confirms) brings them in. [export] never overwrites or re-creates anything the user
 * changed or deleted in the shared folder, and secret-looking files are never shared.
 * The manifest records the content hash of every file as of the last sync.
 */
class FolderSync(
    private val privateDir: File,
    private val sharedDir: File,
    private val manifestFile: File,
) {
    /**
     * True when the shared folder is gone although files were synced to it before (deleted on a PC,
     * say). That is never read as "delete every file": nothing is offered or re-created until [recreate].
     */
    val isSharedMissing: Boolean
        get() = synchronized(LOCK) { !sharedDir.isDirectory && readManifest().isNotEmpty() }

    fun pendingImports(): SyncChanges {
        synchronized(LOCK) {
            if (isSharedMissing) return SyncChanges(emptyList(), emptyList(), emptyList())
            val manifest = readManifest()
            val sharedFiles = files(sharedDir)
            val added = mutableListOf<String>()
            val modified = mutableListOf<String>()
            val hashes = HashMap<String, String>()
            for ((path, file) in sharedFiles) {
                val known = manifest[path]
                val current = hash(file)
                when {
                    known == null -> added += path
                    current != known -> modified += path
                    else -> continue
                }
                hashes[path] = current
            }
            val removed = manifest.keys.filter { it !in sharedFiles }
            return SyncChanges(added.sorted(), modified.sorted(), removed.sorted(), hashes)
        }
    }

    /**
     * Brings the confirmed changes into the private folder. A file is only imported if its content
     * still matches what the user confirmed; the others are returned (they stay pending).
     */
    fun importChanges(changes: SyncChanges, beforeChange: (File, String) -> Unit = { _, _ -> }): List<String> {
        synchronized(LOCK) {
            withdrawSecrets()
            val manifest = readManifest().toMutableMap()
            val skipped = mutableListOf<String>()
            val staging = File(manifestFile.parentFile, manifestFile.name + ".import")
            for (path in changes.added + changes.modified) {
                val source = resolveUnder(sharedDir, path)
                val target = resolveUnder(privateDir, path)
                val expected = changes.hashes[path]
                if (source == null || target == null || expected == null || !source.isFile) {
                    skipped += path
                    continue
                }
                // Hash the private copy itself, so a swap after confirmation cannot slip through.
                source.copyTo(staging, overwrite = true)
                if (hash(staging) != expected) {
                    staging.delete()
                    skipped += path
                    continue
                }
                // What is about to be replaced goes to the caller (the recycle bin) first.
                if (target.isFile) runCatching { beforeChange(target, path) }
                staging.copyTo(target, overwrite = true)
                staging.delete()
                manifest[path] = expected
            }
            for (path in changes.removed) {
                val target = resolveUnder(privateDir, path) ?: continue
                if (target.isFile) runCatching { beforeChange(target, path) }
                target.delete()
                manifest.remove(path)
            }
            writeManifest(manifest)
            return skipped
        }
    }

    fun export() {
        synchronized(LOCK) {
            if (isSharedMissing) return
            withdrawSecrets()
            val manifest = readManifest().toMutableMap()
            val privateFiles = files(privateDir)
            for ((path, file) in privateFiles) {
                val target = File(sharedDir, path)
                val known = manifest[path]
                when {
                    // Never synced: share it unless something else already sits there.
                    known == null -> if (!target.exists()) {
                        file.copyTo(target, overwrite = false)
                        manifest[path] = hash(file)
                    }
                    // Deleted in shared by the user: leave it deleted (it is a pending removal).
                    !target.exists() -> Unit
                    // Unchanged in shared since the last sync: safe to update with the app's version.
                    hash(target) == known -> {
                        val current = hash(file)
                        if (current != known) {
                            file.copyTo(target, overwrite = true)
                            manifest[path] = current
                        }
                    }
                    // Edited in shared: keep the user's version (it is a pending import).
                    else -> Unit
                }
            }
            // The bot deleted (or moved) a file: drop the shared copy if nobody edited it there.
            val emptied = mutableSetOf<File>()
            for (path in manifest.keys.toList() - privateFiles.keys) {
                val target = File(sharedDir, path)
                // Gone on both sides: nothing left to tell anyone about.
                if (!target.exists()) manifest.remove(path)
                if (target.isFile && hash(target) == manifest[path]) {
                    target.delete()
                    manifest.remove(path)
                    target.parentFile?.let { emptied += it }
                }
            }
            // Folders left with nothing in them go too (a moved or deleted folder); one holding anything stays.
            for (start in emptied) {
                var dir: File? = start
                while (dir != null && dir != sharedDir && dir.path.startsWith(sharedDir.path) && dir.list()?.isEmpty() == true) {
                    dir.delete()
                    dir = dir.parentFile
                }
            }
            writeManifest(manifest)
        }
    }

    /**
     * Copies the given bot files to the shared folder as they are now, even over shared edits not yet
     * brought in: an import the user just chose wins, or the next check would offer the old shared
     * content back over it. Secrets and unsafe paths are skipped.
     */
    fun exportForced(paths: Collection<String>) {
        synchronized(LOCK) {
            // A half-written folder would list every other file as deleted; wait for recreate().
            if (isSharedMissing) return
            withdrawSecrets()
            val manifest = readManifest().toMutableMap()
            for (path in paths) {
                if (isSecret(path.substringAfterLast('/'))) continue
                val source = resolveUnder(privateDir, path) ?: continue
                val target = resolveUnder(sharedDir, path) ?: continue
                if (!source.isFile) continue
                target.parentFile?.mkdirs()
                source.copyTo(target, overwrite = true)
                manifest[path] = hash(source)
            }
            writeManifest(manifest)
        }
    }

    /**
     * Drops what was synced, first when a bot is deleted: files vanishing from the bot afterwards are
     * never read as "the bot deleted these", so the shared folder keeps every file.
     */
    fun forget() {
        synchronized(LOCK) { manifestFile.delete() }
    }

    /** Writes the shared folder again from the bot's files (the 「フォルダを作り直す」 button). */
    fun recreate() {
        synchronized(LOCK) {
            writeManifest(emptyMap())
            export()
        }
    }

    /**
     * Records [paths] as already in sync where the bot's file and the shared one have the same content:
     * a folder adopted as a bot starts with nothing to bring in.
     */
    fun markSynced(paths: Collection<String>) {
        synchronized(LOCK) {
            withdrawSecrets()
            val manifest = readManifest().toMutableMap()
            for (path in paths) {
                if (isSecret(path.substringAfterLast('/'))) continue
                val source = resolveUnder(privateDir, path) ?: continue
                val target = resolveUnder(sharedDir, path) ?: continue
                if (!source.isFile || !target.isFile) continue
                val h = hash(source)
                if (hash(target) == h) manifest[path] = h
            }
            writeManifest(manifest)
        }
    }

    /** The shared-folder changes not brought in yet at or under any of [paths] (for the files screen's guard). */
    fun pendingUnder(paths: Collection<String>): List<String> {
        val changes = pendingImports()
        return (changes.added + changes.modified + changes.removed)
            .filter { changed -> paths.any { changed == it || changed.startsWith("$it/") } }
            .sorted()
    }

    /** Where the shared folder stands, for the bot's card. Changes the person declined read as in sync. */
    fun state(declined: SyncChanges?): SharedState {
        synchronized(LOCK) {
            if (isSharedMissing) return SharedState.Missing
            val changes = pendingImports()
            return if (changes.isEmpty || changes == declined) SharedState.InSync else SharedState.Changed(changes)
        }
    }

    /** A cheap mark of the shared folder (names, sizes, times; no content read) to notice changes. */
    fun fingerprint(): String =
        files(sharedDir).entries.sortedBy { it.key }
            .joinToString("\n") { (path, file) -> "$path\t${file.length()}\t${file.lastModified()}" }
            .hashCode().toString()

    private fun files(dir: File): Map<String, File> =
        dir.walkTopDown()
            // Caches, version control and virtual environments are never shared, offered or brought in.
            .onEnter { it == dir || it.name !in BotImporter.SKIPPED_FOLDERS }
            .filter { it.isFile && !isSecret(it.name) }
            .associateBy { it.relativeTo(dir).invariantSeparatorsPath }
            .filterKeys { isSafePath(it) && !BotImporter.isSkipped(it) }

    /**
     * Files an earlier version of the app shared that count as secret today: their shared copies go (unless
     * changed there) and they are no longer tracked. The bot's own files are not touched.
     */
    private fun withdrawSecrets() {
        val all = readWholeManifest()
        val secrets = all.filterKeys { isSecret(it.substringAfterLast('/')) }
        if (secrets.isEmpty()) return
        for ((path, known) in secrets) {
            val target = resolveUnder(sharedDir, path) ?: continue
            if (target.isFile && hash(target) == known) target.delete()
        }
        writeManifest(all - secrets.keys)
    }

    /** What is in sync. Secrets are never part of it, or their absence would read as "deleted in shared". */
    private fun readManifest(): Map<String, String> =
        readWholeManifest().filterKeys { !isSecret(it.substringAfterLast('/')) }

    private fun readWholeManifest(): Map<String, String> =
        if (!manifestFile.isFile) emptyMap()
        else manifestFile.readLines().mapNotNull { line ->
            val tab = line.indexOf('\t')
            if (tab < 0) null else line.substring(tab + 1) to line.substring(0, tab)
        }.filter { isSafePath(it.first) }.toMap()

    private fun writeManifest(manifest: Map<String, String>) {
        manifestFile.parentFile?.mkdirs()
        manifestFile.writeText(manifest.entries.joinToString("") { (path, h) -> "$h\t$path\n" })
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** [path] under [base], or null if it would escape it. */
    private fun resolveUnder(base: File, path: String): File? {
        if (!isSafePath(path)) return null
        val file = File(base, path)
        val root = base.canonicalPath + File.separator
        return file.takeIf { it.canonicalPath.startsWith(root) }
    }

    companion object {
        /**
         * Every FolderSync shares one manifest: an export on screen resume and an import's forced export
         * must not each write back a manifest read before the other's change.
         */
        private val LOCK = Any()

        /** A relative path that stays inside the bot folder and fits on one manifest line. */
        fun isSafePath(path: String): Boolean =
            path.isNotEmpty() && !path.startsWith("/") && path.none { it in UNSAFE_CHARS } &&
                path.split('/').none { it.isEmpty() || it == ".." || it == "." }


        /** Never copied to or from the shared folder, where other apps can read. */
        fun isSecret(name: String): Boolean {
            // .env itself is shared on purpose: the user keeps the bot's token with its folder, so a
            // folder brought from a PC brings it along (the risk was explained and accepted).
            if (name == ".env") return false
            val lower = name.lowercase()
            // Examples of a .env hold names, not values.
            if (lower in setOf(".env.example", ".env.sample", ".env.template")) return false
            return lower == ".env" || lower.startsWith(".env.") ||
                SECRET_EXTENSIONS.any { lower.endsWith(it) } ||
                DATABASE_SIDE_FILES.any { it in lower } ||
                SECRET_WORDS.any { it in lower }
        }

        private val UNSAFE_CHARS = setOf('\n', '\r', '\t', '\\')

        private val SECRET_EXTENSIONS = listOf(
            ".session", ".session-journal", ".pem", ".key", ".p12", ".pfx", ".db", ".sqlite", ".sqlite3",
        )
        /** bot.db-wal, bot.db-shm, bot.sqlite3-journal: they hold rows of the database itself. */
        private val DATABASE_SIDE_FILES = listOf(".db-", ".sqlite-", ".sqlite3-")
        private val SECRET_WORDS = listOf("secret", "token", "credential", "password")
    }
}
