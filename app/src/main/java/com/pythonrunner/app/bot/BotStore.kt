package com.pythonrunner.app.bot

import com.pythonrunner.app.files.FileTree
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder

/** Where a bot's settings are saved (SharedPreferences in the app, a map in tests). */
interface KeyValue {
    fun get(key: String): String?
    fun put(key: String, value: String?)
}

/**
 * One bot's private files and settings. Everything lives under bots/<id>, which never changes when
 * the bot is renamed: code/ is what runs (other apps cannot change it), libs/ holds its packages.
 */
class BotStore(val id: String, botsRoot: File, private val prefs: KeyValue) {
    val dir = File(botsRoot, id)
    val codeDir = File(dir, "code")
    val libsDir = File(dir, "libs")
    val manifestFile = File(dir, "shared.manifest")
    /** What imports brought in (ImportRecord): everything else in code/ is the bot's memory. */
    val importedFile = File(dir, "imported.manifest")
    val stagingDir = File(dir, "import-staging")
    val backupDir = File(dir, "import-backup")
    /** The bot's recycle bin (outside code/, so it never runs and is never shared). */
    val trashDir = File(dir, "trash")

    private val keyMain = "bot.$id.mainFile"
    private val keyEnv = "bot.$id.envVars"
    private val keyRunning = "bot.$id.wasRunning"
    private val keyParts = "bot.$id.parts"
    private val keyEnvMigrated = "bot.$id.envMigrated"

    var mainFile: String?
        get() = prefs.get(keyMain)
        set(value) = prefs.put(keyMain, value)

    var envVars: Map<String, String>
        get() = decodeVars(prefs.get(keyEnv).orEmpty())
        set(value) = prefs.put(keyEnv, encodeVars(value))

    var wasRunning: Boolean
        get() = prefs.get(keyRunning) == "true"
        set(value) = prefs.put(keyRunning, value.toString())

    /** True once the old secret values were moved into .env (done once, never again). */
    var envMigrated: Boolean
        get() = prefs.get(keyEnvMigrated) == "true"
        set(value) = prefs.put(keyEnvMigrated, if (value) "true" else null)

    /** When each part (a requirements.txt's path, a package folder's path) was last installed, in millis. */
    var partsInstalled: Map<String, Long>
        get() = decodeVars(prefs.get(keyParts).orEmpty()).mapNotNull { (k, v) -> v.toLongOrNull()?.let { k to it } }.toMap()
        set(value) = prefs.put(keyParts, encodeVars(value.mapValues { it.value.toString() }))

    /**
     * Deletes a file or folder of the bot ([relativePath] inside [codeDir]; anything else is refused).
     * Forgets the file to run first when it was deleted.
     */
    fun deleteFile(relativePath: String): Boolean {
        val root = codeDir.canonicalFile
        val raw = File(codeDir, relativePath)
        // The folder holding it is resolved; the entry itself is not, so a link is deleted, not its target.
        val parent = raw.parentFile?.canonicalFile ?: return false
        if (relativePath.isEmpty() || raw.name == ".." || raw.name == "." ||
            parent != root && !parent.path.startsWith(root.path + File.separator)
        ) {
            return false
        }
        val target = File(parent, raw.name)
        if (!target.exists() && !java.nio.file.Files.isSymbolicLink(target.toPath())) return false
        if (!FileTree.deleteTree(target)) return false
        forgetMissingMain()
        return true
    }

    /** Clears the file to run first once it no longer exists (deleted here or by an import). */
    fun forgetMissingMain() {
        val main = mainFile ?: return
        if (!File(codeDir, main).isFile) mainFile = null
    }

    /** Removes the bot's files, packages and settings (secrets included). */
    fun deleteAll() {
        FileTree.deleteTree(dir)
        keys(id).forEach { prefs.put(it, null) }
    }

    companion object {
        /** The settings keys of bot [id]: main file, secrets, was running. */
        fun keys(id: String): List<String> =
            listOf("bot.$id.mainFile", "bot.$id.envVars", "bot.$id.wasRunning", "bot.$id.parts", "bot.$id.envMigrated")
    }
}

internal fun encodeVars(vars: Map<String, String>): String =
    vars.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

internal fun decodeVars(text: String): Map<String, String> =
    if (text.isEmpty()) emptyMap()
    else text.split("&").associate { pair ->
        val (k, v) = pair.split("=", limit = 2)
        URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
    }

private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
