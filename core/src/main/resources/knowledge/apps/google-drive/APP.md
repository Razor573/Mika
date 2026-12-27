---
name: google-drive
display: Google Drive
packages: ["com.google.android.apps.docs"]
aliases: ["Google Drive", "Google 云端硬盘", "Google 雲端硬碟", "谷歌云端硬盘", "谷歌云盘", "Google 云盘", "云端硬盘", "雲端硬碟", "drive"]
open: Google Drive
description: 谷歌云盘:查看、上传、搜索、共享与离线使用文件
---
## 是什么
Google Drive(谷歌云端硬盘)是谷歌的云存储 App,包名 `com.google.android.apps.docs`。可以查看和上传文件、新建 Google 文档/表格/幻灯片、共享文件和文件夹。Google 文档 (Docs)、Google 表格 (Sheets)、Google 幻灯片 (Slides) 的编辑由单独的 App 打开(包名 `com.google.android.apps.docs.editors.docs`、`com.google.android.apps.docs.editors.sheets`、`com.google.android.apps.docs.editors.slides`)。

## 界面
底部导航有四个标签:「首页 (Home)」「已加星标 (Starred)」「共享 (Shared)」「文件 (Files)」。
- **首页 (Home)**:顶部是搜索入口,右上角是账号头像(点开可切换或管理账号)。正文分「推荐 (Suggested)」和「活动 (Activity)」两个子标签:推荐列出可能要用到的文件和文件夹,活动按最近的更改和操作列出。
- **已加星标 (Starred)**:手动标星的文件和文件夹。
- **共享 (Shared)**:别人共享给你的,以及你共享给别人的文件和文件夹。
- **文件 (Files)**:全部文件列表,分「我的云端硬盘 (My Drive)」和「计算机 (Computer)」两个子标签;「计算机」列的是电脑上 Drive for desktop 同步来的文件和文件夹。
- **新建 (+) 按钮**:右下角的「+」,点开有上传 (Upload)、新建文件夹,以及新建 Google 文档/Google 表格/Google 幻灯片;扫描 (Scan) 在右下角的相机 (Camera) 入口。
- 左上角是菜单按钮(抽屉),里面有「离线 (Offline)」和「设置 (Settings)」等入口。
- 文件和文件夹右侧是「更多操作」(⋮)菜单:添加星标、共享、设为可离线使用等。

## 功能
- **上传文件**:点右下角「新建 (New)」→「上传 (Upload)」,在系统文件选择器里选文件。上传后的文件在「我的云端硬盘 (My Drive)」里,除非把它移到别的文件夹。
- **搜索**:顶部搜索框 (Search in Drive) 里输名称或关键词;结果可按 Type(类型)、People(所有者)、Modified(修改日期) 等筛选标签缩小范围,也支持 `title:`、`type:`、`is:starred`、`owner:` 等高级搜索写法。
- **共享**:文件「更多操作」→「共享 (Share)」,添加联系人或复制链接;可设查看、评论或编辑权限。
- **标星**:文件「更多操作」→「添加星标 (Add to starred)」,之后在「已加星标」标签里能找到。
- **离线使用**:文件「更多操作」→「设为可离线使用 (Make available offline)」;之后在「菜单 → 离线 (Offline)」里查看。
- **数据用量**:菜单 →「设置 (Settings)」→「数据用量 (Data usage)」,可打开「仅通过 Wi-Fi 传输文件 (Transfer files only over Wi-Fi)」(仅当设备可使用移动数据时才会显示这个开关)。

## 已知现象
- 设备上没有登录 Google 账号时,打开 App 会先要你登录或选择账号;未登录时看不到「我的云端硬盘」的内容。
- 手机登录了多个 Google 账号时,首页右上角的头像才是切换账号的入口;每个账号各自有独立的云端硬盘。
- 「共享」页同时列出别人共享给你的和你共享出去的,看条目上的说明区分。
- 上传的文件占用账户的 Google 存储空间(Gmail、Google 相册以及 Android 上的 WhatsApp 备份共用同一份配额)。
- Google 文档、Google 表格、Google 幻灯片文件由单独的 App 打开。
