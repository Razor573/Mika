# 在手机上调用电脑 Agent

Mika 的自定义 MCP 服务器可以连接到电脑上运行的桥接程序。它只提供一个桌面任务工具。电脑端每次显示任务文本并要求确认，确认后才把一条用户消息发给本机的 Chat Completions 接口。默认设置对应 [Hermes Agent API Server](https://github.com/NousResearch/hermes-agent/blob/main/apps/docs/content/en/user-guide/features/api-server.md)。适用于 macOS 或 Linux、Python 3.10 及以上版本，以及通过 USB 调试连接的手机。

1. 在电脑上配置桌面 Agent，仅监听回环地址并启用 API 密钥。按需要限制 Agent 的文件权限和可用工具。把该密钥放到当前终端的环境变量 `MIKA_DESKTOP_AGENT_KEY` 中。密钥始终留在电脑上。
2. 在 Mika 仓库根目录启动桥接。终端会显示本次使用的地址和随机令牌。请保持终端打开并妥善保管这枚令牌。

   ```sh
   python3 tools/mcp/desktop_agent.py --agent-port 8642 --model hermes-agent
   ```

3. 在另一个终端用 `adb devices` 确认手机序列号。把下面的 SERIAL 替换成目标手机，使用空闲端口。若端口被占用，给桥接程序指定另一个 `--port`，然后同步修改转发端口和手机端地址。

   ```sh
   adb -s SERIAL reverse --no-rebind tcp:18766 tcp:18766
   ```

4. 在 Mika 的「MCP 服务器」里添加「自定义服务器」，选 HTTP，填写 `http://127.0.0.1:18766/mcp` 和桥接程序显示的令牌，允许本机 HTTP，点「保存并测试」。保持默认的工具确认策略。
5. 让 Mika 把一项明确的任务交给电脑。电脑会显示将要发送的完整文本。核对后在 15 秒内输入本次确认码，按回车留空可以拒绝。桌面 Agent 能执行哪些操作、是否使用云服务取决于其自身配置。返回内容会交给 Mika 的当前模型。仅使用适合两端处理的内容。
6. 桥接程序只等待短任务的文本回复。超时后任务可能仍在运行，先在电脑上查看结果，避免重复执行。用完按 Ctrl+C 关闭桥接，再移除本次转发。

   ```sh
   adb -s SERIAL reverse --remove tcp:18766
   ```

## Google Workspace

Mika 目录中的 Google Drive、Google Docs 和 Gmail 通过各自的 Google 官方 MCP 服务连接，手机可直接使用。先按 [Google Workspace MCP 配置](https://developers.google.com/workspace/guides/configure-mcp-servers) 开通对应服务并获得授权，仅在所选服务的「访问令牌」字段填写对应的 OAuth 访问令牌。请勿填写账号密码、客户端密钥或刷新令牌。令牌过期后需要重新授权并更换。当前预设依赖手动配置，未接管 Google 的账号登录、自动续期和额外交互式审批。可用工具由服务端和授权范围决定。
