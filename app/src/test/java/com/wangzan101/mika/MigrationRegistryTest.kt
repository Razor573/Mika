package com.wangzan101.mika

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 迁移登记表([Migrations])和代码对得上:每条登记的符号都还在它说的文件里,经表调用的都带着调用。 */
class MigrationRegistryTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }

    @Test fun everyEntryPointsAtRealCode() {
        val missing = Migrations.all.filterNot { m -> File(root, m.file).let { it.isFile && m.symbol in it.readText() } }
        assertTrue(
            "迁移登记表(app/.../Migrations.kt)里这些条目在代码里找不到了:迁移删了就把条目一起删,改了名字或挪了文件就改条目。\n" +
                missing.joinToString("\n") { "${it.name}: ${it.file} 里没有 ${it.symbol}" },
            missing.isEmpty(),
        )
    }

    @Test fun entriesAreCompleteAndNamedOnce() {
        val version = Regex("""v\d+\.\d+\.\d+""")
        for (m in Migrations.all) {
            assertTrue("${m.name} 的引入版本要写成 v0.1.x", version.matches(m.since))
            assertTrue("${m.name} 要写明怎么判定做完、什么时候可以删", m.doneWhen.isNotBlank() && m.removeWhen.isNotBlank())
            assertEquals("${m.name}:经表调用的要带 run,就地做的不带", m.stage != Migrations.Stage.InPlace, m.run != null)
        }
        assertEquals("名字不能重复", Migrations.all.size, Migrations.all.map { it.name }.toSet().size)
    }

    /** 启动时在主线程上跑的那几件,先后顺序不能变:语音目录要先搬好,明文改写要在各存储读写之前。 */
    @Test fun startupMigrationsKeepTheirOrder() {
        assertEquals(listOf("legacy voice migration", "plain data migration"), Migrations.at(Migrations.Stage.Startup).map { it.name })
        assertEquals(listOf("personal assistant history import"), Migrations.at(Migrations.Stage.Chore).map { it.name })
    }
}
