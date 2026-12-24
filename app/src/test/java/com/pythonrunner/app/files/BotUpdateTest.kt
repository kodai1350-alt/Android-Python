package com.pythonrunner.app.files

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BotUpdateTest {
    private val root = Files.createTempDirectory("update").toFile()
    private val bot = File(root, "bot")
    private val staging = File(root, "staging")
    private val imported = 1_700_000_000_000L
    private val later = imported + 3_600_000

    private fun put(dir: File, path: String, text: String = path, at: Long = imported) =
        File(dir, path).apply { parentFile!!.mkdirs(); writeText(text); setLastModified(at) }

    private fun paths(dir: File) = dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath }.sorted().toList()
    private fun recordOf(vararg paths: String) = paths.associateWith { ImportRecord.hash(File(bot, it)) }

    /** The whole update as the app does it; returns what went to the bin. */
    private fun update(main: String?, record: Map<String, String>? = null, keep: (UpdatePlan) -> Set<String> = { p -> p.memory.map { it.path }.toSet() }): List<String> {
        val plan = BotUpdate.plan(staging, bot, main, record)
        val ready = BotUpdate.prepare(plan, keep(plan), staging, bot)
        val bin = mutableListOf<String>()
        BotImporter.applyPlan(
            ready.plan, staging, bot, File(root, "backup"), remove = ready.plan.extras,
            onReplaced = { _, p -> if (p !in ready.moved) bin += p },
        )
        BotUpdate.tidy(plan, bot, ready.plan.extras) { f, p -> bin += p; FileTree.deleteTree(f) }
        return bin.sorted()
    }

    @Test fun theOldFolderGoesAndItsMemoryMovesUp() {
        put(bot, "元のファイル/main.py", "old"); put(bot, "元のファイル/旧A/a.py"); put(bot, "元のファイル/旧C.txt")
        put(bot, "元のファイル/data/memory.json", "remember", later)
        put(bot, "元のファイル/__pycache__/main.pyc")
        put(staging, "main.py", "new"); put(staging, "新A/a.py"); put(staging, "新C.txt")
        val bin = update("元のファイル/main.py")
        assertEquals(listOf("data/memory.json", "main.py", "新A/a.py", "新C.txt"), paths(bot))
        assertEquals("new", File(bot, "main.py").readText())
        assertEquals("remember", File(bot, "data/memory.json").readText())
        assertEquals(listOf("元のファイル/main.py", "元のファイル/旧A/a.py", "元のファイル/旧C.txt"), bin)
        assertFalse(File(bot, "元のファイル").exists())
    }

    @Test fun theNewStartFileIsUsed() {
        put(bot, "ABCD/main.py"); put(staging, "main.py")
        assertEquals("main.py", BotUpdate.plan(staging, bot, "ABCD/main.py", null).mainFile)
        put(bot, "ABCD/run.py"); put(staging, "run.py")
        assertEquals("run.py", BotUpdate.plan(staging, bot, "ABCD/run.py", null).mainFile)
    }

    @Test fun aBotAlreadyHoldingBothVersionsIsCleanedUp() {
        // What the old 残す left behind: a newer version on top, the old one still running in its folder.
        put(bot, "main.py", "v2"); put(bot, "data/memory.json", "shipped")
        put(bot, "ABCD/main.py", "v1"); put(bot, "ABCD/data/memory.json", "real", later)
        put(staging, "main.py", "v3"); put(staging, "data/memory.json", "shipped")
        update("ABCD/main.py")
        assertEquals(listOf("data/memory.json", "main.py"), paths(bot))
        assertEquals("v3", File(bot, "main.py").readText())
        assertEquals("real", File(bot, "data/memory.json").readText())
    }

    @Test fun ofTwoMemoriesTheRunningVersionsWinsAndTheOtherIsInTheBin() {
        put(bot, "main.py"); put(bot, "data/m.json", "top", later + 5)
        put(bot, "ABCD/main.py"); put(bot, "ABCD/data/m.json", "running", later)
        put(staging, "main.py")
        val bin = update("ABCD/main.py")
        assertEquals("running", File(bot, "data/m.json").readText())
        assertTrue("data/m.json" in bin)
    }

    @Test fun aRecordTellsMemoryFromShippedFiles() {
        put(bot, "main.py"); put(bot, "旧C.txt"); put(bot, "config.json", "shipped"); put(bot, "scores.json", "empty")
        val record = recordOf("main.py", "旧C.txt", "config.json", "scores.json")
        put(bot, "scores.json", "42 points"); put(bot, "sounds/a.mp3")
        put(staging, "main.py", "new"); put(staging, "config.json", "v2"); put(staging, "scores.json", "empty")
        val bin = update("main.py", record)
        assertEquals(listOf("config.json", "main.py", "scores.json", "sounds/a.mp3"), paths(bot))
        assertEquals("42 points", File(bot, "scores.json").readText())
        assertEquals("v2", File(bot, "config.json").readText())
        assertEquals(listOf("config.json", "main.py", "旧C.txt"), bin)
    }

    @Test fun aFileThePersonEditedIsNotMemory() {
        put(bot, "main.py"); put(bot, "config.json", "a")
        val record = ImportRecord(File(root, "imported"))
        record.write(recordOf("main.py", "config.json"))
        put(bot, "config.json", "mine")
        record.edited(bot, listOf("config.json", "unknown.txt"))
        put(staging, "main.py")
        assertEquals(emptyList(), BotUpdate.plan(staging, bot, "main.py", record.read()).memory)
    }

    @Test fun envStaysOnlyWhenTheNewVersionHasNone() {
        put(bot, "ABCD/main.py"); put(bot, "ABCD/.env", "T=old"); put(staging, "main.py")
        update("ABCD/main.py")
        assertEquals("T=old", File(bot, ".env").readText())
        put(staging, "main.py"); put(staging, ".env", "T=new")
        update("main.py")
        assertEquals("T=new", File(bot, ".env").readText())
    }

    @Test fun keysAndDatabasesAlwaysStay() {
        put(bot, "ABCD/main.py"); put(bot, "ABCD/data/secure.key", "k"); put(bot, "ABCD/bot.db", "d"); put(bot, "ABCD/bot.db-wal", "w")
        put(staging, "main.py")
        val plan = BotUpdate.plan(staging, bot, "ABCD/main.py", null)
        assertEquals(3, plan.lockedCount)
        update("ABCD/main.py", keep = { emptySet() })
        assertEquals(listOf("bot.db", "bot.db-wal", "data/secure.key", "main.py"), paths(bot))
    }

    @Test fun theAnswerDecides() {
        put(bot, "main.py"); put(bot, "旧C.txt"); put(bot, "data/m.json", at = later); put(staging, "main.py")
        val bin = update("main.py", keep = { setOf("旧C.txt") })
        assertEquals(listOf("main.py", "旧C.txt"), paths(bot))
        assertEquals(listOf("data/m.json", "main.py"), bin)
    }

    @Test fun foldersOfTheNewVersionAreNotOldVersions() {
        // Start.py on top starts bot/main.py; both versions have the same shape.
        put(bot, "Start.py"); put(bot, "bot/main.py"); put(bot, "bot/data/m.json", at = later); put(bot, "player/index.js")
        put(staging, "Start.py"); put(staging, "bot/main.py"); put(staging, "player/index.js")
        val plan = BotUpdate.plan(staging, bot, "Start.py", null)
        assertEquals(emptyList(), plan.oldFolders)
        update("Start.py")
        assertTrue(File(bot, "bot/data/m.json").isFile)
        // The same, one folder down: only the outer folder is an old version.
        val nested = File(root, "nested")
        put(nested, "入退室音/Start.py"); put(nested, "入退室音/bot/main.py")
        put(staging, "Start.py"); put(staging, "bot/main.py")
        assertEquals(listOf("入退室音"), BotUpdate.plan(staging, nested, "入退室音/Start.py", null).oldFolders)
    }

    @Test fun installedPartsFollow() {
        put(bot, "ABCD/main.py"); put(bot, "ABCD/player/package.json"); put(bot, "ABCD/player/node_modules/x/index.js")
        put(staging, "main.py"); put(staging, "player/package.json")
        val plan = BotUpdate.plan(staging, bot, "ABCD/main.py", null)
        assertEquals(mapOf("player" to 5L, "requirements.txt" to 6L), BotUpdate.partsAfter(plan, mapOf("ABCD/player" to 5L, "ABCD/requirements.txt" to 6L), "ABCD/main.py"))
        assertEquals(mapOf("." to 7L), BotUpdate.partsAfter(plan, mapOf("ABCD" to 7L), "ABCD/main.py"))
        update("ABCD/main.py")
        assertTrue(File(bot, "player/node_modules/x/index.js").isFile)
        assertFalse(File(bot, "ABCD").exists())
    }

    @Test fun partsOfAFolderTheNewVersionDroppedGo() {
        put(bot, "main.py"); put(bot, "player/index.js"); put(bot, "player/node_modules/x/index.js"); put(staging, "main.py")
        val bin = update("main.py")
        assertEquals(listOf("main.py"), paths(bot))
        assertTrue("player/node_modules" in bin)
    }

    @Test fun aFailureChangesNothing() {
        put(bot, "ABCD/main.py", "old"); put(bot, "ABCD/data/m.json", at = later); put(staging, "main.py")
        val before = paths(bot)
        val plan = BotUpdate.plan(staging, bot, "ABCD/main.py", null)
        val ready = BotUpdate.prepare(plan, plan.memory.map { it.path }.toSet(), staging, bot)
        var moves = 0
        assertTrue(runCatching {
            BotImporter.applyPlan(ready.plan, staging, bot, File(root, "backup"), remove = ready.plan.extras,
                move = { from, to -> if (++moves == 3) error("disk full"); to.parentFile?.mkdirs(); from.renameTo(to) })
        }.isFailure)
        assertEquals(before, paths(bot))
        assertEquals("old", File(bot, "ABCD/main.py").readText())
    }

    @Test fun aFileInTheWayOfANewFolderIsNoObstacle() {
        put(bot, "main.py"); put(bot, "cogs", "a file"); put(staging, "main.py"); put(staging, "cogs/a.py")
        update("main.py")
        assertEquals(listOf("cogs/a.py", "main.py"), paths(bot))
    }

    @Test fun aBotAddedAgainKeepsItsDataThoughEveryFileIsNew() {
        // After a reinstall the folder is adopted: memory and program have the same date.
        put(bot, "main.py"); put(bot, "data/m.txt"); put(bot, "scores.json"); put(bot, "旧C.txt"); put(staging, "main.py")
        update("main.py")
        assertEquals(listOf("data/m.txt", "main.py", "scores.json"), paths(bot))
    }

    @Test fun aLinkOutOfTheBotIsLeftAlone() {
        val outside = File(root, "outside")
        put(outside, "precious.txt"); put(bot, "main.py"); put(staging, "main.py")
        // Creating links needs a privilege on some Windows setups: then there is nothing to test here.
        if (runCatching { Files.createSymbolicLink(File(bot, "linked").toPath(), outside.toPath()) }.isFailure) return
        update("main.py")
        assertTrue(File(outside, "precious.txt").isFile)
        assertTrue(Files.isSymbolicLink(File(bot, "linked").toPath()))
    }

    @Test fun recognisesAWholeBot() {
        put(staging, "新しい版/main.py"); put(staging, "新しい版/cogs/a.py")
        assertTrue(BotUpdate.looksLikeBot(staging, "新しい版", "main.py"))
        BotUpdate.liftPrefix(staging, "新しい版")
        assertEquals(listOf("cogs/a.py", "main.py"), paths(staging))
        val deep = File(root, "deep")
        put(deep, "A/B/main.py"); put(deep, "A/B/x.txt")
        BotUpdate.flatten(deep)
        assertEquals(listOf("main.py", "x.txt"), paths(deep))
        val folder = File(root, "folder")
        put(folder, "player/index.js")
        assertFalse(BotUpdate.looksLikeBot(folder, "player", "main.py"))
    }

    @Test fun aBotFromBeforeHasNoRecord() {
        val record = ImportRecord(File(root, "none"))
        assertNull(record.read())
        record.add(mapOf("a" to "1"))
        assertNull(record.read())
    }
}
