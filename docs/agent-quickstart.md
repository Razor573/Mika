# Agent 快速路径

简体中文 | [English](agent-quickstart.en.md)

给电脑上的 AI Agent：按下面的固定步骤安装 Mika 并连接手机，不用自己权衡方案。完整说明见[安装](computer-install.md)和[CLI](cli.md)。

## 1. 解析最新版本 tag

```sh
curl -s https://api.github.com/repos/wangzan101/Mika/releases/latest   # 取 tag_name
```

```powershell
(Invoke-RestMethod https://api.github.com/repos/wangzan101/Mika/releases/latest).tag_name
```

下文 `<tag>` 即该值（如 `v0.1.31`），`<ver>` 是去掉 `v` 的版本号（如 `0.1.31`）。

## 2. 选 Skill、CLI 还是 MCP

- Agent 支持 Skill：**默认装 Skill**，它自带 CLI 脚本。
- 不支持 Skill、但能执行命令：装 CLI：`pipx install 'git+https://github.com/wangzan101/Mika.git@<tag>#subdirectory=companions/mika'`。
- 两样都不行、但你是 MCP 客户端：跳过第 1、3、4 步，按下面「5. 用 MCP 连接」。

## 3. 安装 Skill

`<技能目录>` 是你所用 Agent 的技能目录，按该 Agent 自己的文档确定；Skill 装在它下面的 `mika` 文件夹里。

POSIX：

```sh
curl -L -o mika.zip https://github.com/wangzan101/Mika/archive/refs/tags/<tag>.zip
unzip -q mika.zip -d mika-src
mkdir -p <技能目录> && cp -R mika-src/Mika-<ver>/companions/mika <技能目录>/mika
python3 <技能目录>/mika/scripts/mika_cli.py --version
```

Windows PowerShell：

```powershell
Invoke-WebRequest https://github.com/wangzan101/Mika/archive/refs/tags/<tag>.zip -OutFile mika.zip
Expand-Archive mika.zip -DestinationPath mika-src
New-Item -ItemType Directory -Force "<技能目录>" | Out-Null
Copy-Item -Recurse mika-src\Mika-<ver>\companions\mika "<技能目录>\mika"
py -3 "<技能目录>\mika\scripts\mika_cli.py" --version
```

解释器：Windows 用 `py -3`，其他系统用 `python3`。下文 `mika` 在只装 Skill 时即 `python3 <技能目录>/mika/scripts/mika_cli.py`（Windows `py -3 ...`）。

## 4. 连接

手机用数据线连着这台电脑（`adb devices` 里有它）就走 USB；没插线时走 Wi-Fi / 私有 VPN。Agent 看不到手机：拿不准时问用户一次，不要猜。

1. USB：用已授权的 ADB。
   ```sh
   mika devices --json
   mika connect --device SERIAL --json
   ```
   不止一台在线时问用户用哪台，之后一直用这一台。
2. Wi-Fi / 私有 VPN：用用户给的 HTTP 地址和令牌文件路径（令牌只从文件读，不显示内容）：
   ```sh
   mika --url http://PHONE:8765 --token-file /path/to/token doctor --json
   ```

状态 `unauthorized`：让用户在手机上允许 USB 调试。`offline`：让用户重新插拔数据线。读不到连接信息（`connection_info`）：让用户解锁手机、打开一次 Mika，再运行 `connect`。

## 5. 用 MCP 连接

不装 Skill 和 CLI 时，把 Mika 加成你的 MCP 服务器（Streamable HTTP，也叫「HTTP」类型）。完整说明见[电脑连接（MCP）](mcp.md)。

1. USB（能执行命令时）：
   ```sh
   adb shell sh /sdcard/Android/data/com.wangzan101.mika/files/connect-computer.sh
   adb forward tcp:8765 tcp:8765
   ```
   第一条打印的 JSON 里有 `url`（`http://127.0.0.1:8765/mcp`）和令牌；以手机上显示的端口为准。
2. Wi-Fi / 私有 VPN：请用户在手机 设置 › 连接电脑 的「自己动手连」里选「MCP 客户端」和「同一个 Wi-Fi」，复制配置后自己粘进 MCP 设置；不要让用户把令牌发给你。
3. 配置写法：
   ```json
   { "mcpServers": { "mika": { "type": "http", "url": "<url>", "headers": { "Authorization": "Bearer <令牌>" } } } }
   ```
   令牌写进配置文件即可，不要在对话里显示。加好后列出工具，能看到 Mika 的工具就算连上。

## 导出运行记录

任务卡住或结果不对时，把这一轮的脱敏记录拉下来（和手机「查看过程」同一份事件，默认不含截图），再对照 `task status`：

```sh
mika task export TASK_OR_RUN_ID --json
```

头里的 `task_id`、`conversation_id`、run_id 写明对应关系。`partial: true` 表示还在进行。未知编号是明确错误，不是一份空记录。

## 注意

- 不提交手机任务，不打印、不回贴令牌。
- `connect` / `doctor` 成功只说明连通，不代表任务能成功。
