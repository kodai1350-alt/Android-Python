package com.pythonrunner.app.files

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

/**
 * The files an import brought into a bot, with their content then ("hash<TAB>path" lines). What is not
 * here, or no longer matches, was written on the phone: that is how an update knows the bot's memory.
 */
class ImportRecord(private val file: File) {
    /** Null for a bot from before this record existed. */
    fun read(): Map<String, String>? =
        if (!file.isFile) null
        else file.readLines().mapNotNull { line ->
            val tab = line.indexOf('\t')
            if (tab < 0) null else line.substring(tab + 1) to line.substring(0, tab)
        }.toMap()

    fun write(files: Map<String, String>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(files.entries.joinToString("") { (path, hash) -> "$hash\t$path\n" })
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
    }

    /** Files imported into part of a bot join the record; a bot without one stays without. */
    fun add(files: Map<String, String>) {
        read()?.let { write(it + files) }
    }

    /** The person edited [paths] (Notepad, 反映): still the bot's program, not its memory. */
    fun edited(codeDir: File, paths: Collection<String>) {
        val now = read() ?: return
        val changed = paths.filter { it in now && File(codeDir, it).isFile }
        if (changed.isNotEmpty()) write(now + changed.associateWith { hash(File(codeDir, it)) })
    }

    companion object {
        fun hash(file: File): String {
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
    }
}

/**
 * A file the bot has today: [path] now, [target] where the new version looks for it. [isMemory]: written by
 * the bot, so kept unless the person says otherwise. [locked]: keys and databases, always kept.
 */
data class UpdateItem(val path: String, val target: String, val isMemory: Boolean, val locked: Boolean)

/** What updating a bot to the staged version would do. [items] are in order: of two memories for one place, the first wins. */
data class UpdatePlan(
    /** The new version's files. */
    val files: List<String>,
    val items: List<UpdateItem>,
    /** The file to run first afterwards, when the new version tells. */
    val mainFile: String?,
    /** Folders inside the bot that hold an old version of it (they go away). */
    val oldFolders: List<String>,
    /** No record of what earlier imports brought: the memory is a guess to check. */
    val isGuess: Boolean,
) {
    private val incoming = files.map { it.lowercase(Locale.ROOT) }.toSet()

    /** The bot's memory, to show; locked files are only counted. */
    val memory: List<UpdateItem> get() = items.filter { it.isMemory && !it.locked }
    val lockedCount: Int get() = items.count { it.locked }

    /** Old files that go to the bin, to show: not the program files the new version simply replaces. */
    val old: List<UpdateItem> get() = items.filter { !it.isMemory && !(BotUpdate.isProgram(it.target) && replaced(it)) }
    fun replaced(item: UpdateItem): Boolean = item.target.lowercase(Locale.ROOT) in incoming
}

/** An update made ready for [BotImporter.applyPlan]; [moved] are the old places of memory that goes along (not trash). */
class PreparedUpdate(val plan: ImportPlan, val moved: Set<String>)

/**
 * Updates a bot to a new version, like installing over an app: the new version's files stand at the top of
 * the bot folder, the bot's memory stays (moved along when the old version sat in a folder of its own), and
 * the rest of the old version goes.
 */
object BotUpdate {
    fun plan(staging: File, botDir: File, main: String?, record: Map<String, String>?): UpdatePlan {
        val files = filesIn(staging)
        val existing = filesIn(botDir)
        val folders = oldFolders(botDir, files, main)
        fun folderOf(path: String) = folders.filter { path.startsWith("$it/") }.maxByOrNull { it.length } ?: ""
        val byFolder = existing.groupBy(::folderOf)
        val running = main?.let(::folderOf) ?: ""
        // The version that ran last has the newest memory; then the top, then the other old folders.
        val order = byFolder.keys.sortedWith(
            compareBy<String>({ it != running }, { it.isNotEmpty() })
                .thenByDescending { f -> byFolder.getValue(f).maxOf { File(botDir, it).lastModified() } },
        )
        val incoming = files.map { it.lowercase(Locale.ROOT) }.toSet()
        val items = order.flatMap { folder ->
            val paths = byFolder.getValue(folder)
            val importedUntil = importedUntil(botDir, paths)
            paths.map { path ->
                val target = if (folder.isEmpty()) path else path.removePrefix("$folder/")
                val name = path.substringAfterLast('/')
                val inNew = target.lowercase(Locale.ROOT) in incoming
                val known = record?.get(path)
                val secret = isAppOnly(name)
                val memory = when {
                    isProgram(name) -> false
                    // Without a .env the bot would not start; the new version's own wins.
                    name == ".env" -> !inNew
                    known != null -> secret && !inNew || ImportRecord.hash(File(botDir, path)) != known
                    secret || record != null -> true
                    File(botDir, path).lastModified() > importedUntil -> true
                    // A guess: rather keep one file too many than lose memory (a bot added again has only new dates).
                    else -> !inNew && looksLikeData(target)
                }
                UpdateItem(path, target, memory, locked = memory && secret)
            }
        }
        val current = main?.let { if (running.isEmpty()) it else it.removePrefix("$running/") }
        return UpdatePlan(files, items, newMain(files, current), folders, isGuess = record == null && existing.isNotEmpty())
    }

    /**
     * Copies the memory to keep ([keep]: paths as they are now, locked ones always) into [staging], over the
     * new version's files of the same place, and lists what then leaves the bot. Changes nothing in [botDir].
     */
    fun prepare(plan: UpdatePlan, keep: Set<String>, staging: File, botDir: File): PreparedUpdate {
        val taken = mutableSetOf<String>()
        val stays = mutableSetOf<String>()
        val moved = mutableSetOf<String>()
        for (item in plan.items) {
            if (!item.locked && item.path !in keep || !fits(staging, item.target)) continue
            if (!taken.add(item.target.lowercase(Locale.ROOT))) continue
            sameNamed(staging, item.target)?.delete()
            if (item.path == item.target) {
                stays += item.path
                continue
            }
            val from = File(botDir, item.path)
            val to = File(staging, item.target)
            to.parentFile?.mkdirs()
            from.copyTo(to, overwrite = true)
            to.setLastModified(from.lastModified())
            moved += item.path
        }
        val files = filesIn(staging)
        return PreparedUpdate(
            ImportPlan(files, emptyList(), files.sumOf { File(staging, it).length() }, plan.items.map { it.path }.filter { it !in stays }),
            moved,
        )
    }

    /** Bytes [prepare] will copy, for the space check. */
    fun bytesToCopy(plan: UpdatePlan, keep: Set<String>, botDir: File): Long =
        plan.items.filter { it.path != it.target && (it.locked || it.path in keep) }.sumOf { File(botDir, it.path).length() }

    /**
     * After the update stands: installed parts (node_modules, .venv) in an old folder follow to the same
     * place at the top, or go to [discard] when the new version has no such place; folders left with nothing
     * in them are removed.
     */
    fun tidy(plan: UpdatePlan, botDir: File, removed: Collection<String>, discard: (File, String) -> Unit) {
        for (folder in plan.oldFolders.sortedByDescending { it.length }) {
            for (part in partsIn(File(botDir, folder))) {
                val target = File(botDir, part.relativeTo(File(botDir, folder)).invariantSeparatorsPath)
                if (target.exists() || target.parentFile?.isDirectory != true || !part.renameTo(target)) {
                    discard(part, part.relativeTo(botDir).invariantSeparatorsPath)
                }
            }
        }
        val parents = removed.map { File(botDir, it).parentFile!! }.toSet()
        for (dir in parents) {
            if (dir == botDir || !FileTree.isRealDirectory(dir)) continue
            // Parts of a program folder that is gone go too: they would keep an empty-looking folder alive.
            if (dir.listFiles().orEmpty().all { FileTree.isInstalledPart(it.name) || it.name == CACHE }) {
                partsIn(dir).forEach { discard(it, it.relativeTo(botDir).invariantSeparatorsPath) }
            }
        }
        plan.oldFolders.forEach { sweep(File(botDir, it)) }
        for (dir in parents) {
            var at: File? = dir
            while (at != null && at != botDir && sweep(at)) at = at.parentFile
        }
    }

    /** Removes [dir] and the folders in it that hold no file (Python's caches do not count). True when it is gone. */
    fun sweep(dir: File): Boolean {
        if (!FileTree.isRealDirectory(dir)) return !dir.exists()
        for (child in dir.listFiles().orEmpty()) {
            if (FileTree.isRealDirectory(child) && child.name !in BotImporter.SKIPPED_FOLDERS) sweep(child)
        }
        val left = dir.listFiles().orEmpty()
        if (left.any { it.name != CACHE || !FileTree.isRealDirectory(it) }) return false
        left.forEach { FileTree.deleteTree(it) }
        return dir.delete()
    }

    /** The records of installed parts, following the version that ran last to the top. */
    fun partsAfter(plan: UpdatePlan, installed: Map<String, Long>, main: String?): Map<String, Long> {
        val folder = plan.oldFolders.filter { main?.startsWith("$it/") == true }.maxByOrNull { it.length }
            ?: return installed.filterKeys { key -> plan.oldFolders.none { key == it || key.startsWith("$it/") } }
        val followed = installed.mapNotNull { (key, at) ->
            when {
                key == folder -> "." to at
                key.startsWith("$folder/") -> key.removePrefix("$folder/") to at
                else -> null
            }
        }.toMap()
        return installed.filterKeys { key -> plan.oldFolders.none { key == it || key.startsWith("$it/") } } + followed
    }

    /** True when the staged files under [prefix] are a whole bot (its start file is on top), not one more folder for it. */
    fun looksLikeBot(staging: File, prefix: String, main: String?): Boolean {
        var dir = if (prefix.isEmpty()) staging else File(staging, prefix)
        while (true) {
            val children = dir.listFiles().orEmpty()
            dir = children.singleOrNull()?.takeIf { it.isDirectory } ?: break
        }
        val name = main?.substringAfterLast('/')
        return dir.listFiles().orEmpty().any { it.isFile && (it.name == "main.py" || it.name == name) }
    }

    /** Files that make up a program: an update always brings its own. Everything else may be the bot's memory. */
    fun isProgram(path: String): Boolean {
        val name = path.substringAfterLast('/').lowercase(Locale.ROOT)
        return name.substringAfterLast('.', "") in PROGRAM_EXTENSIONS || name in PROGRAM_NAMES ||
            name.startsWith("requirements") && name.endsWith(".txt") || name.startsWith("readme")
    }

    private fun looksLikeData(path: String): Boolean {
        val lower = path.lowercase(Locale.ROOT)
        return lower.split('/').dropLast(1).any { it == "data" } || lower.substringAfterLast('.', "") in DATA_EXTENSIONS
    }

    private val DATA_EXTENSIONS = setOf("json", "jsonl", "csv", "pickle", "pkl", "dat", "mp3", "wav", "ogg", "opus", "m4a", "log")
    private const val CACHE = "__pycache__"
    private const val IMPORT_SLACK_MILLIS = 60_000L
    private const val IMPORT_SPAN_MILLIS = 600_000L
    private val PROGRAM_EXTENSIONS = setOf(
        "py", "pyw", "pyi", "js", "mjs", "cjs", "jsx", "ts", "tsx", "html", "css", "sh", "bat", "cmd", "ps1", "md",
    )
    private val PROGRAM_NAMES = setOf(
        "package.json", "package-lock.json", "tsconfig.json", "pyproject.toml", "license", "dockerfile",
        ".gitignore", ".env.example", ".env.sample", ".env.template",
    )

    /** Keys, sessions and databases, with the side files databases keep. */
    private fun isAppOnly(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        return FolderSync.isSecret(name) || listOf(".db-", ".sqlite-", ".sqlite3-").any { it in lower }
    }

    /**
     * Folders holding an old version of the bot: the start file of the new version lies in them, or the file
     * that ran first does and they match the new version better than the top, or the bot is nothing but that
     * folder. A folder the new version has too is never one.
     */
    private fun oldFolders(botDir: File, files: List<String>, main: String?): List<String> {
        val newFolders = files.flatMap { f ->
            val parts = f.split('/')
            (1 until parts.size).map { parts.take(it).joinToString("/").lowercase(Locale.ROOT) }
        }.toSet()
        val start = newMain(files, null)?.takeIf { '/' !in it }
        fun matches(dir: File) = files.count { File(dir, it).isFile }
        val top = matches(botDir)
        val found = mutableListOf<String>()
        fun look(base: File, dir: File, depth: Int) {
            if (depth > 4) return
            val children = dir.listFiles().orEmpty().filter { it.name !in BotImporter.SKIPPED_FOLDERS }
            for (child in children) {
                if (!FileTree.isRealDirectory(child)) continue
                val path = child.relativeTo(botDir).invariantSeparatorsPath
                val within = child.relativeTo(base).invariantSeparatorsPath.lowercase(Locale.ROOT)
                val isOld = within !in newFolders && (
                    start != null && File(child, start).isFile ||
                        main != null && main.startsWith("$path/") && matches(child) > top ||
                        dir == base && children.size == 1
                    )
                if (isOld) found += path
                look(if (isOld) child else base, child, depth + 1)
            }
        }
        look(botDir, botDir, 1)
        return found
    }

    /** [current] when the new version still has it, else main.py, bot.py, app.py, or its only top .py. */
    private fun newMain(files: List<String>, current: String?): String? {
        if (current != null && current in files) return current
        listOf("main.py", "bot.py", "app.py").firstOrNull { it in files }?.let { return it }
        return files.filter { '/' !in it && it.endsWith(".py") }.singleOrNull()
    }

    /**
     * For a bot without a record: when its import was over. An import writes all files at one go, so its
     * program files are its first ones and what came within a minute of them; anything later is the bot's.
     */
    private fun importedUntil(botDir: File, paths: List<String>): Long {
        val times = paths.filter { isProgram(it) }.ifEmpty { paths }.map { File(botDir, it).lastModified() }
        val first = times.min()
        return times.filter { it <= first + IMPORT_SPAN_MILLIS }.max() + IMPORT_SLACK_MILLIS
    }

    /** False when a file and a folder of the new version would need the same name as [path]. */
    private fun fits(staging: File, path: String): Boolean {
        if (File(staging, path).isDirectory) return false
        val parts = path.split('/')
        return (1 until parts.size).none { File(staging, parts.take(it).joinToString("/")).isFile }
    }

    private fun sameNamed(staging: File, path: String): File? =
        File(staging, path).parentFile?.listFiles().orEmpty()
            .firstOrNull { it.isFile && FileNames.sameName(it.name, path.substringAfterLast('/')) }

    private fun partsIn(dir: File): List<File> =
        dir.listFiles().orEmpty().filter { FileTree.isRealDirectory(it) }.flatMap {
            when {
                FileTree.isInstalledPart(it.name) -> listOf(it)
                it.name in BotImporter.SKIPPED_FOLDERS -> emptyList()
                else -> partsIn(it)
            }
        }

    /** The bot's own files under [dir]; installed parts, caches and links are left out. */
    private fun filesIn(dir: File): List<String> {
        if (!dir.isDirectory) return emptyList()
        return dir.walkTopDown()
            .onEnter { it == dir || it.name !in BotImporter.SKIPPED_FOLDERS && FileTree.isRealDirectory(it) }
            .filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .map { it.relativeTo(dir).invariantSeparatorsPath }
            .filter { !BotImporter.isSkipped(it) }
            .sorted().toList()
    }

    /** A folder holding nothing but one folder is that folder, however often that repeats. */
    fun flatten(staging: File) {
        repeat(5) {
            if (staging.listFiles().orEmpty().singleOrNull()?.isDirectory != true) return
            BotImporter.liftSingleTopFolder(staging)
        }
    }

    /** Puts what was staged under [prefix] at the top of [staging]: the import turned out to be an update. */
    fun liftPrefix(staging: File, prefix: String) {
        if (prefix.isEmpty()) return
        val holder = File(staging.parentFile, staging.name + ".lift").apply { FileTree.deleteTree(this) }
        if (!File(staging, prefix).renameTo(holder)) throw IOException("取り込みの準備に失敗しました")
        FileTree.deleteTree(staging)
        if (!holder.renameTo(staging)) throw IOException("取り込みの準備に失敗しました")
    }
}
