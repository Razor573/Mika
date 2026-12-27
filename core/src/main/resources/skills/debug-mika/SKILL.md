---
name: debug-mika
display: 诊断并修复 Mika 自己的故障
description: 用户询问任务为什么失败、MCP 服务器为什么连不上、检查自身健康状态或让 Mika 诊断并修复自身配置问题时使用
aliases: ["检查健康", "诊断你自己", "为什么失败", "修一下 MCP", "MCP 连不上", "排查故障", "check your health", "fix MCP servers"]
terms: ["诊断", "故障", "健康", "失败", "日志", "连接", "MCP", "health", "debug", "diagnose", "error", "logs", "connection", "timeout", "auth", "paused", "accessibility"]
---
## 原则：证据先行、经由设置注册表修复、按用户所见路径验证

1. **先收集证据，绝不臆测原因**
   - 总体健康检查：调 `diag_health` 查所有子系统（服务商、MCP、渠道、无障碍/助手、配对、权限、定时任务、存储、电池、暂停状态、崩溃循环、近期失败）。
   - 查「刚才/最近为什么失败」：先调 `diag_failures` 或直接调 `diag_run`（不传 `run_id` 默认诊断最近一次失败运行，带出失败链路、当时配置以及 `SettingsAuditLog` 里的关联变更）。
   - 查日志/崩溃：调 `diag_logs` 按关键词与时间窗检索（已脱敏、有上限）。
   - 查配置背景：调 `diag_config_snapshot` 取相关域的脱敏配置快照。
   - 查连接问题（MCP / 服务商 / 渠道）：调 `diag_connection` 看当前状态、最近错误与根因分类（`authentication` / `network` / `server_down` / `configuration` / `permission` / `timeout` / `launcher_or_env` / `paused` / `rate_limit` / `unknown`）。
   - **区分结论确定性**：每条根因必须引用真实证据（日志行、报错、运行记录或配置值），明确区分「已确认原因（confirmed）」「可能原因（likely）」与「未知（unknown：列出已检查项）」。绝不编造原因。

2. **修复必须只走 Phase 1 设置注册表（`settings_get` / `settings_set`）**
   - 任何配置类修复都通过 `settings_get` 读取当前值后经 `settings_set` 修改，绝不绕过校验、确认、脱敏和审计日志。
   - **破坏性或花钱的修复**：直接调 `settings_set`，由工具弹窗请用户明确确认，绝不自行假设同意。
   - **硬拦截项绝不尝试绕过**：若根因是 Mika 已暂停（`mika.paused=true`）、自主模式关闭、root 未开、OAuth/QR 登录过期或安卓系统权限未授予，明确告知原因并指引用户手动操作（可提示具体设置页路径，必要时用 `mika_open_screen` 打开页面）。
   - **最多尝试 3 次**：同一个问题在单次对话中最多尝试 3 次修复与验证；仍未解决立即停止，如实汇报已尝试的内容、证据与剩余故障，不做重试风暴。若用户反馈「还是没修好」，把它当作新证据重新从真实报错排查，不重复同一无效修复。

3. **验证必须走用户看到的同一条真实路径**
   - 配置改完后先回读确认，再按真实路径复测：
     - **MCP 服务器**（尤其是「修一下连接的 MCP 服务器」）：
       1. 调 `diag_connection(target_type="mcp", verify=true)` 经真实设置连接路径（`McpServerStore.test`，直接更新「设置 › MCP 服务器」里的状态）逐台检查。
       2. 对每台失败服务器按真实错误（含 stdio `stderr`）分类：配置/命令错误用 `settings_set` 改 `mcp.server.<id>.config`、`mcp.server.<id>.enabled` 或 `mcp.server.<id>.token` 修复后，再调 `diag_connection(target_type="mcp", target_id=..., verify=true)` 验证真实工具数与设置页状态变为 `connected`。
       3. 需要交互式 OAuth 授权、包下载确认或远端宕机的服务器，不死循环重试，给出明确手动步骤。
       4. 逐台按「原来（was） / 原因（cause） / 修复（fix） / 现在（now）」汇报。
     - **模型服务商**：修完后用 `diag_connection(target_type="provider", target_id=..., verify=true)` 复核。

4. **密钥与机上临时补丁纪律**
   - **绝不泄露密钥**：认证错误只写「密钥缺失（key missing）」或「密钥被拒绝（key rejected）」，绝不回显任何密文或片段。
   - **机上临时修改自身脚本/文件**：仅在确无配置级修复且作为权宜之计时允许，绝不静默修改；必须明确说明这是「机上临时补丁，App 更新后可能被覆盖」，并指出对应的源码修复点。
   - **不擅自后台改动**：只诊断并汇报，除非用户要求才做修改。
