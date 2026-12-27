# Mika 现状调研：泛化性、特例补丁、死代码与其他优化（2026-12-22）

基于提交 `af97980b1`（versionName 0.1.71、versionCode 72）。这份文档是给后续动手的人和 Agent 用的工作底稿：每条有编号、位置、问题、改法、工作量和把握，可以按编号单独领走。

## 0. 怎么用这份文档

### 范围和约束

这一轮只调研、不动手。所有建议都满足两条：

- **不改 UI**：页面的外观和交互不动。页面文件里混着的业务逻辑、重复状态、没人用的 Composable 可以动。
- **不引入大的新功能。**

个别条目会碰到这两条的边界（比如补漏的字符串会让非中英用户看到不同文字），已在条目里标出。

### 和前两份底稿的关系

- `2026-12-07-project-optimization-analysis.md`：工程基建为主。其中 CI 跑 Lint、发版脚本搬家、bug 模板已做；R8、大文件进 git、依赖升级、设备测试只编译仍未做。
- `2026-12-14-architecture-cleanup-analysis.md`（基于 0.1.61）：第一、二批已做完，当时列的死代码绝大多数已删。本文沿用它的编号时会写出（如 CLEAN-1）。

本文只写现在还成立的和 12-14 之后新出现的。和前两份相比，新增的重点是**泛化性**（尤其是语言维度）和**特例补丁**。

### 方法和可信度

全仓库主代码 294,760 行 Kotlin（`app/src/main` 1111 个文件、`core/src/main` 684 个），分七个方向只读审查：手机操作层、Agent 核心与提示词、模型与语音电话、渠道与远程与触发、全仓死代码、网页与沙箱与存储、构建与测试。没有跑构建和测试，没有上真机。

- 汇总时独立复核过约 20 条，都与代码一致，条目里标「已复核」。
- 成稿后用 codex（`gpt-6.3-astra`，只读）对照代码整体审查过一遍。它指出的事实错误、判断错误和改法风险已逐条对照代码核过并改进正文，改过的条目标「codex 复核后修正」或「codex 复核补充」；它补充的遗漏在 §7。
- 其余条目是分方向审查时读代码得出的，行号以 `af97980b1` 为准，之后会漂，按符号名找。
- 「没人调用」的结论来自整词检索，没有做编译验证。动手删之前再 grep 一次，删完跑 `tools/check.sh`。
- 把握：高 = 证据确凿；中 = 现状确凿、改法或影响面有不确定；低 = 只是线索。「待确认」的部分动手前必须先查清。

### 路径缩写

- `A/` = `app/src/main/java/com/wangzan101/mika/`
- `C/` = `core/src/main/kotlin/com/wangzan101/mika/core/`
- `P/` = `core/src/main/resources/prompts/`

### 没覆盖到的地方

- `P/feedback/tools.md`（48KB）只按关键词扫过，没逐条读。
- `A/capsule/`（1 万行）、`A/about/`、`A/record/`、`A/terminal/`、`A/cap/phonedata/` 只做了 grep 级扫描。
- 未用的 private 成员没有系统扫，要靠编译器警告或 detekt。
- 数据类里只写不读的字段只是线索（如 `Triggers.kt` 的 `missedIntervals`、`RootfsExtractor.kt` 的 `hardlinksCopied`）。

## 1. 总体判断

**做得好的**

- 品牌适配没有绕开 `DeviceProfile` 的判断；手机操作层没有硬编码第三方包名；系统组件按 Intent 或系统资源解析。
- 网页能力没有按站点写分支，站点知识在资源数据里；WebView 能力走特性探测。
- 对话模型的能力经 `Capabilities` 和预设表声明，预设表之外几乎没有按服务商名字的分支。
- 渠道的外壳（登记、保活、退避、文本分段、群聊策略）已共用；MCP 服务端没有针对某个客户端的特例。
- main 里没有 TODO 和注释掉的代码块；字符串、资源、依赖没有一阶孤儿；JVM 测试 10,650 条约 4.5 分钟，零 `@Ignore`。

**主要欠账**

1. **语言维度是最大的泛化缺口。** App 已发 13 种以上界面语言，但几乎所有「看文字做判断」的逻辑只有中英词表，规整方式各处不一。其中付款闸和重复点击防护牵涉漏问付款、重复发送。
2. **平行实现是特例补丁的主要来源。** 同一机制各写一份，修复落不到所有路径：四个渠道、四个模型适配器、Skydive 与主路径、两个设置页导航器、各种小工具。
3. **死代码不多，但有三块大的要拍板。** 收尾核查链、主动学习管理操作、语音新旧双路径。

## 2. 泛化性

### 2.1 语言维度

共同的改法写在 GEN-1，后面各条只写位置和后果。

**GEN-1 建一处词库和统一规整函数**
- 现状：各处各自维护中英词表；繁简折叠（`C/screen/uistate/Hant.kt`）只用在两三处；中文数字归一有两套（`C/learn/memory/NumberText.kt` 逐位换、`C/frontdesk/DeskWords.kt:66-95` 按位值算），「一百二十」分别得到 12 和 120（codex 复核后修正：原稿举的「一百零五」两处结果相同；`Grounding.kt:63` 处理的是数字加数量级，职责不同，不算第三套）。
- 改法：
  - core 建一处词库，按「语义 → 各语言词」登记（confirm、send、pay、skip、back、search、limit、captcha、sign-in……），各对象只引用语义键。
  - 一个统一规整函数：去空白、小写、繁简折叠、全半角、各文字的数字归一。`A/selfcheck/SelfCheckText.kt:17-22` 的 `digitsToAscii`（用 `Character.digit`）已是通用实现，下沉到 core。
  - 有结构信号的优先用结构，词表只做补充。
  - 意图类判断交回模型。
  - 加一条 `RepoRulesTest` 式规则，禁止在词库外新写界面词表。
- 工作量：中。把握：高。

**GEN-2 付款闸只认中英词和 `¥ $ 元`**（已复核）
- 位置：`C/safety/gate/IrreversibleDetector.kt:43-120`（`:110` 的 `AMOUNT`）；`C/safety/gate/ConfirmationGate.kt:237` 同一套币种；`Grounding.kt:49` 已认 `€£`，三处不一致。
- 后果（codex 复核后修正）：日文「支払う」、西语「Pagar」、德语「Jetzt kaufen」这类按钮名和 € £ ₩ ₹ 金额不在词表里，文字这条线认不出。但不是一律漏问：`IrreversibleDetector.kt:136-141,483-507` 还看资源 ID、子元素、同行文字和动作参数，`C/action/RiskJudge.kt:40-45` 对已识别的 pay、order 无条件标付款。所以是「漏判的可能明显变大」，不是「必然不问」。反方向也有问题：`ConfirmationGate.kt:96,178-195` 的金额复核认不出币种时，可能批准后仍执行不了。
- 改法：币种改用 `\p{Sc}` 加 ISO 代码，三处共用（这一步独立、风险小，可先做）；词表走 GEN-1；结构信号（金额加底部面板加主按钮，`hasPayableAmount` 已有雏形）只做补充，不替换现有判定。
- 风险：改识别范围直接改变「问 / 不问 / 拒绝」的结果（`C/action/Approval.kt:67-71`）。按 CLAUDE.md 不主动加强也不顺手删，只能加覆盖面，不能收窄。
- 工作量：中。把握：现状高，后果中。

**GEN-3 「再点一次会出事」靠中英按钮名**
- 位置：`A/cap/phone/a11y/ClickFallback.kt:18-35,84-96`（`CONFIRM_WORDS`、`STATEFUL_CJK`、`STATEFUL_EN`）。
- 后果（codex 复核后修正）：外语界面的「送信 / Enviar / 결제」在名字这条线上不被认作对外动作。补第二条通道还有别的前提：`ClickFallback.kt:79-94` 也认 `btn_send` 这类资源 ID，`ScreenActions.kt:46-49` 同时查节点和点击目标，`AndroidScreen.kt:427-448`、`ChangeWait.kt:57-68` 要求树和画面没变、窗口稳定、前台包和输入法边界没变。所以是「存在重复发送的可能」，要几个条件同时满足。名单外的开关（加购、打卡、投票）同理。
- 改法：按证据判断第一下是否送达。节点点击后一小段时间内目标包发出了 `TYPE_VIEW_CLICKED` / `SELECTED`，或节点的 checked / selected 变了，就不补第二条通道。名字名单降为兜底。
- 工作量：中。把握：中（自绘控件是否发点击事件需真机确认）。

**GEN-4 记忆的「让记、让改、让删」靠 13 种语言正则**（已复核）
- 位置：`C/general/MemoryRequests.kt`（732 行）；`C/general/MemoryTools.kt:196` 不命中就返回 `edit_not_requested`；`C/learn/memory/MemoryConfirmations.kt` 同构；`C/learn/memory/MemoryExtractor.kt:107-108` 的 FORGET / ONE_OFF 只认中英，和 13 语言表覆盖面不一致。
- 提交史是逐语言补：`30bbf84df`、`1caf30a34`、`ac17096cd`、`c28f29abf`。
- 后果：德、法、意、印地、泰语用户说「lösch das」，`memory_edit` 必被拒（`MemoryTools.kt:191-196`）。保存一侧影响小：`asksToRemember`（`:123-141`）只在保存带推断细节的记忆时才要求命中，普通原话保存不要求。
- 改法（codex 复核后修正，原稿「两份正则表可整体删掉」不成立）：
  - 编辑检查除了认「要改、要删」，还承担完整原话里的否定和假设语境判断（防止从「不要删除」里截出「删除」），这部分不能删。
  - `MemoryConfirmations` 支撑跨轮确认（`C/agent/AgentLoopPrep.kt:51-59`、`UserUtterances.kt:30-40,133-142` 允许经验证的上一轮确认），也不能顺手移除。
  - 可行的方向：表外语言不再一律拒绝，改成交给模型判意图，否定和假设检查保留；正则表降为「已知语言的快速通道」。`MemoryExtractor` 让模型在 op 里直接给 `one_off`。
- 工作量：中。把握：问题确凿；改法要评测确认不误存、不误删。

**GEN-5 屏上状态识别只认中英**
- 位置：`C/screen/uistate/ScreenDiagnosis.kt:55-63`（CAPTCHA、PAYMENT、SMS_CODE）、`LimitNotice.kt:10-18`、`BackAffordance.kt:10-19`、`C/cap/phone/SplashAd.kt:36-42`、`A/cap/phone/a11y/SplashScan.kt:104-105`、`A/cap/phone/a11y/AndroidScreen.kt:736`（`SEARCH_WORDS`）。
- 后果：外语 App 里认不出验证码页、付款页、限额提示、返回、开屏跳过。
- 规整不一致：`LimitNotice` 只去空白和小写，`BackAffordance` 只小写，所以「後退」「已達上限」不认；「搜索」有三份定义。
- 工作量：随 GEN-1。把握：高。

**GEN-6 网页登录和风控判定只认中英**
- 位置：`C/cap/web/WebBarrier.kt:21-58`、`C/cap/web/PageDigest.kt:103`、`A/cap/web/LoginProbe.kt:41-47`。
- 后果：日、韩、俄、西、阿语站点上「要登录」「被风控」「不支持此浏览器」判不出，把拦截页当正文读或反复重试。
- 改法：三处收成一张表；判定顺序改成结构信号优先（可见密码框、`autocomplete=current-password`、HTTP 状态、验证码框架）。
- 工作量：中。把握：高。

**GEN-7 数字只认 ASCII**
- 位置（codex 复核后修正）：`A/device/KeyguardFields.kt:29` 的 `in '0'..'9'`、`C/cap/phonedata/VerificationCode.kt:10-12` 的 `[0-9]` 确实只认 ASCII。
- 原稿把 `C/cap/phone/WheelMath.kt` 也列了进来，不成立：它用的 `\d` 和 `isDigit()` 在安卓上匹配 Unicode 十进制数字，只是 JVM 单测里 `\d` 默认只认 ASCII，两个环境行为不同。滚轮在阿语、波斯语下是否有问题需要真机看，不能从代码推出。
- 改法：两处 ASCII 限制先过 `digitsToAscii`；`WheelMath` 的全角特判可以并进同一个规整函数，顺带消除 JVM 测试与真机的差异。
- 工作量：小。把握：中。

**GEN-8 短信验证码只认中英关键词，且含裸词 `code`**
- 位置：`C/cap/phonedata/VerificationCode.kt:8`。
- 后果：日、韩、西葡、俄、越、印尼、阿、波语的短信取不到；裸 `code` 会把「promo code 2024」「zip code 10001」当验证码。
- 改法：关键词走 GEN-1。裸 `code` 怎么收紧还没有现成答案（codex 复核后修正）：原稿写的「和数字相邻且短信里没有别的 4–8 位数」挡不住自己举的两个例子，`:14-18` 还有「取首个数字」的兜底。可选的方向是去掉裸 `code`，只留 `verification code`、`security code`、`OTP` 这类短语，代价是只写「Your code is 1234」的短信取不到，需要拿真实短信样本权衡。
- 工作量：小。把握：高。

**GEN-9 返回键假设在左上角**（已复核）
- 位置：`C/screen/uistate/BackAffordance.kt:48-55`（`centerX <= screenWidth * 0.2`）。
- 后果：ar、fa、ug 的 RTL 布局里返回键在右上角；按键注入被拒时这条最后的降级找不到返回键。
- 改法：改成「顶部起始侧」，或由 App 把布局方向传进来。
- 工作量：小。把握：高。

**GEN-10 通话收尾是约 20 种语言的词表，一例一补**
- 位置：`A/calls/CallFarewellPolicy.kt:11-104`。提交 `aa2cacb7c`、`c7d506bf4`、`4e028d75f`、`c28f29abf`。
- 改法：词表降为快速通道，没命中时让轻量模型对最后一两句判一次（通话里「答应了却没开工」的检查已用这条路径），或让实时模型经工具通道自己声明结束。测试钉「规则 + 兜底」而不是具体词。
- 工作量：中。把握：高。

**GEN-11 开发者选项引导的厂商档案只有中英标签**
- 位置：`A/cap/phone/setup/DeveloperOptionsProfiles.kt:41-54`（One UI 的「Software information」、HyperOS / MIUI 的 `targetLabels`、ColorOS 的「Version」），没带资源名。AOSP 路径（`DeveloperOptionsNavigator.kt:100-104`）做得对，从系统设置包取当前语言原文。
- 后果：三星设成西、葡、韩语时「软件信息」这一步找不到，退回手动。
- 改法：档案加 `intermediateResourceNames`，补各皮肤设置包里的 string 资源名。
- 工作量：中（要查各皮肤的资源名）。把握：高。

**GEN-12 字面核对的数、日期、单位规则以中文为主**
- 位置：`C/safety/verify/Grounding.kt:21-48,261`。数量级只认亿、万、千；日期只认年月日和 ISO；相对日期只认「今天、明天、周X」。
- 后果：「1.2M」「Oct 23」「tomorrow」不按值比。产品里 `EvidenceLedger.kt:91,107` 靠它给回答找出处，评测 `C/eval/Checks.kt:141` 靠它打分。
- 工作量：中。把握：中。

**GEN-13 内部角色提示词是中文，靠四句同样的补丁纠正**
- 位置：`P/roles/memory_extract.md:16`、`skill_draft.md:24`、`app_knowledge.md:20`、`teach_skill.md:21` 都有「不要因为这份说明是中文就写中文」。`ba5f59389` 已在主循环上找到根因并改成英文，roles 没跟上。
- 连带：技能小节标题写死中文（`C/learn/skills/SkillDrafter.kt:303`、`P/tools/skill_save.md:2`）；技能阅读页按中文标题硬匹配图标和样式（`A/skills/ui/SkillReadingView.kt:54-71`）。
- 改法：roles 统一改英文，四句补丁删掉；小节标题用稳定的键。
- 工作量：中（要重生成金样、跑评测）。把握：高。

**GEN-14 `stop_summary` 引用中文标记，非中文时代码给的是英文标记**
- 位置：`P/roles/stop_summary.md:18-19`；`C/agent/StopSummary.kt:120-124`；`:44-49` 用字符串 `replace` 注入示例，提示词改一个字就静默失效；`:280` 起另维护一套多语言文案，是全仓唯一用 `isZh` 二分的文件。
- 改法：给模型看的标记固定用英文；示例改成占位符；给用户看的兜底文案由 app 注入。
- 工作量：小。把握：高。

**GEN-15 其他语言假设（小项）**
- 「是不是用户原话里的具体值」的地址识别只懂中文，是「规则加例外表」的形态（`C/learn/memory/UserUtterances.kt:154-174`，60 多个例外词）。
- 联系人会话名的未读数只认「(N条新消息)」（`C/proactive/ContactIdentity.kt:37`，类注释明写「见到一种补一种」）；英文或繁体界面每多一条未读就变成一个新联系人。按结构认：括号里是数字加至多几个非数字字符。
- App「种类」说法只有简、繁、英（`C/learn/knowledge/AppCandidates.kt:7-24`），优先级低。
- 网站名截到 12 个 UTF-16 单元，按中文定的（`A/browser/SiteLooks.kt:150,199`），「Stack Overflow」会被存成「Stack Overflo」，丢的是数据。改了网格里的字会变，是否算界面变化待定。
- `A/skydive/ui/SkydiveHome.kt:233,249,251` 三处直接写中英拼接，`strings_skydive.xml` 已存在，是漏了；`A/about/ui/LicensesScreen.kt` 约 11 处条目名写死。

### 2.2 应用、场景与服务商维度

**GEN-16 通用循环里写死 5 个中国 App 和 12306 分支**（已复核）
- 位置：`C/agent/TaskStages.kt:118-124`（高德、大众点评、小红书、携程、12306 的包名）、`:176-183`（按「退票、改签、买票」正则贴标签）、`:114`（标签白名单以查票、订票打头）；`P/roles/task_stages.md` 重复同一份标签表。来源 `de8088a59`（#716）。
- 改法：删掉 `commonApps` 和 12306 分支，App 名只来自已装列表和知识条目（`stageAppNames` 已在合并这两者）。
- 标签白名单要留（codex 复核后修正）：`:72-74` 注明只有审过的通用标签才进折叠后公开可见的通知，`TaskStagesTest.kt:153-155` 专门验证「张先生」这类内容只显示序号。原稿「让模型按用户语言给、代码只限长度」会把任务里的私人内容放进通知，也改了可见内容。可做的是把白名单里的票务专用词（查票、订票、退票、改签、Tickets、Refund）去掉，其余语言的通用标签按 GEN-1 的词库补。
- 工作量：小。把握：高。

**GEN-17 `principles.md` 两条只对中文电商成立的规则放在通用层**
- 位置：`P/system/principles.md:126-128`（「买, 下单, 购买, 付款 or 拍下」）、`:90-91`（「助力, 砍价, 拼团」）。
- 改法：126-128 并进 `:49-51` 用语义表述；90-91 改成「需要别人参与才能完成的步骤到此为止」。
- 工作量：小。把握：高。

**GEN-18 DeepSeek 谷时写进核心**
- 位置：`C/general/ScheduleTask.kt:76,79` 的工具 schema 对所有用户都带这段说明；`C/trigger/ExecutionWindow.kt:29-38`、`PlanEditor.kt:15`；`Triggers.kt:413-414` 改时区时按值相等识别这个窗口。
- 改法：谷时窗口挪进服务商预设数据，当前主模型的服务商有谷时才在 schema 里出现。枚举名和存量数据不动。
- 工作量：小到中。把握：高。

**GEN-19 实时通话的通用接口用火山的类型写**
- 位置：`A/calls/CallRealtimeProvider.kt:6-13,56-60`（`Flow<VolcRealtimeEvent>`、`VolcRealtimeCredentials`）；`A/calls/VolcRealtimeClient.kt:173` 之后 9 处 `if (openAi)`；Gemini Live 另写 627 行（`A/voice/vendors/GeminiLiveRealtime.kt`），把连接、超时、关闭看门狗又实现一遍。
- 连带：会话能做什么靠协议名在会话外再判一遍（`A/calls/PhoneDesk.kt:254` 注释「和各会话的 sendCue 保持一致」是手工同步；`A/voicecall/ui/VoiceCallController.kt:356-376` 绕过 registry 直接 new 客户端；`A/calls/briefing/VoiceBriefingController.kt:91-93` 写死火山）。
- 改法：分两步。先把事件、凭据、异常改成中性名字（纯改名）；再抽 `RealtimeSocketSession` 基类管阶段、发送队列、背压、关闭看门狗，三家只写编解码。会话上声明 `supportsCue` 等能力，调用方读它。
- 工作量：大。把握：高。

**GEN-20 实时通话和流式识别的 WebSocket 不走代理**（已复核）
- 位置：`VolcRealtimeClient.kt:155-158`、`GeminiLiveRealtime.kt:234-237`、`A/voice/StreamingAsr.kt:35-37` 自建 `OkHttpClient.Builder()`，没经 `NetProxy.shared.client`。对话、TTS、STT 的 REST 走的是带代理的 `ProviderStore.modelHttp`。
- 后果：靠代理才连得上的用户，聊天和朗读能用，实时通话连不上。
- 工作量：小。把握：高（是否有意为低延迟绕开，待确认）。

**GEN-21 「是不是 OpenAI 官方地址」散在 6 处**
- 位置：`C/model/OpenAiSpeechModel.kt:110,155`、`C/model/OpenAiVideos.kt:49`、`C/model/ResponsesModel.kt:165`、`A/settings/ProviderTypes.kt:139`、`A/calls/OpenAiCallProtocol.kt:68`、`A/voice/model/RetiredVoiceModels.kt:28`。写法各不相同。
- 后果：Azure OpenAI、官方反代、企业网关在这 6 处都被当成「兼容服务」。`OpenAiCallProtocol.kt:67-68,92` 对非官方主机不指定转写模型（仍发 `transcription` 对象），并据此把连接超时放到 60 秒；百炼这类云端兼容服务不指定模型时能否拿到转写，需要实测（codex 复核后修正：原稿写成「必然拿不到」）。
- 改法：收成一个判断函数；进一步做成预设或模型上的能力字段。
- 工作量：中。把握：高。

**GEN-22 模型名前缀决定请求形状和能力**
- 位置：`A/voice/Transcriber.kt:152-153`（`gpt-transcribe`）、`A/voice/vendors/VendorStt.kt:154`（`qwen3-asr`）、`A/voice/BailianProtocol.kt:40`、`C/model/VendorVideos.kt:110`、`C/model/VendorImages.kt:38-42`（`wan2.7`、名字含 `edit`）、`A/voice/vendors/VendorModelLists.kt:89-121`。
- 后果：网关给模型加前缀、出带日期的新版本、换代改名，就落到错误分支。
- 改法：做成 binding 上的字段；名字匹配只留作「表里没有时的猜测」，集中在一处。
- 工作量：中。把握：中高。

**GEN-23 余额查询按预设名字符串分支，DeepSeek 地址别名分三处**
- 位置：`A/settings/AllowanceRoute.kt:23-29`；`C/model/usage/DeepSeekPricing.kt:45`；`A/settings/ProviderPresets.kt:38-48` 只认不带 `/v1` 的那一个。
- 后果：用户按官方文档填 `…/v1`，余额和价目认得出，预设认不出，思考档位、1M 窗口初值、出图和搜索能力都丢了。
- 改法：`ProviderPreset` 加 `aliases`，`Vendor` 加余额来源，三处都从表里取。
- 工作量：小。把握：高。

**GEN-24 费用估算只有 DeepSeek 一家，价目靠抓中文文档页**
- 位置：`C/model/usage/Pricing.kt:55`（`Tariffs.all = listOf(DeepSeekTariff)`）；`DeepSeekPricing.kt:46-67` 用正则匹配页面文字。
- 改法：`tools/models/refresh-catalog.py` 从 models.dev 生成目录时带上价格，做一个通用的静态 `Tariff`。
- 工作量：中。把握：中（价格字段覆盖度待确认）。

**GEN-25 新增渠道，登记表之外还要改约 9 处**（已复核其中一处）
- 文档只列了 4 处。没列的：`A/settings/ui/MessagingChannelsScreen.kt:35-44,105-125`（每渠道一组具名参数）；`C/cap/channel/ChannelOwnerCapability.kt:96`（schema 写死四个渠道名，第五个不加进去模型就选不了）；同文件 `:71` 和 `C/assembly/DeskToolIndex.kt:49` 的渠道名单；`A/MikaApp.kt:120-147`。
- 改法：入口页和连接计数遍历 `app.channels.all`（界面不变）；枚举从 `port.channels()` 取；备份项由 `ChannelRuntime` 暴露。
- 工作量：小到中。把握：高。

**GEN-26 通知有两条读取路径，规则不同**
- 主动学习：`A/proactive/NoticeMapper.kt` → `NoticeFilter`，清洗控制字符，丢 ongoing、分组摘要、前台服务，过禁用名单，自身包按前缀判。
- 小应用数据来源：`A/miniapp/NoticeFeedDispatcher.kt:271-290` 自己取字段，不清洗、不丢、不看禁用名单，自身包判等是 `pkg == context.packageName`（.dev 和正式版并存时会互读）。
- 后果（推断，未真机验证）：进度通知每次改字就可能被同一正则反复写入；分组摘要会和子通知各命中一次。
- 改法：两边共用读取、清洗和「系统特征」那一关。
- 工作量：中。把握：中到高。

**GEN-27 聊天通知按包名拆（QQ 四个包名加微信）**
- 位置：`C/proactive/NoticeShapes.kt:25-37`。类注释自述两种是「没在真机上看到过、猜的」，还有已知误判。
- 改法：触发条件换成通用信号（`CATEGORY_MESSAGE`、没有会话样式、正文形如「名字: 内容」），包名表降级成「已核实写法」的覆盖项。
- 工作量：中。把握：中（需要真机样本）。

### 2.3 设备与系统维度

**GEN-28 安卓 10 启动 App 走慢路**（已复核）
- 位置：`A/cap/phone/shell/ShellService.kt:93-95` 只认 12 参数的 `startActivityAsUser`，安卓 10 是 11 个，而 minSdk 是 29。
- 后果（codex 复核后修正）：安卓 10 上走到这个反射的启动会抛异常、打警告，再退到 `am start`，更慢、结果码更粗。不是每次启动都这样：`ShellLaunchOps.kt:88-101` 恢复旧任务、跨用户桌面启动可以提前成功；分享（`:309-331`）也受影响，系统动作（`:349-361`）可退到 PendingIntent。
- 改法：按参数个数 11 或 12 组参数，和 `ShellLaunchOps.kt:115-117` 同一写法。
- 工作量：小。把握：中高（未在安卓 10 真机验证）。

**GEN-29 沙箱只支持 arm64-v8a**（已复核）
- 位置：`A/cap/sandbox/RootfsInstaller.kt:213`、`SandboxState.kt:119`。
- 后果：x86_64 和纯 32 位 ARM 机上整个沙箱能力不可用。
- 改法：`tools/sandbox` 增出 x86_64 的包。架构限制本身已经写明了（`docs/dev/capabilities.md:348`、`A/selfcheck/AndroidSelfCheck.kt:662`），不用再补。
- 工作量：大（构建和包体）。把握：高。

**GEN-30 「桌面」这组包有四处、两种定义**
- 位置：`A/cap/phone/a11y/UserAppHandoff.kt:21-26` 只取默认桌面（注释写明全列会把设置当成桌面），每次调用都重新解析；`ScreenSpill.kt:71-80`、`MainSplashSkip.kt:35-38`、`ScreenAccessibility.kt:110-116` 取全部，是 `by lazy`，用户中途换默认桌面不刷新。
- 改法（codex 复核后修正）：两种定义职责不同（一个判「是不是桌面」，一个收集导航来源），不能合成同一个集合。可以共用查询实现，对外给「默认桌面」和「全部 HOME 处理者」两个结果，并让后三处能刷新。
- 工作量：小。把握：代码事实高；设置是否出现在查询结果里为中。

**GEN-31 「系统没带无线调试」按品牌判**
- 位置：`A/cap/phone/setup/DeveloperSettings.kt:43-48`。走了 DeviceProfile，合规，但只覆盖华为；同源的老荣耀或别的删掉这项的 ROM 仍会被引导去开一个不存在的开关。
- 改法：探测确认页组件能否解析，品牌名单留作兜底。
- 工作量：小到中。把握：中（探测办法需真机确认）。

**GEN-32 小项**
- 开屏跳过的定向 id 名单偏国内广告 SDK（`A/cap/phone/a11y/SplashScan.kt:107`）；首次没命中时做一次限量宽搜，按 `SKIP_ID` 正则匹配后写进 `SplashButtons`。
- 口袋模式暗光阈值写死且重复（`A/pocket/PocketGuardManager.kt:126,135` 两处 `lux < 5f`）。
- 应用内通话采样率写死（`A/voicecall/VoiceCallAudio.kt:138,146,207`、`A/voice/PcmRecorder.kt:55-61`），运营商电话那条路是读会话声明的；目前四种会话恰好一致，只是隐患。
- 小应用运行时的时区在进程启动时定死（`A/miniapp/MiniApps.kt:65`），跨时区后「今天」按旧时区算；改成提供器。
- 内置搜索引擎只按写死的前缀认搜索结果页（`A/browser/SearchEngine.kt:38-52`），必应跳地区域名、参数不在首位就认不出；按可注册域名加参数名解析。
- 沙箱 DNS 兜底写死 1.1.1.1 和 8.8.8.8（`A/cap/sandbox/AndroidSandbox.kt:64`），那时在部分网络不通且看不出原因。
- 验证码按服务商域名清单认（`C/cap/web/WebBarrier.kt:25-29`），有兜底，不严重；清单可挪进资源数据。
- 锁屏一律按 `com.android.systemui` 认（`A/device/SystemPackages.kt:6`），是否有 ROM 把凭据页放在别的包里待确认。

## 3. 特例补丁

### 3.1 渠道：一家修完再修另一家

**CASE-1 入站判定分散在四个渠道**
- 提交史：`0b10573f1` 微信修引用附件 → `1775070d3` Telegram、Discord 补同样修复（注释直接写「#1535 给微信修的同一形态」）；`d2db0a96c` 与 `33a134637` 是同一个混发问题分两次修；`f102d7007` Telegram 补 429；`d1eba7e15` Telegram 补「不收的 pending 要确认丢弃」。
- 根因：`ChannelInbox.verdict`（`A/channel/ChannelInbox.kt:77-79`）只有 Discord、Slack 在用；微信、Telegram 各自拼条件。
- 改法：入站消息先归一成共用的 `InboundMessage`（文本、自带图片、其他附件、被引用的内容），判定、落盘、分发整条流水线放进 `ChannelInbox`，各渠道只写协议映射和下载。
- 工作量：大（可分渠道逐步迁）。把握：高。

**CASE-2 四个渠道的 HTTP 出口各写一份**
- 位置：`C/cap/discord/DiscordApi.kt:329-367`、`C/cap/slack/SlackApi.kt:401-428`、`C/cap/telegram/TelegramApi.kt:346-360`、`C/cap/wechat/WechatApi.kt:262-281`。
- 不一致：
  - 结果分类按异常类型定（`C/run/Channel.kt:99-104`），各家抛什么不一致（codex 复核后修正，原稿「另三家非 2xx 都记 Uncertain」不对）：Discord 非 2xx 一律抛拒绝类异常，记 Failed；Slack 的 401 记 Failed（`SlackApi.kt:124-127,411-413`），其余非 2xx 记 Uncertain；Telegram 能解析出错误码和说明的拒绝记 Failed（`TelegramApi.kt:176-182,350-358`），没有结构化错误体的记 Uncertain，这种 429 连重试分支都进不去。
  - 429 等待时长三套；Discord 把 `retry_after` 塞进异常 message 再解析回来。
  - 微信没有限流重试。
  - Discord、Slack 的 REST 是阻塞的 `execute()`（`DiscordApi.kt:345,308`、`SlackApi.kt:404,373`），网络切换时取消不掉，20MB 下载要等读超时。
  - 带大小上限的下载写了四遍。
- 改法：一个共用执行器，可取消、429 等一次重发、统一三分类、带上限读取。各家只提供怎么读错误码和 `retry_after`。
- 工作量：中。把握：高。

**CASE-3 四个 Store 平行实现**
- 位置：`A/wechat/WechatStore.kt`、`A/telegram/TelegramStore.kt`、`A/discord/DiscordStore.kt`、`A/slack/SlackStore.kt`。微信与 Telegram 84 行逐字相同，Discord 与 Slack 105 行。
- 连带：每条入站消息整份重写 state.json 多次。Discord 是来源、pending、确认各一次；微信单条一批时可到四次（上下文、pending、确认，加按批写的游标，`WechatStore.kt:122-166`、`WechatChannel.kt:153`）。
- 改法：抽 `ChannelLedger`（pending、acknowledged、去重、原子落盘）和加密凭证文件，各 Store 只留协议游标。
- 工作量：中。把握：高。

**CASE-4 `Channel.send` 骨架四家各抄，细节已漂移**
- 空白正文：Discord、Slack、Telegram 三家都是跳过并回 Delivered（实现位置不同，结果相同）；只有微信照发空消息（`WechatApi.kt:216`）。（codex 复核后修正：原稿把 Telegram 写成独有问题。）
- 「排队到真发之间换绑」的二次复查只有微信、Telegram 有；耗时日志只有这两家有。
- 发图校验三套规则；Telegram 文件名写死 `mika-image.png`，实际可能是 jpg。
- 「被引用消息」进提示词的方式四家三样，微信直接不要引用文字。
- 改法：`ChannelSender` 模板加共用的出站图片读取和引用拼接。
- 工作量：中。把握：高。

**CASE-5 微信 pending 重投留着 Telegram 已修掉的早退**（已复核）
- 位置：`A/wechat/WechatChannel.kt:101-104`，pending 里有一条不接受就整轮返回，不取新消息。另三家是确认丢弃。
- 影响（codex 复核后修正）：形态和 Telegram 修掉的那个相同，但没有证据表明正常操作能产生持续不匹配的 pending：`WechatStore.kt:50-65,94-99,122-145` 换账号时清空账本、写入前检查绑定，微信也没有群聊开关。只算线索。
- 改的时候要留意：同一个条件里还有换绑、停止时让旧请求失效的判断（`:102,174-175`），那部分的早退是有用的，不能一起改成确认丢弃。
- 工作量：小。把握：低到中。

**CASE-6 「先落盘、下载另起协程」只有 Slack 做了**
- `15f863d30` 只改了 Slack；Discord 仍在网关事件回调里直接下载图片（`A/discord/DiscordRuntime.kt:99`）。是否耽误心跳待确认。

粗估：四渠道 app 侧约 5000 行，可并掉 1200–1500 行。设置页的重复（Discord 与 Slack 311 行相同）属界面代码，合并不改外观但回归面大，放最后。

### 3.2 模型适配器：四套各写一遍

**CASE-7 「不认的可选字段去掉再发」三套，Gemini 没有**
- 位置：`C/model/OpenAiCompatModel.kt:149-167`（集合式，认 400/422，记忆）；`AnthropicModel.kt:130-137`（单布尔，只认 400）；`ResponsesModel.kt:126-134`（三个布尔）。
- 连带：思考块签名失效的恢复只有 Anthropic 有（`:118-124`）。Anthropic 的 `max_tokens` 是必填，上限未知时取 `OutputLimit.of`（`AnthropicModel.kt:69`），即默认值再限在窗口四分之一以内，被拒没有恢复路径。（codex 复核后修正：原稿写成「固定发 32000」，实际 32k 窗口只会给 8k。）
- 改法：共用的 `OptionalFields(names, statuses = {400, 422})`。
- 工作量：中。把握：机制重复高。

**CASE-8 同一种错四个适配器分类不同**
- 413：Anthropic、Gemini 直接算「上下文过长」；Chat Completions、Responses 要先命中更具体的错误码，没命中才落到通用的 `Server(413)`。
- `insufficient_quota`：Chat Completions 和 Responses（`ResponsesModel.kt:246-248`）认，Anthropic、Gemini 不认。（codex 复核后修正：原稿写成只有一家认。）
- 正文里的「try again in Ns」：Anthropic、Responses 不读。
- 后果：同一个网关换一种协议接，压缩、重试、换 Key 的行为就变了。
- 改法：`ModelHttp` 里做公共映射，各协议只补特有的几条。
- 工作量：小到中。把握：高。

**CASE-9 工具调用标记泄漏的修复只接在一个适配器上**
- 位置：`LeakedToolMarkup.repair / stripMarkup` 在生产代码里只有 3 处调用，都在 `OpenAiCompatModel.kt:382,475,497`。
- 后果：它修的是模型的毛病，不是协议的毛病。DeepSeek 走 Anthropic 兼容地址时乱码原样进界面和历史。
- 改法：挪到四个适配器共同的出口；格式做成可登记的表。
- 风险（codex 复核补充）：`LeakedToolMarkup.kt:18-25,108-132` 会把正文里的调用标记还原成可执行的 `ToolCall`，推广到四家会改变执行语义；Anthropic、Responses 的流式预览已经提前发出（`AnthropicModel.kt:353,363`、`ResponsesModel.kt:299-301`），只改共同出口挡不住预览里的泄漏。另三种协议上是否真出现过泄漏没有实例，先拿到实例再动。
- 工作量：中。把握：中。

**CASE-10 建模型的装配逻辑抄了两份，漏了价目**（已复核）
- 位置：`A/settings/ProviderServices.kt:79-110` 带 `tariff`；`A/settings/ProviderModelFactory.kt:196-228` 几乎逐行相同但 `:209` 没有。
- 后果：任务转到备援模型后用量按「没有价目」记。
- 改法：最小的改法是给 `:209` 补上 `tariff`。合并两份要保留备援一侧的差异（`ProviderModelFactory.kt:212,220,242-246` 的强制视觉能力、推理档位过滤、任务级覆盖），不能直接改成调用前者（codex 复核补充）。
- 工作量：小。把握：高。

**CASE-11 `stream_options` 被拒不记忆**
- 位置：`OpenAiCompatModel.kt:120-124`；`:132` 正文含 `stream` 的 400 会退回非流式（已有 `!streamForToolCalls` 防止来回重试），匹配偏宽。
- 后果：不认用量选项的网关每次流式请求先白挨一个 400。
- 改法（codex 复核后修正）：让 `stream_options` 的拒绝能被记住。只把名字加进 `OPTIONAL_FIELDS` 不够，`:152-157,188-190` 分别控制实际发送的字段和用量选项，两处都要接。「不支持流式」的判断不能只看 `error.param`，`MeteredHttpTest.kt:99` 覆盖了纯文本拒绝，要一并保留。
- 工作量：小。把握：高。

**CASE-12 四个适配器里同一段代码各抄一份**
- 「流式请求却回了整份 JSON」的收尾、看不了图时的占位文字、工具 schema 解析。
- System 消息并进 system 文本只有 Anthropic 和 Gemini 两家做，过滤条件还不一样（`isNotEmpty` 对 `isNotBlank`）；另两家保留消息位置，是协议差异。
- 一家网关的 camelCase 怪癖只修了非流式那一半（`OpenAiCompatModel.kt:347-403`）。
- 工作量：小。把握：高。

### 3.3 手机操作

**CASE-13 Skydive 自带一套平行的屏幕操作**
- 位置：`A/cap/phone/skydive/SkydiveStage.kt:55-177`，自己实现了一个 `ScreenPort`。打字是自己的一套加 `Thread.sleep(60)×4`，粘贴和设置文字后有变化检查（`:119-131,173-177`），但没有 `TextInput` 那样的精确内容核对和 Ctrl+V 结果确认；手势只取第一根手指。
- codex 复核后修正的两点：
  - 键盘遮挡检查不算遗漏。`C/cap/phone/skydive/SkydiveProtocol.kt:42-48` 规定虚拟屏不弹软键盘，`docs/dev/capabilities.md:233` 写明实时操控直接注入，是有意的设计。
  - 滚动不是固定屏幕正中。实际的 Scroll 指令走 `C/cap/phone/skydive/SkydiveDriver.kt:86-94,160-169`，从光标位置起手。那里有一个更实在的问题，见 §7 第 1 条。
- 改法：把 `TextInput` 依赖的最小面抽成接口，Skydive 复用打字的读回核对和多指手势。
- 工作量：中到大。把握：中。

**CASE-14 两个设置页导航器互为复制品，已分叉**
- 位置：`A/cap/phone/setup/DeveloperOptionsNavigator.kt` 与 `WirelessPairingNavigator.kt`。
- 分叉：弹窗识别不同，后者不含 `password_entry`、`pinEntry` 等，遇到凭据确认页不会停；设置包解析三种写法；后者有 OriginOS 的开关触点处理，前者没有。
- 改法：抽 `SettingsPageDriver`，两个导航器只留状态机。
- 工作量：中。把握：高。

**CASE-15 锁屏凭据页识别是四次修复叠出来的三条并行路径**（待确认）
- 位置：`A/device/KeyguardFields.kt:12-24`、`A/device/KeyguardPinPad.kt`。提交 `b275733f6`、`5710b50fa`、`d23dc2552`、`0a553e2bc`。
- 最通用的规则已存在（数字键盘几何识别），可考虑以它为主规则。能否等价替换需要那几个机型回归。
- 工作量：中。把握：低到中。

### 3.4 付款闸与提示词

**CASE-16 职位名里的「支付」被当成付款，补了职业名正则**
- 位置：`IrreversibleDetector.kt:128-133,368-376`（`FINANCIAL_JOB` 加两张反例表），提交 `b70b1cf20`；测试 `FinancialJobTitleTest` 钉了 13 个具体职位名。
- 根因：强词出现在任意元素名里就算。同一根因还养出 STATUS_PREFIXES / SUFFIXES、PAYMENT_ADS、EXCLUDED、ORDER_CONTEXT 四张排除表。
- 改法：强词只在被点元素本身是动作控件时判，列表行、标题、正文不判。
- 风险（codex 复核补充）：`:379-384` 已有限长；`:483-487,541-543` 特意支持「无名可点容器里的不可点文字」这种付款按钮，简单收成「可点的短名按钮」会漏掉现有识别。排除表能删多少要靠 `IrreversibleDetectorTest` 的回归说话，不能预设「多数可删」。同 GEN-2，只能加覆盖面，不能收窄。
- 招聘场景的「沟通、投递、打招呼」词表（`:86-98`）同理，可由 App 知识声明。
- 工作量：中。把握：中高。

**CASE-17 同一条规则在提示词里写了三四遍**
- 「问有没有 vs 找不到」：`principles.md:203-209`、`capabilities/general.md:2-5`、`feedback/loop.md:40-41` 等五处。
- 「请稍候不是障碍」：`principles.md:191-192`、`phone.md:111-113`、`web.md:33`。
- 「登录墙、短信码、CAPTCHA 交接」：四处。
- 「只有付款、拨号、卸载要问」：两处。
- 后果：每轮系统提示词都带着重复（system 17KB、capabilities 52KB），各处措辞已漂移。
- 改法：一般规则只留在 principles；能力段只写本能力特有的那一步；反馈里引用不重述。
- 工作量：小。把握：高。

**CASE-18 能力段里的中文例词是个案痕迹**
- `phone.md:123`「(操作频繁, 环境异常)」、`web.md:47`「在售 N 家」、`image.md:15`、`principles.md:205`。换成描述性说法。

**CASE-19 给模型看的固定文字仍散在代码里**
- 违反 `P/README.md` 第一句。位置：`AgentLoop.kt:541,640`、`ContextCompressor.kt:372-373`、`HistoryPruner.kt:31-36`、`ContextBuilder.kt:285-290`、`C/frontdesk/DeskBrain.kt:434-470`、`DeskTools.kt:27-45`（英文 schema 里夹一句中文）、`DeskBackground.kt:18-20`。
- 改法：挪进 `feedback/loop.md` 或新开 `feedback/desk.md`，进金样审查。
- 工作量：小。把握：高。

### 3.5 散落的小工具

**CASE-20 模型回的 JSON 解析有六套**（已复核）
- `C/model/ModelJson.kt`（容错、可重问）；`C/agent/OutcomeJudge.kt:89-106`；`C/proactive/ReplyJson.kt`；`C/learn/skills/SkillDrafter.kt:161-167`；三处最脆的 `removePrefix("```json")`：`C/agent/TaskStages.kt:63`、`C/trigger/ConditionOutcome.kt:21`、`C/screen/vision/Locator.kt:290`。
- 后果：模型先说一句再给 JSON 时，条件触发判定、阶段规划直接失败。看图定位受影响小一些：`Locator.kt:62-64,289-295` 对具名的 `bbox_2d` 用非锚定查找，允许前文，只有裸数组才要求整串匹配。
- 改法：`ModelJson` 加 `firstArray` / `lastObject`，其余全部改调它。
- 工作量：小。把握：高。

**CASE-21 「轻量模型问一次」的套路各写一遍**
- 主模型加备援加超时加吞异常加解析，在 `StopSummary.kt:52-67`、`OutcomeJudge.kt:56-71`、`TaskStages.kt:52-62`、`C/learn/replay/RouteMatcher.kt:85-92`、`C/proactive/Notice*.kt` 五处、`DeskBrain.kt:287` 各一份，超时 6s 到 30s 不等，失败处理也各不相同：多数是静默 null，`DeskBrain` 记了日志，`OutcomeJudge` 试备援后返回 Unknown。
- 改法：抽 `RoleCall(model, fallback, timeout).ask(role, input, parse)`，失败原因统一发 RunEvent。
- 工作量：小到中。把握：高。

**CASE-22 文字截短劈开 emoji 修过三次，裸 `take(n)` 仍散在各处**
- 修复提交 `3f93c19fd`、`a00770c41`、`889d013b0`；通用函数 `C/model/TextCut.kt:7` 的 `takeWhole`。
- 仍在用裸 `take` 的约 43 处，如 `C/export/ExportDocumentBuilder.kt:119`、`A/chat/ConversationTitler.kt:49`、`C/cap/sandbox/SandboxTools.kt:260,263`、`C/cap/web/Interact.kt:141`。
- 另有十几份私有 `clip` / `cut`，省略号写法不一。
- 改法：给用户看和落盘的截短换成 `takeWhole`，并在 `RepoRulesTest` 加规则禁止对 String 用 `take(Int)`（留白名单）。`takeWhole` 在上限为 1、首字符是代理对时不退一格（`TextCut.kt:4-12`），`A/settings/ui/models/ModelsScreen.kt:105` 这类取首字符的地方换了也没用，要按字素取。
- 工作量：小。把握：高。

**CASE-23 MediaStore 写入流程复制了 8 到 9 份**
- 带 `cleanPending` 的六份合计 516 行：`A/cap/sandbox/ShareExporter.kt`、`A/cap/image/ImageExporter.kt`、`A/cap/audio/AudioExporter.kt`、`A/media/AudioShareExporter.kt`、`A/media/ShareFileExporter.kt`、`A/media/VideoExporter.kt`。另三份：`A/browser/AuthenticatedBrowserDownloads.kt:45-110`、`A/cap/phonedata/SystemAudioData.kt:31-43`、`A/about/QrImage.kt:19-34`。`A/StartupChores.kt:51-60` 为此排了 6 个启动清理。
- 行为已不一致：`SystemAudioData` 写入没有 try/catch，失败留空壳。lint 的 14 条 InlinedApi 也出自这里。
- 改法：抽 `MediaStoreWriter(collection, relativePath)`。
- 工作量：中。把握：高。

**CASE-24 文件名清洗有 4 套**
- `A/cap/web/WebDownloads.kt:395-447`、`A/cap/sandbox/Attachments.kt:55-67` 加 `C/cap/sandbox/ShareRules.kt:40-63`、`C/export/ExportNames.kt:8-60`（#698 单独为它修过）、`A/channel/ChannelImages.kt:145`（只留 ASCII，中文名全变下划线）。
- 改法：收进 `core/workspace/FileNames`，一套 `clean` 和一套 `fit`。
- 工作量：中。把握：高。

**CASE-25 按扩展名推 MIME 约 12 处，补丁只打在一处**
- `A/export/ConversationExportSource.kt:132-139` 单独补了 `md`、`json` 兜底，其余各自调 `MimeTypeMap`。
- 改法：一个 `Mimes.ofName(name)`，内部一张统一补充表。
- 工作量：小。把握：高。

**CASE-26 「哪些扩展名算图片」的集合有多份**（codex 复核后修正，价值下调）
- 位置：`A/ui/viewer/ViewerKind.kt:7`、`A/files/ui/LibraryFileType.kt:18`（多了 svg、avif、tiff）、`C/export/ExportDocumentBuilder.kt:175`、`A/channel/InboundImages.kt:30,60`、`A/task/ResultDelivery.kt:15`、`A/telegram/TelegramImageFiles.kt:187`。
- 原稿的两处错：`A/frontdesk/DeskResultFiles.kt:19` 列的是文本扩展名，不是图片；`.heic` 在导出里就是图片（`ExportDocumentBuilder.kt:175` 含 heic、heif），「导出时当普通附件」的例子不成立。
- 判断也要收：能展示、能导出、能交给模型、能经某个渠道发送是不同的能力，集合不同不等于实现漂移。`ResultDelivery` 和 `TelegramImageFiles` 两份完全相同，可以合；其余只值得把「基础图片扩展名」提成一个常量，各处在它上面加减。
- 工作量：小。把握：中。

**CASE-27 「网站 <域名>」协议字符串定义了 7 次**
- `A/chat/ui/ChatEvidence.kt:11`、`A/chat/ui/SourceViewModel.kt:51`、`A/capsule/CapsuleThread.kt:184`、`A/browser/ui/BrowserPageAsk.kt:406`、`C/learn/memory/TaskMemoryRecorder.kt:107`、`C/agent/StopSummary.kt:239`、`C/learn/skills/SkillDrafter.kt:135`；生成处在 `C/run/record/RunEvent.kt:311`。
- 问题：结构化的 `Place(kind=Site)` 被拍平成中文字符串落盘，再由 7 处各自猜回来。
- 改法：常量只留一处并提供 `siteOf(label)`；新记录带 kind 字段。活动行格式（`StopSummary.kt:117-134` 与 `TaskMemoryRecorder.kt:34-35`）一并抽出。
- 工作量：小。把握：高。

**CASE-28 其他重复**
- JSON 取字段的小函数约 45 处，语义有两种；`Json { ignoreUnknownKeys = true }` 实例 app 40 处、core 64 处。core 已有 `C/net/JsonFields.kt`，提成公共的。
- 「64K 缓冲、逐块查取消、超上限抛」的拷贝循环手写 8 处以上，`A/skills/SkillImportFlow.kt:138` 那份不可取消。
- 两条下载管线各写一遍「每跳按地址带 Cookie」（`A/cap/web/WebStack.kt:48`、`A/browser/AuthenticatedBrowserDownloads.kt:36`）。
- `dumpsys audio` 的播放器解析两份（`A/cap/phone/shell/AppsAfterTask.kt:73-81`、`AudiblePlayback.kt:38-69`）。
- 无障碍树遍历器多份，深度和上限各不相同。
- 采样解码写了 4 到 5 份；`A/chat/ui/SourceScreen.kt:102`、`A/task/ui/RunTimelineScreen.kt:399`、`A/task/ui/TaskPlaybackScreen.kt:218,236` 解整张截图。
- `HttpMcpClient` 里同一套代码写了两遍（`C/cap/mcp/HttpMcpClient.kt:118-162` 与 `:240-288`），握手时每个请求新建 client；SSE 解析另有第三份。
- 失败文案两份：`C/agent/FailureCode.kt:108-190` 的中文 fallback 与 `A/task/TaskFailureCopy.kt` 的资源版逐条平行。
- 两个同名的 `MiniAppTools`（`C/remote/` 与 `C/miniapp/`），参数校验各一份。
- 同名类型：`Risk` 两个（`C/action/Approval.kt:23`、`C/tool/AgentTool.kt:14`）；`sameSite` 两份。

### 3.6 触发器与对话存储

**CASE-29 计划编辑反复修「改了 A 丢了 B」**
- 提交：`c05b85b86`、`604fcd6c6`、`d61cab98d`、`a2fc9dbd4`、`744486a9f`、`7f563a677`。
- 根因：`TriggerDefinition`（`C/trigger/Triggers.kt:18-64`）把用户配置和运行状态放在同一个类里，编辑要走「定义 → 文本草稿（分钟精度）→ 重建定义」，再靠比对把状态找回来（`PlanEditor.kt:221-229`）。
- 连带：`rezone` 靠「时区字符串等于旧设备时区」猜「跟随设备」（`Triggers.kt:409-410`），用户明确钉在某时区而那恰好是当时设备时区时会被搬走。
- 改法：拆成 `TriggerSpec` 和 `TriggerState`；sidecar 里显式存 `followsDevice`。
- 工作量：中到大。把握：中。

**CASE-30 对话旁挂文件（14 种后缀）没有登记表**
- 位置：`A/chat/ConversationStore.kt:379-383`（删除手工列后缀）、`:274-282`（索引又列一遍）、`:1146`（`title_auto` 为了顺带删改用另一套命名）。标题、置顶、归档等用非原子的 `writeText`，被杀会留空文件。
- 改法：一张 `Sidecar` 表（后缀、是否原子），删除、索引、写入统一查表。盘上格式不变。
- 工作量：中。把握：高。

## 4. 死代码与架构清理

### 4.1 三块大的，需要拍板

**DEAD-1 收尾核查链在产品路径上不可达**（已复核，旧 CLEAN-2）
- 证据：`A/task/RunAgentStage.kt:113`、`RunToolStage.kt:142` 写死 `reviewFinalAnswer = false`；`C/agent/AgentLoop.kt:174` 默认值却是 true；main 里没有任何地方构造 `Verifier`。
- 只在测试里跑的：`C/safety/verify/Verifier.kt`（317 行）、`P/roles/verifier.md`、`C/agent/AnswerReview.kt:60-87`、`AgentLoopFinish.kt:104-117` 的退回分支、`TurnPolicy.unconfirmed`、三个反馈键、`AgentLoop.VERIFYING_NOTE` / `UNCONFIRMED_NOTE`；测试 `VerifierTest`（327 行）等。
- 过期说法：`AgentLoop.kt:124` 注释「产品路径必须给」；`capabilities/general.md:15-17` 一句产品里已不成立的提示词。
- 选项：不恢复就删（保留 `Grounding`、`EvidenceLedger` 和旧事件的反序列化）；要留就挪到评测侧，提示词不进 APK，core 默认值改成 false。
- 不能整文件删（codex 复核补充）：`Verifier.kt:64` 定义的 `Evidence` 类在产品路径上仍被构造，调用链 `AgentLoopFinish.kt:99-102` → `AnswerReview.kt:44-45` → `C/tool/ToolDispatcher.kt:416-420`。删之前先把 `Evidence` 挪出去。
- 待确认：评测是否仍依赖它。

**DEAD-2 主动学习的管理操作无调用方**（旧 CLEAN-1）
- 「Mika 知道了什么」页下线后：`A/proactive/LearnDigestOps.kt:126,189,282,294`、`LearnTopicOps.kt:21,50,135,148-158`、`LearnJournalOps.kt:127`、`LearnRunner.kt:120-144` 七个 StateFlow。
- `A/proactive/ProactiveRuntime.kt:135,138` 写死 `sensitive = { false }`、`digest = { true }`。走不到的只是「允许敏感推断」那个方向；敏感内容的过滤本身在跑（`LearnDistill.kt:166,176` 传策略，`C/proactive/TopicPool.kt:182,191`、`ContactPool.kt:192` 执行），不能当成整条分支删。（codex 复核后修正措辞。）
- `budgetChanged`、`C/model/usage/ProactiveBudget.kt:60` 的 `limitOf` 是预算设置下线后的残留。
- 测试 `LearnRunnerTest.kt`（3384 行）大量在测这些。
- 要定的：还做不做这类界面。

**DEAD-3 语音新旧双路径**（旧 ARCH-4）
- `migrated` 在 App 里命中 68 行、23 个文件，这个数里混着和语音无关的迁移标记（`DeviceAccessSettings.kt` 的 `vdl_migrated`、`PlainData.kt` 的标记等），语音双路径的条件分叉约 24 处；`TtsProtocol` 两份同名枚举（`A/settings/VoiceSettings.kt:20`、`A/voice/model/VoiceCatalog.kt:68`）。
- `CallVoiceProtocol` 与 `RealtimeProtocol` 一一对应，靠转换层接；旧的 `CallVoiceProfileStore` 仍在运行路径上；新的 `SttAdapter` 要翻回旧的 `SpeechEngineSpec`。
- `f5d469831`、`9f662adee` 是两套身份对不上的 bug（`49cbb2e2d` 修的是目录内的失效选择，不算这一类）。
- 改法：运行路径只认目录的 `VoiceModel` 和 binding，旧档案只留在迁移里。
- 风险（codex 复核补充）：`A/voice/model/VoiceModelEnvironment.kt:87-109` 在迁移失败时保留旧行为，并用旧数据修复损坏的目录；`A/voice/VoiceInput.kt:55`、`A/calls/CallVoiceOps.kt:51,96` 实际依赖旧路径。要先解决失败恢复和老用户可用性，才能退役旧路径。
- 工作量：大。把握：中。
- 已做（第三批）：运行路径上的 `migrated` 分叉全部去掉（语音输入、文件转写、朗读、AI 电话、应用内语音通话、语音交代任务）。失败恢复改成投影：`LegacyVoiceProjection.of` 是「旧档案 → 目录条目」的纯函数，迁移把它写盘，迁移失败或目录读不出时 `VoiceModelEnvironment.projectLegacy` 把它放进内存里的目录，三种状态解析出的身份一样（`LegacyVoiceProjectionTest`）。`CallVoiceProtocol` 并进 `RealtimeProtocol`，两份 `TtsProtocol` 并成一份，旧名字只在读写旧文件时映射。留着的：没迁成时设置页仍是旧页面、改旧设置（`migrated` 只剩这些设置页分支在看）；`CallSettings` 旧凭据迁移、`migrateDefaultGreeting` 按截止线保留。

### 4.2 可立即安全删除

顶层声明 7189 个里，main 和测试都没人用的约 30 处、250 行。以下抽查过的标「已复核」。codex 把这一节逐项查过引用，原稿有四项不能按原样删，已改写或移到 §4.3。

1. `A/settings/ui/LanguagePromptDialog.kt:90` 的 `LanguagePromptDialog`（约 120 行，已复核）；`A/i18n/AppLanguage.kt:47-56,126` 的 `hasPrompted`、`markPrompted`、`KEY_PROMPTED`。`328dac9dd` 改成首次启动跟随系统后没删。同文件 `filterLanguages` 还在用，要留。要成组清：`markPrompted` 还被 `AppLanguage.kt:125-126` 的 `set()` 调用（写入的值没人读）；三个设备测试按字符串读写 `language_prompted`（`SidebarDestinationsDeviceTest.kt:28`、`InlineScreenControlDeviceTest.kt:37`、`PhysicalFoldDeviceTest.kt:43`，已复核），要一起改。
2. `A/ui/theme/Icons.kt` 的 `MikaIcons.Power`、`Steer`、`Hash`、`Sun`、`Smear`（已复核两个）。
3. 死文案常量：`PhoneSetupCopy.ROW_TITLE`、`ROW_SUBTITLE`、`REPAIR`、`REPAIR_SUBTITLE`；`ModelsCopy.ROLES`、`KIND`、`API_KEY`、`CHANGE`；`ChatCopy.KEPT_PAGE`；`CapsuleCopy.EXPAND`；`RunMetricsCopy.STATS_SUBTITLE`；`UsageCopy.settingsValue`；`GroundingCopy.GROUP`。删完连带清变成孤儿的字符串 key，再跑 `python3 tools/i18n/translations.py check`。清 key 前逐个再查引用：`settings_phone_ops`、`phone_repair`、`model_kind`、`cap_vision`、`capsule_expand` 还被别处直接用着，不能随包装常量一起删。
4. 零散：`A/mcp/ui/ConnectAiPages.kt` 的 `Danger` 和 `aiCount`；`ConversationStore.lastMessageAt`（已复核）；`MikaApp.runningCalls`（已复核）；`PluginErrors.INVALID_PACKAGE`；`MikaLinks.REPO_LABEL`；`ProcRunner.collect`；`RemoteOwnership.UNSCOPED`；`ConnectionWatch.isGone`；`SlackApi.historyAfter`（已复核）；`ExportIds.files`；`Feedback.has`。
5. `P/roles/app_classifier.md`：main 无加载点，只靠 `PromptLayoutTest.noOrphanFiles` 白名单留着（已复核），删时同步改白名单。
6. `CallVoiceProtocol.supportsInAppCall` 三个值都返回 true（已复核），注释还是旧的。`VoiceCallController.kt:191` 的判断可以去掉；`:292` 那个条件里还有 `profile == null`，只能去掉后半句，不能整个删。
7. `RepoRulesTest` 两个过期白名单项（`ProactiveLearnScreen.kt`、`personal`）；`app/lint-baseline.xml:3174` 指向已删文件，另有 15 处带个人路径，做完删除后重新生成。
8. `typealias TaskRegistry = TaskCenter`（注释自称「迁移期旧名称」），改两个测试的引用即可。
9. `A/cap/sandbox/SkillsSync.kt:63` 的旧标记清理行。
10. 小兜底：`DiscordApi.kt:348-350` 的空 403 分支。

### 4.3 需要先确认意图

- **`FeatureFlags.persona`**（已复核）：`setPersona` 只有测试调，没有界面能改。按恒开删掉的话，旧安装手动关过的怎么处理要定。
- **SpeedFlags 六项**（`inlineScreen`、`batchSteps`、`adaptiveVision`、`replay`、`lightSteps`、`tablesAtBirth`）：v6 升级一次性全开，设置里没入口，只有评测临时关。约 30 处判断。评测不做对比就逐项转正。
- **`SpeedFlags.deepLinks`**：已知有意推迟的功能，保留，不在清理范围。
- **「解除配对」**（旧 CLEAN-5）：`BuiltinShell.unpair`、`RecoveryPermissions.revokeAll` 在 main 无调用，`docs/dev/capabilities.md:80,97` 还在描述。有意下线还是入口丢了。
- **`releaseAnimations` 和 `AnimationHold` 还原一侧**（codex 复核后从「可立即删除」移来）：旧文档写「过一个版本可删」，但它仍在产品路径上，`A/task/TaskRun.kt:752` 每次任务收尾都调（已复核），`TaskRecovery.kt:205-266` 有多条恢复入口，`AnimationHoldTest` 还在验证恢复。过了多少个版本不能证明旧安装都已恢复，删不删要按「现在还有没有路径会关动画」来定。
- **`remoteUnlock`**（同上）：四个渠道都写 true，但接口默认是 false（`A/channel/RemoteChannels.kt:19-22`，已复核），`unlockCheck` 据此决定给不给解锁授权，`RemoteChannelsTest.kt:60-65` 专门验证没声明的渠道拿不到。它是「新渠道默认不能远程解锁」的保护，不是冗余字段，保留。
- **`A/cap/phone/shell/CallAudioPreflight.kt`**：`@Keep` 的手动诊断入口，全仓无调用，两轮都没定。
- **只有测试在用的约 45 个声明**。更像功能残留的：`WebHandover.showLogin`、`ProviderServices.proactiveModel`、`WebUrlPolicy.sameSite` / `sameOrigin`、`ScreenGraph.commonPrefix`、`ContextBuilder.clipBody`、`CdpCommands` 的三个方法。测试替身放在 main 的：`MemoryChildRunStore`、`ComponentLib`，可挪到 testFixtures。
- **`RetiredVoiceModels.shutdowns = emptyList()`**：整套到期停用机制目前空转，是为将来留的表。
- **`TEMP_COMPACTION_EVERY_ROUNDS`**（`A/settings/ProviderTypes.kt:165-169`）：注释写「验证通过后再删」，现在对所有模型一律 16 轮。定下来就改名去掉 TEMP。

不是死代码、别删：`A/shell/ScreenInspectMain.kt`、`HelperMain.kt`（CLI 按类名启动）；`KnowledgeIndex.main`（构建用）；`NioFdSys`、`SANDBOX_PACKAGES`；`C/eval/` 整包；各渠道 API 里 `@SerialName` 的字段；`a11y/`、`assist/`、`sandbox/`、`shell/`、`setup/` 清单入口包。

### 4.4 迁移代码

约 12 处一次性迁移没有统一登记，各用各的判定。项目才 8 周，建议先定一条「低于某版本不再直升」的线，再建一张迁移表（名字、引入版本、完成标记）放在 `StartupChores` 旁。

| 位置 | 引入 | 判断 |
|---|---|---|
| `AppLanguage.KEY_PROMPTED` | v0.1.50 | 弹窗已退役，现在就能删 |
| `SkillsSync.kt:63` | v0.1.0 | 可删 |
| `A/settings/NetProxyStore.kt` 的 `container-proxy.bin` | v0.1.32 | 首批 |
| `A/settings/ProviderPersistence.kt` 的 `repairStaleContextDefaults`、`migrateRoles` | v0.1.35 / v0.1.0 | 首批 |
| `A/task/RemoteTaskReceipts.kt:73` 的 `claimLegacy` | v0.1.38 | 首批 |
| `A/settings/WebSearchSettings.kt:68-90` 的 `LEGACY_*` | v0.1.39 | 首批 |
| `A/calls/CallSettings.kt:114`、`CallPolicy.migrateDefaultGreeting` | v0.1.40–41 | 跟 DEAD-3 一起定 |
| `releaseAnimations` | v0.1.52 | 仍在产品路径上，见 §4.3，不能按版本数删 |
| `A/chat/ui/ChatEvidence.kt:27` 的旧依据格式 | — | 列入保留期清单 |
| `migrateOwner`、`PersonalHistoryImport`、`PlainData.migrate`、`vdl_migrated`、`speed_defaults_applied_v6`、`LEGACY_NOTE` | v0.1.57 之后 | 新，留 |
| `C/tool/LegacyNames.kt`、`C/run/record/LegacyEvents.kt`、`TraceFiles` 旧格式 | v0.1.0 | 读旧记录要用，不是一次性迁移，留 |
| `WechatChannel.kt:179-188` 的 `LEGACY_IMAGE_PATH` | — | 旧账本清完即死代码 |

### 4.5 架构边界

`PackageDependencyTest` 守的规则没有被破。规则之外：

- **core 里低层引用高层**：`C/model/usage/ConversationUsage.kt:3-7` 引用 `agent` 和 `frontdesk`，文件放错层；`C/model/oauth/LoopbackCallback.kt:3` 引用 `device.adb.OwnListeningPorts`，通用端口工具放在 adb 包里。
- **`ToolContext` 是装着各功能端口的大包**：`C/tool/ToolContext.kt:15-63` 直接认识 `trigger`、`self`、`search`、`proactive` 的端口类型。
- **`cap/` 经 `applicationContext as MikaApp` 取业务对象**，包级规则拦不住，至少 10 处（已复核数量）：`A/cap/phone/skydive/AndroidSkydivePort.kt:23-24`、`SkydiveStage.kt:257-258`（这 4 处是新增的）、`A/cap/phonedata/NotificationData.kt:20`，以及用 `as?` 写法的 `A/cap/sandbox/AndroidSandbox.kt:153`、`A/cap/phone/a11y/ScreenAccessibility.kt:73,176,511`、`MikaInputMethod.kt:47`。应改成注入。
- **`capAllowed` 白名单比文档宽**：放行了 `settings`、`media`、`web`、`MikaApp`。按文档收紧，还是改文档。
- **`ShellCallAudio.kt`** 业务上属于 AI 通话，却放在手机操作的 shell 目录。
- **`FeatureFlags` 名不副实**：287 行里绝大部分是外观和胶囊的偏好。可只拆类不动存储。
- 包组之间双向依赖 27 对，文档没承诺单向，只登记。

### 4.6 文档与仓库卫生

- **`architecture.md` 目录表漏了 `A/skydive/`（1609 行）和 `A/diag/`**（顺带更正：`app/src/main` 下唯一的 Java 文件是 `org/webrtc/AnyH264EncoderFactory.java`，Skydive 的 WebRTC 在用，不是遗留；原稿说 `A/pocket/` 还剩一个 .java 是错的）；全文搜不到 skydive，`roadmap.md` 也没有。
- **`architecture.md:54`** 写 `companions/` 是「不进 APK」的三个配套，实际有第四个 `companions/tailscale`，且编进 APK（`libmikats.so` 7.9MB）。
- **`architecture.md:56`** 的 `tools/` 清单漏了 `tools/models`、`tools/release`、`tools/uyghur`。
- `docs/dev/persona.md:111` 还写 `RunSpec.disabledCapabilities`，代码里已不存在。
- **`openspec/changes` 两个未归档变更代码已落地，`tasks.md` 一条没勾**：`feat-annotated-quote`（0/31）可归档；`feat-screen-map`（0/53）确认 Task 10 后归档，`commonPrefix` 是接进回放还是删要定。
- `docs/dev` 的一次性快照仍在：两份 triage、`flashphone-v1.1.6-v1.1.12.md`、`miniapps-acceptance-2026-12-01.md`（按目录约定应在 `docs/design/acceptance/`）、`remote-device-access-check.md`。
- `docs/granted-folders.md` 没有英文版。
- **`docs/design/prototypes`**：127 个文件 19.5MB，只有 13 个被别处引用；`2026-11-25-empty-chat-greeting.html` 一个 11MB。
- **`docs/design/plans`** 31 份没有「已实现」标记或归档机制。
- 测已不存在行为的测试：随 DEAD-1、DEAD-2。`FeatureFlagsPersonaTest` 测的开关还在被读（只是没有界面能改），`PhoneSetupCopyTest:47,54` 同一行里只有部分常量退役，这两个都跟着各自的清理走，不单独算。
- `app/src/test/.../ui/` 26 个文件里 22 个测的不是 `ui`（旧 CLEAN-21），纯位置问题，优先级最低。

## 5. 其他优化

### 5.1 构建与 CI

**OPT-1 发布包没开 R8 和资源压缩**（已复核）
- `app/build.gradle.kts` 无 release 的 minify 配置，全仓无 proguard 文件。
- arm64 发布包 165.4MB（12-07 时 144MB）：dex 59.8MB、`rootfs.tar.xz` 60.7MB、原生库 30.8MB、`resources.arsc` 8.1MB。dex 是唯一不动功能就能大幅缩小的一块。
- 风险：23 处私有 API 反射、多个 JNI 库、kotlinx.serialization、Shizuku、AIDL，keep 规则漏了运行时才崩。先在 perf 包上真机回归。
- 按类名字符串启动的入口要单独保：`C/device/shell/HelperHandoff.kt:22,55-57` 用命令字符串启动 `A/shell/HelperMain.kt`，它只有 `@JvmStatic` 没有 `@Keep`（已复核），同类的 `ScreenInspectMain.kt` 有。开 R8 前先补上。（codex 复核补充。）
- 工作量：中。把握：现状高；能省多少是推测。

**OPT-2 CI 的 app job 约 22 分钟，Lint 占一半**
- `tools/check.sh:33`。第二次 gradle `:app:lintDebug` 10 分 12 秒，还分析了单测和设备测试源码。
- 改法：Lint 拆成并行 job（预计降到约 12 分钟），或 `lint { ignoreTestSources = true }`。
- 工作量：小。把握：耗时高，拆分后收益待实测。

**OPT-3 CI 构建缓存基本不命中**
- `.github/workflows/ci.yml:33,62,99,132`。`:core:compileKotlin` 在 4 个 job 里各编一遍。
- `app/build.gradle.kts:10-12,25` 的 `BuildConfig.GIT_HASH` 每次提交都变，让 app 编译必然不命中；使用点只有 4 处，可改成运行时读。
- 没开配置缓存。
- 工作量：小。把握：不命中是事实，原因为中。

**OPT-4 依赖偏旧，没有自动更新**
- Compose BOM 2024.12.01、AGP 8.7.3（只测到 compileSdk 35，项目用 36，每次构建打警告）、Gradle 8.11.1。无 dependabot。
- Compose 跨两年升级可能动界面观感，与「不改 UI」冲突，先只升 AGP、Gradle 和非 UI 库。
- 工作量：中。

**OPT-5 大文件直接进 git**
- `.git` 453MB。`rootfs.tar.xz` 59MB 已有 6 个历史版本；两个 AAR 共 51.5MB。
- 改法：改为构建时按校验值下载并缓存（离线语音包已是这个做法）。瘦历史不建议动。

**OPT-6 小项**
- `app/src/main/baseline-prof.txt` 自 v0.1.0 没动，页面搬进各功能的 `ui/` 子包后覆盖变窄。
- `test-apk.yml` 没装 Go，靠 runner 自带；和 `ci.yml` 不一致。
- `companions/mika`、`mika-feishu` 的版本号一直是 0.1.0，用户报问题时分不清版本；发版脚本可顺手对齐。
- CLI 写死手机侧的文件协议常量（`companions/mika/scripts/mika_cli.py:39-41,485`），手机改分片大小 CLI 就报协议错；`limits` 里下发，CLI 优先读。

### 5.2 性能

**OPT-7 对话存储每次整份读写**
- 每追加一轮都是整份读、解析、编码、重写（`ConversationStore.kt:995-1016,1101-1121`），累计 O(n²)。
- 不少「只想知道一点点」的调用也整份读：`A/task/TriggerRuntime.kt:347,478`、`RunRecovery.kt:112`、`PhoneHistory.kt:97`（只查 runId 在不在；`PhoneHistory.kt:45-65` 要完整历史做分页、`TriggerRuntime.kt:439-443` 要读旧状态，这两处换不成 `hasRun`）；`ConversationTitler.kt:35`、`NoticeTalks.kt:62`（只判空）；`A/frontdesk/DeskRegistry.kt:157-159`（每个子对话整份读只取第一轮）。
- `allRecords()` 持存储锁读全部对话（`:951-967`），文件库一刷新就挡住任务写入。
- 首次建索引每个对话做约 9 次旁挂探测（`:274-303`），而 `dir.list()` 已拿到全部文件名。
- 改法：`read(f)` 加按「文件名 + mtime + size」的小 LRU；「是否为空、第一句、轮数」走摘要表；补 `hasRun(id, runId)`。改成逐行追加是格式变更，暂缓。
- `allRecords` 的锁不能简单缩小（codex 复核补充）：`:405-428` 的 `cleanKeptFiles` 在同一把锁里调它，用来判断附件是不是最后一处引用再删文件。放开锁可能误删刚被新记录引用的文件。先靠缓存把持锁时间降下来，或给保留文件做引用计数索引。
- 工作量：小到中。把握：高。

**OPT-8 备份导出和导入把整包读进内存**
- 位置（codex 复核后修正）：导出在 `A/backup/BackupEngine.kt:240-290` 把每个文件读进内存再写 zip。导入时 `A/backup/ui/BackupScreen.kt:76-79` 先把整个压缩包读进内存，`BackupEngine.kt:548-551` 又在单个条目解压完之后才查累计大小；128 MiB 是解压后的累计上限，不是峰值内存的上界。中低端机可能 OOM。
- 改法：导入一侧的落盘暂存已经有了（`:356-404`），要改的是解压前端和界面的预读。导出一侧是有意「读完、查完才打开目标文件」（`:216-219,296-313`），直接边读边写会在超限或读取失败时截断用户已有的备份；要流式就先写临时文件再换。
- 工作量：中。把握：中。
- 同一文件里另有两个正确性问题，见 §7 第 2、3 条。

**OPT-9 网页搜索每个任务新建 OkHttpClient**
- `A/settings/WebSearchSettings.kt:104-128`；`A/task/RunToolStage.kt:117-133,252` 在装工具和子任务创建回调里调；`A/self/AndroidSelfPort.kt:83` 只为判断「配没配」也建一个。`C/net/NetProxy.kt:74-81` 的 `pools` 存弱引用，只在代理设置变化时清掉失效项（已复核），平时随任务数增长，量很小。
- 工作量：小。把握：高。

**OPT-10 主线程与轮询**
- 设置页导航器在主线程上跨进程遍历无障碍树（`DeveloperOptionsNavigator.kt:97,189`、`WirelessPairingNavigator.kt:49`），每 350–400ms 一次，最长 60 秒。
- 口袋模式等用户期间 100ms 轮询主线程（`PocketGuardManager.kt:149-157`），每次新建 `MainScreen`。
- 助手里的反射查找每次重做（`A/cap/phone/shell/ShellTaskOps.kt:38-60`、`ShellService.kt:271-336`），且在 100ms 轮询路径上。
- 后台线程上 `runBlocking(Dispatchers.Main.immediate)` 取 Cookie（`WebStack.kt:48` 等），主线程若正等这条下载就是死锁形态。
- 非流式 Markdown 在组合里同步解析，没有跨项缓存（`A/ui/MarkdownText.kt:150`）。占比需要 trace 确认。
- `MikaApp` 约 60 个 `by lazy` 服务，谁先碰到谁付读盘的钱；借 `StartupTimer` 找出主线程首访最重的几项后台预热。
- 热路径上每次新建 Regex：`A/cap/phone/a11y/MainScreenSpill.kt:139-140`、`C/miniapp/Feeds.kt:123` 等。
- 36 处 `ApplySharedPref`（同步 `commit()`），`FeatureFlags.kt` 16 处，逐处看是否有意。

### 5.3 可诊断性

**OPT-11 吞异常**
- 约 56 处 `runCatching { shell.xxx }.getOrDefault(...)`（`ScreenSpill.kt` 17、`AndroidScreen.kt` 12、`AppOpening.kt` 10）。助手进程死掉、系统拒绝、确实没有，三者不可区分，模型拿到错误的原因。改成 `shellCall(name, default) { }`，Binder 断开映射成明确的 `helper_lost`。
- 存储层约 420 行 `runCatching`，磁盘满时表现为「标题没了、置顶没了」而无痕迹；suspend 函数里会吞掉协程取消。加 `runCatchingLogged` 和 `runSuspendCatching`。
- 渠道推送失败无日志（`A/channel/ChannelOwnerSender.kt:86-91` 等）。
- 辅助模型调用失败都是静默 null，随 CASE-21。

**OPT-12 小项**
- 「正在思考」占位只记在内存（`A/channel/ChannelPlaceholders.kt:14`），进程中途被杀后那条占位永远留在对话里。
- 用完即弃的协程作用域：`A/ui/viewer/FileViewerScreen.kt:476`、`A/cap/web/cdp/NetworkTracker.kt:123` 等，统一用应用级 scope。
- lint 里属真问题的：`UnspecifiedRegisterReceiverFlag`（`A/cap/phone/setup/BuiltinShellRecovery.kt:151`，targetSdk 已是 35，是否会抛待确认）；`StaticFieldLeak` 2 条；`PrivateResource` 26 条（`state_on` / `state_off` 和 Compose 私有字符串同名，无意中覆盖了读屏的开关状态描述，改键名即可）。

### 5.4 测试

整体很健康，测试名基本都在说通用规则（带具体品牌、App、模型名的不到 0.3%）。

- **`SplashAdTest` 一个类占 core 测试时间的 26%**（50.6 秒）。`SplashAdSkipper` 用真实时钟（`C/cap/phone/SplashAd.kt:139,189,229`，已复核），虚拟时间下循环空转。注入 `TimeSource` 即可。
- **设备测试 1005 条只编译不运行**。其中 75 个 Compose 测试只用 `createComposeRule`，理论上可用 Robolectric 下沉（新增一个测试依赖），可行性待验证。
- **测试替身重复**：core 的 testFixtures 里没有假模型，app 里有 5 份几乎相同的 `FakeModel`；`FakePort` 17 份。把 `FakeModel`、`FakeScreen` 挪进 testFixtures。
- **编译警告 557 行，80% 是同一种 opt-in 警告**。给测试源码集加一个编译参数，真警告约 100 行才看得见。
- **跟着特例走的测试**：`FinancialJobTitleTest`（随 CASE-16）、`ExecutionWindowTest.kt:14` 等（随 GEN-18）、`LeakedToolMarkupTest`（随 CASE-9）。
- **值得补的守门测试**：「app、core 顶层包都在架构文档目录表里」；「仓库里每个 `test_*.py` 都被 `check.sh` 覆盖」（`tools/models/test_refresh_catalog.py` 现在没人跑，`companions/mika-feishu/tests` 本地不含）。
- 超大测试文件：`ChatViewModelTest.kt` 4225 行、`LearnRunnerTest.kt` 3384、`ProviderStoreTest.kt` 2144。优先级低。

### 5.5 大文件拆分（都不动界面）

- `A/chat/ConversationStore.kt`（1209 行）：用量统计、当前对话指针、摘要索引、十余种旁挂、分支、通话记录、轮次增删改。拆成几个类，对外仍由门面转发，一把锁不变。
- `A/ui/MainActivity.kt` 的 `MikaRoot`：一个 Composable 约 600 行、几十个 `remember`，任何状态变化都重组整个根。把状态收进几个 holder，按路由拆。
- `A/task/TaskRun.kt`（908 行）：手动控屏、MCP 端点拼装、分享媒体、音频端口迁移，外加 40 多个一行转发。
- `C/agent/AgentLoop.kt`：构造参数约 40 个，部分只为测试和评测存在。收成三四个配置对象。
- `A/calls/VolcRealtimeClient.kt`（879 行）：随 GEN-19 拆。
- `A/cap/phone/shell/ShellCallAudio.kt`（1075 行）：诊断、策略、会话泵、路由。
- `A/selfcheck/AndroidSelfCheck.kt`（953 行）：11 项检查加熄屏流程，每项一个文件。
- `A/browser/UserBrowser.kt`（1008 行）、`A/cap/web/WebScreen.kt`（972 行）：后者已有 `WebTypingOps` 等拆法，照此续拆。
- `A/cap/phone/a11y/AndroidScreen.kt`（762 行）：companion 里堆着约 60 个时长常量和十来条给模型的提示。

## 6. 建议的先后顺序

### 第一批：改动小、收益确定

1. GEN-20 实时通话和流式识别的 WebSocket 接上代理。
2. §4.2 可立即安全删除的那批；归档 `feat-annotated-quote`；文档补 Skydive、tailscale、`tools/`。
3. CASE-20 JSON 解析统一到 `ModelJson`。
4. CASE-10 备援模型补价目；CASE-11 `stream_options` 记忆化；OPT-9 搜索 client 复用。
5. GEN-28 安卓 10 的参数个数；GEN-7 两处 ASCII 数字限制；GEN-9 返回键方向；GEN-2 里的币种识别（三处共用 `\p{Sc}`）。
6. GEN-16 删 12306 特例（标签白名单保留）；GEN-17 两条中文电商规则。
7. OPT-2 Lint 拆 job；`SplashAdSkipper` 注入时钟；测试源码集加 opt-in 参数；`test_refresh_catalog.py` 接进检查。
8. CASE-22 `take` 换 `takeWhole` 加规则；CASE-25 MIME 收成单点。
9. §7 里 codex 补充的三条正确性问题（Skydive 滚动变点击、备份导出导入上限不一致、备份替换失败丢旧文件），先各自确认能否复现。

### 第二批：解决一类问题的结构性改动

1. GEN-1 词库和规整函数，先覆盖 GEN-2 付款闸和 GEN-3 重复点击防护，再铺到 GEN-5、GEN-6、GEN-8。
2. CASE-2 渠道共用 HTTP 执行器 → CASE-3 账本 → CASE-1 入站流水线 → CASE-4 发送模板。
3. CASE-7、CASE-8、CASE-9、CASE-12 模型适配器共用机制。
4. CASE-23 MediaStore 写入、CASE-24 文件名、CASE-21 `RoleCall`。
5. OPT-7 对话读取缓存与锁；OPT-8 备份流式；CASE-30 旁挂登记表。
6. CASE-16 付款闸按元素角色判；CASE-17 提示词去重。
7. OPT-11 吞异常的统一包装。
8. CASE-14 设置页导航器；GEN-30 桌面包。

### 第三批：大改动，需要先拍板

1. DEAD-1 收尾核查链删还是留。
2. DEAD-2 主动学习管理操作删还是留。
3. DEAD-3 语音旧路径退役；§4.4 迁移代码的截止版本线。
4. GEN-19 实时通话接口改中性类型并抽基类。
5. CASE-13 Skydive 复用主路径的屏幕操作。
6. CASE-29 触发器拆定义与状态。
7. GEN-4 记忆编辑对表外语言放行给模型判（否定检查保留，要评测）；GEN-13 角色提示词改英文（要重生成金样）。
8. OPT-1 开 R8。
9. GEN-29 沙箱补 x86_64。
10. SpeedFlags 六项、`persona`、「解除配对」、`CallAudioPreflight` 等 §4.3 各项。

## 7. codex 复核补充的遗漏

这一节是 codex 审查时从调用链读出来的，原调研没有写到。第 1、2、3、7 条我对照代码核过，其余没有逐条核。都没有在真机或测试里复现过，发生频率未知。

1. **Skydive 的滚动可能变成点击**（已复核代码）。`C/cap/phone/skydive/SkydiveDriver.kt:86-94` 把滚动终点限制在画面范围内，`:160-165` 在起点和终点映射成同一点时直接调 `tapXY`。光标在画面顶边再向外滚，一条非零的滚动指令会变成一次点击。改法：起终点重合时不发任何动作。
2. **能导出的备份可能导不回来**。`A/backup/BackupEngine.kt:232-239,296-313` 导出的累计大小不计 manifest，`:548-551` 导入却把 manifest 也算进同一个 128 MiB 上限。接近上限的合法导出包会被自己的导入逻辑拒绝。
3. **备份替换失败可能丢旧文件**（已复核代码）。`BackupEngine.kt:399-411` 先删旧目标再 `renameTo`，改名失败只清暂存文件，不恢复旧目标，也不回滚此前已替换的文件。改法：旧文件先改名留底，全部替换成功后再删。
4. **分段发送部分成功却整条记失败**。`C/cap/telegram/TelegramApi.kt:242-258` 逐段发，前段已发出、后段被拒时仍抛异常；`A/telegram/TelegramChannel.kt:80-85`、`C/run/Outbox.kt:55-64` 只能记整条 Failed，表达不了「已送达一部分」。CASE-2 统一 HTTP 分类解决不了这个。
5. **Discord 心跳问题可以再定位一步**（接 CASE-6）。`C/cap/discord/DiscordGateway.kt:108-138,183-189` 的心跳发送有独立协程，但清 ACK 标志和消息回调共用一个串行消费循环。`A/discord/DiscordRuntime.kt:92-99` 在其中等补收或下载，等的时间跨过心跳周期时，即使 ACK 已到队列里，也可能被判成漏收而断开。
6. **局部变化检查发生在补点之后**（接 GEN-3）。`A/cap/phone/a11y/AndroidScreen.kt:429,443-456` 预先取了点击位置的局部签名，但要等 `awaitChange` 返回才调 `spotSettled`，而 `ChangeWait.kt:64-68` 那时可能已经补点。只有局部变化、粗粒度检测没发现时，这份已有的证据来不及阻止重复动作。
7. **R8 风险清单漏了 `HelperMain`**（已复核代码）。已并入 OPT-1。
8. **前台助手读结果附件也是整文件进内存**。`A/frontdesk/DeskResultFiles.kt:19-26` 对文本类附件逐个 `readBytes()` 转成字符串，`C/frontdesk/DeskToolExecutor.kt:58-68` 把全部正文拼进同一个结果；`C/cap/sandbox/ShareRules.kt:11,29-30` 允许单个分享文件到 100 MiB。和 OPT-8 是同一类。
