package com.wangzan101.mika

import com.wangzan101.mika.backup.PlainData
import com.wangzan101.mika.chat.PersonalHistoryImport

/**
 * 一次性迁移的登记表:旧版本留下的设置、数据改成现在的样子,做完就不再需要的代码都记在这里。
 *
 * 截止线规则:引入版本低于 [Migrations.CUTOFF](v0.1.40)的迁移已删,低于这个版本的安装不再保证能直接升到新版;
 * 以后新增一次性迁移必须在此登记(名字、引入版本、所在文件和符号、怎么判定做完、什么时候可以删)。
 * 截止线往上提时,按 [since] 把线以下的条目连同代码、测试一起删。
 *
 * 不登记的:读旧记录用的反序列化(`LegacyNames`、`LegacyEvents`、`TraceFiles` 的旧格式、`ChatEvidence` 的旧依据格式)。
 * 那些是长期要读的旧格式,不是做一次就完的迁移,不按版本删。
 *
 * `MigrationRegistryTest` 核对每条的 [file] 里确实有 [symbol],表和代码不会脱节。
 */
internal class Migration(
    /** 给人看的名字;[Migrations.Stage.Startup] 的也是启动计时里的步骤名。 */
    val name: String,
    /** 引入它的发布版本。 */
    val since: String,
    /** 实现所在的文件(相对仓库根)。 */
    val file: String,
    /** [file] 里能找到的符号或键名。 */
    val symbol: String,
    /** 完成标记,或没有标记时怎么判定要不要做。 */
    val doneWhen: String,
    /** 什么时候可以删。 */
    val removeWhen: String,
    val stage: Migrations.Stage = Migrations.Stage.InPlace,
    /** 经这张表调用的迁移怎么跑;[Migrations.Stage.InPlace] 的在各自的读写路径上,这里只登记。 */
    val run: (MikaApp.() -> Unit)? = null,
)

internal object Migrations {
    /** 引入版本低于它的迁移已删。 */
    const val CUTOFF = "v0.1.40"

    enum class Stage {
        /** 启动时在主线程上、各存储读写之前,按表里的先后顺序跑(`MikaApp.onCreate`)。 */
        Startup,
        /** 启动后在后台杂务里跑(见 `startupChores`)。 */
        Chore,
        /** 在各自的读写路径上就地做,不经这张表调用。 */
        InPlace,
    }

    private const val APP = "app/src/main/java/com/wangzan101/mika"
    private const val CORE = "core/src/main/kotlin/com/wangzan101/mika/core"
    private const val BELOW_SINCE = "低于它引入版本的安装不再直升时(截止线提到这个版本之上)"

    val all: List<Migration> = listOf(
        // ── 启动时经这张表调用,先后顺序就是这里的顺序 ──
        Migration(
            name = "legacy voice migration", since = "v0.1.51",
            file = "$APP/voice/model/LegacyVoiceMigration.kt", symbol = "fun migrateIfNeeded(",
            doneWhen = "偏好 `migration_complete`(VoiceModelEnvironment);失败不记,下次启动再来,期间目录里放旧设置的投影(`projectLegacy`),运行路径不分",
            removeWhen = "$BELOW_SINCE;同时删投影(`LegacyVoiceProjection`、`overlayLegacy`)、旧设置页和设置页上 `migrated` 为假的分支",
            stage = Stage.Startup, run = { migrateLegacyVoice() },
        ),
        Migration(
            name = "plain data migration", since = "v0.1.59",
            file = "$APP/backup/PlainData.kt", symbol = "fun migrate(context: Context)",
            doneWhen = "偏好 `plain_data` 里的 `migrated_v1`;有密文这会儿读不了就不记,下次启动再来",
            removeWhen = "$BELOW_SINCE;`PlainData.codec` 读旧密文的那一半同时删",
            stage = Stage.Startup, run = { PlainData.migrate(this) },
        ),
        // ── 启动后的后台杂务里经这张表调用 ──
        Migration(
            name = "personal assistant history import", since = "v0.1.59",
            file = "$APP/chat/PersonalHistoryImport.kt", symbol = "object PersonalHistoryImport",
            doneWhen = "没有标记:`files/personal/main-v1.json`(或 .bak)在就搬,搬完删掉",
            removeWhen = "$BELOW_SINCE,且不再接受带这份文件的旧备份",
            stage = Stage.Chore,
            run = { PersonalHistoryImport.run(filesDir, conversations, getString(R.string.personal_history_title)) },
        ),
        // ── 就地做的:只登记 ──
        Migration(
            name = "remote task owner: token digest to token slot", since = "v0.1.57",
            file = "$APP/task/RemoteTaskReceipts.kt", symbol = "fun migrateOwner(",
            doneWhen = "没有标记:McpSettings、McpUsbSettings 读到令牌时各改写一次,重复执行没有副作用",
            removeWhen = BELOW_SINCE,
        ),
        Migration(
            name = "device access: virtual display while locked defaults on", since = "v0.1.67",
            file = "$APP/settings/DeviceAccessSettings.kt", symbol = "\"vdl_migrated\"",
            doneWhen = "设置文件里的 `vdl_migrated`,下次保存时写上",
            removeWhen = BELOW_SINCE,
        ),
        Migration(
            name = "TTS choice: trim the model typed on the voice page", since = "v0.1.51",
            file = "$APP/settings/VoiceSettings.kt", symbol = "KEY_TTS_ROLE_MIGRATED",
            doneWhen = "偏好 `voice_tts_role_migrated`",
            removeWhen = BELOW_SINCE,
        ),
        Migration(
            name = "call realtime voice: single credentials to the default profile", since = "v0.1.41",
            file = "$APP/calls/CallVoiceProfiles.kt", symbol = "fun migrateLegacy(",
            doneWhen = "没有标记:档案库里已有配好的默认档案就不动;旧凭据由 `CallSettings.readLegacyCredentials` 读",
            removeWhen = "$BELOW_SINCE;和 `CallSettings.readLegacyCredentials` 一起删",
        ),
        Migration(
            name = "call greeting: old default wording", since = "v0.1.40",
            file = "$APP/calls/CallPolicy.kt", symbol = "fun migrateDefaultGreeting(",
            doneWhen = "没有标记:每次读到的正是旧默认问候语就换成现在的默认",
            removeWhen = BELOW_SINCE,
        ),
        Migration(
            name = "wechat: image replies queued under the old inbox path", since = "v0.1.40",
            file = "$APP/wechat/WechatChannel.kt", symbol = "LEGACY_IMAGE_PATH",
            doneWhen = "没有标记:待处理账本里没写 `requireMatchingAsk` 的旧条目按路径样式判定,旧条目清完就用不上",
            removeWhen = BELOW_SINCE,
        ),
        Migration(
            name = "quote note: old note prefix", since = "v0.1.72",
            file = "$CORE/agent/QuoteMessage.kt", symbol = "LEGACY_NOTE",
            doneWhen = "没有标记:解析时认旧前缀,重新写出时保持原样",
            removeWhen = "不再需要编辑、重发 v0.1.72 之前带批注引用的旧消息时",
        ),
        Migration(
            name = "system animations left off by an earlier run", since = "v0.1.52",
            file = "$APP/task/TaskRecovery.kt", symbol = "suspend fun releaseAnimations(",
            doneWhen = "偏好里的动画标记(`AnimationHold`):任务收尾和恢复时还原",
            removeWhen = "不按版本删:任务收尾还原系统动画仍在产品路径上",
        ),
        // ── 低于截止线但这次没删的两处:不只是迁移,另行决定 ──
        Migration(
            name = "providers: configs without a provider", since = "v0.1.0",
            file = "$APP/settings/ProviderPersistence.kt", symbol = "fun ProviderStore.migrate()",
            doneWhen = "没有标记:读入时有配置指向不存在的服务商就归组,另外每次清掉不属于任何服务商的 Key",
            removeWhen = "待定:低于截止线,但它同时清理残留的 Key、接住指向已不存在服务商的配置",
        ),
        Migration(
            name = "remote task receipts: schema v1 to v2", since = "v0.1.38",
            file = "$APP/task/RemoteTaskReceipts.kt", symbol = "override fun onUpgrade(",
            doneWhen = "SQLite 的库版本号(2)",
            removeWhen = "待定:低于截止线,但它是数据库的版本升级入口,下次改表结构时一起整理",
        ),
    )

    fun at(stage: Stage): List<Migration> = all.filter { it.stage == stage }
}
