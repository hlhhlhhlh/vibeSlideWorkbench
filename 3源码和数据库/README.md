# SlideBranch

SlideBranch 用整页图片制作演示稿。每页可以保存多个生成、上传或编辑得到的图片版本，采用的版本用于导出。

## 数据库课程设计

初次运行请看[课设运行说明](docs/课设运行说明.md)。以下命令都在本文件所在目录运行。

| 目录 | 内容 |
| --- | --- |
| [src](src) | Java 后端、浏览器界面和静态资源 |
| [database](database) | MySQL 建表脚本、演示数据和核验查询 |
| [docs](docs) | E-R 图、关系设计、系统实现和部署说明 |
| [tools](tools) | 启动器、配置样例、数据迁移和构建工具 |
| [tests](tests) | 协作、审核、统计与数据库测试 |
| [packaging](packaging) | 可选的 Windows 安装包及服务器部署文件 |

[概念设计及规范化分析](docs/database-design.md) · [可编辑 E-R 图](docs/core-er.drawio) · [完整物理模型](docs/physical-model.md) · [实现与测试](docs/implementation.md)

## MySQL 8.4 版

在 Windows 上双击 [start-slidebranch.cmd](start-slidebranch.cmd)，或从项目根目录运行 `python -X utf8 tools/local_mysql.py up`。启动器会检查 MySQL、账号服务和工作台，就绪后打开浏览器。缺少 JAR 时，双击脚本会先执行 Maven 打包。修改源码后请手动运行 `mvn package` 重新构建。

### 三种连接方式

- **本机运行全部服务**。按提示输入管理员邮箱和 SMTP 授权码。默认使用 QQ 邮箱，发信邮箱默认与管理员相同。授权码输入时不回显，不写入配置文件。工作台默认使用 8080，账号服务使用 8090，MySQL 使用 13317。
- **连接已有账号服务器**。在 `slidebranch.json` 中设置 `SLIDEBRANCH_CLOUD_URL` 为服务根地址，例如 `https://slides.example.org`。启动器不会再启动本机账号服务。管理员邮箱和发信设置由远端管理。
- **只编辑本机项目**。管理员邮箱提示处直接回车。账号与公共图库显示未配置，无法进入审核后台。

在顶部点击「管理员登录」，通过邮箱验证码验证，管理员可进入「审核与日志」。普通用户需要先退出再更换账号。点击「服务状态」可查看工作台、MySQL 和账号服务，点击「重新检测」刷新。检测不验证 SMTP 发信能力。按 Ctrl+C 停止本次启动的 Java 进程，本机 MySQL 保持运行。需要停止独立实例时执行 `python tools/local_mysql.py stop`。

### 连接配置

双击脚本首次运行时会从 [slidebranch.example.json](tools/slidebranch.example.json) 创建 `slidebranch.json`。本机文件已加入 Git 忽略列表，勿随项目分享。环境变量优先，空字符串沿用默认值。修改后重启生效。启动器会检查项目附近的 MySQL、Windows 服务注册表、常见安装目录及 PATH。找不到时填写 `MYSQL_BIN`，路径可使用正斜杠。

| 配置项 | 用途 |
| --- | --- |
| MYSQL_BIN、JAVA_HOME | MySQL 的 bin 目录、JDK 根目录 |
| MYSQL_PORT、SLIDEBRANCH_PORT、SLIDEBRANCH_CLOUD_PORT | 本机独立数据库、工作台和账号服务端口 |
| SLIDEBRANCH_CLOUD_ADMIN_EMAIL | 本机账号服务的管理员邮箱 |
| SLIDEBRANCH_SMTP_HOST、SLIDEBRANCH_SMTP_PORT、SLIDEBRANCH_SMTP_USERNAME | 发信服务器、隐式 TLS 端口及发信邮箱 |
| SLIDEBRANCH_MYSQL_URL、SLIDEBRANCH_MYSQL_USER、SLIDEBRANCH_MYSQL_PASSWORD | 已初始化的外部数据库连接，如 jdbc:mysql://127.0.0.1:3306/slidebranch |

外部 MySQL 和已有账号服务器可独立设置。填写 JDBC 地址后，启动器跳过本机实例管理，直接使用指定的数据库。确认该库已按 [实现报告](docs/implementation.md) 初始化，文件目录与库内记录匹配。密码字段为明文，建议通过环境变量提供数据库密码，SMTP 授权码保留为空并在启动时输入。

## 客户端与云端

| 构建产物 | 运行位置 | 职责 |
| --- | --- | --- |
| `target/slidebranch.jar` | 用户电脑，使用时启动 | 桌面启动器、浏览器编辑界面、本地 HTTP API、项目与素材库、局域网协作、生图与导出队列、回收站。通过 `CloudWorkbench` 连接共享图库。 |
| `target/slidebranch-cloud.jar` | 云服务器，持续运行 | 邮箱验证码与会话、SMTP 发信、共享图库网页与 API、共享图片和缩略图存储。 |

源码在 `src/main`。在仓库根目录运行 `mvn package` 可构建两个可执行 JAR。项目、任务、账号、会话及图片元数据保存在 MySQL。素材和导出文件存入工作台的 `SLIDEBRANCH_DATA`。云端的 `SLIDEBRANCH_CLOUD_DATA` 存放主动发布的共享图片。局域网协作访问项目主机的工作台，主机需保持运行。

## 本地运行

需要 JDK 21 和 Maven。Windows 上若 `java -version` 显示 Java 8，先在当前 PowerShell 中设置 JDK 路径。下面是这台电脑上的示例。

```powershell
$env:JAVA_HOME = 'D:\java'
mvn package
python tools/local_mysql.py start
python tools/local_mysql.py app
```

打开 [http://127.0.0.1:8080](http://127.0.0.1:8080)。Windows 新安装 Maven 后，新开 PowerShell 以加载更新的 PATH。

从源码启动时，如需使用邮箱登录或云端图库，可把 [地址配置示例](packaging/cloud/slidebranch-cloud.env.example) 复制到仓库根目录并命名为 `slidebranch-cloud.env`。修改其中的云端地址后启动工作台。若同时设置了云端地址或 HTTP 开关的环境变量，环境变量优先。

未配置图像生成服务时，原有图像生成模块会显示「本地演示」，与邮箱登录及管理员权限无关。生成原图时使用占位图，修改时在父图上叠加本次指令，便于在没有 API 密钥时验证整个流程。

## 课设演示：Excel 文稿和统计报表

1. 在首页下载「Excel 模板」。保留「项目」和「页面」两个工作表，填写项目标题、页序对应的各行及页面文字。通过「导入文稿」上传 .xlsx，确认导入的页面及文字。
2. 在项目里点击「全部生成」，等待本地演示图生成。选择采用图并保存版本。打开「导出」，下载 Excel 文稿后可再次导入为独立项目。
3. 在「导出」中打开「项目统计」。按 UTC 提交日期筛选，查看任务状态、模型分布和页面费用排行。点击页面名查看每次尝试的来源、状态和估算费用。Word 报表包含排行，待确认和未知费用不计入金额。

Excel 模板由工作台按原 JSON 文稿格式的字段生成。含页面的项目可导出当前页序、文字与风格，最多 500 页、8 MB。图片、任务和历史版本保留在原项目。导入使用现有文稿事务，任一页校验失败会回滚整个项目。统计从现有任务及页面表查询，包含被删除页面上的历史任务和重试。采用进度取当前有效页面。

`mvn package` 构建后，运行 `python tests/smoke_coursework.py` 可在临时目录复测。两项功能使用MySQL 表、JDBC 与 Apache POI。

## Electron 打包

在仓库根目录运行 `./packaging/electron/build.ps1 -Portable` 可生成内置 Java 21 的 Windows x64 便携 ZIP。去掉 `-Portable` 会使用 Inno Setup 6 生成安装包。打包前可将 `SLIDEBRANCH_CLOUD_URL` 设为云端的 HTTPS 地址，作为客户端默认地址。

## 多用户与项目共享

在本机打开工作台即可创建、编辑和导出本地项目。绘图设置在运行工作台的电脑上管理。通过邮箱验证码登录后，可以访问自己拥有或受邀加入的共享项目。查看者可以浏览和下载已有导出，编辑者可以修改页面。共享权限由项目所有者维护。

从旧本地账号体系迁移到云端账号时，旧的本地账号、成员权限和邀请链接会清除，已有演示稿保留为本地项目。已有版本和操作记录保留原来的保存人或操作者名称。重新分享时用云端邮箱登录并生成新邀请。

从工作库 v13 升级到 v14 只增加任务队列的触发器和索引，保留原数据和权限。旧版程序无法打开 v14 工作库。升级后请刷新已打开的协作窗口，以便编辑时带上版本号。若同一页的文字已被其他人更新，工作台会保留当前输入框里的草稿，请先复制要保留的内容，再载入新版。

### 多台电脑分工编辑

**手机热点协作**　主机和队友先连接同一个能上网的可信手机热点。主机双击 start-slidebranch.cmd，输入管理员邮箱和发件邮箱的 SMTP 专用密码。程序自动识别 Wi-Fi，打开项目后点「邀请协作」，选权限并点「生成并复制邀请链接」，将链接粘贴给队友。首次生成时才开启工作台共享。旧的 tools/start-multiuser-lan.cmd 也可以使用。

本机账号服务模式下，组员使用工作台同一端口的登录表单，账号服务和 MySQL 仍只监听本机。仅在受信任的热点使用，HTTP 协作流量未加密。主机换网络或 IP 改变后请关闭服务并重新启动、生成新链接。若无法打开链接，请检查热点是否隔离设备，以及防火墙是否允许来自热点子网的工作台端口。无需开放 8090 或 13317。

1. 在主机启动热点模式或配置队友也能访问的云服务。打开演示稿，点「邀请协作」，用邮箱验证码登录，再选择权限并生成链接。首次生成链接时，工作台把本地项目绑定给当前云端账号，并开启局域网共享。
2. 将链接发给同一局域网的队友。队友打开链接，使用自己的邮箱完成验证，首次注册需管理员通过，再次登录后点「返回工作台」加入。项目所有者可用邮箱调整已登录过该工作台的协作者权限。
3. 邀请链接有效期为 24 小时。生成新链接会替换旧链接，也可主动撤销。移除成员或把编辑者降为查看者时，当前链接一并失效。

邀请使用同一局域网的工作台 HTTP 地址，邮箱验证码在登录页面输入。主机需保持工作台运行。若防火墙拦截，可在可信专用网络允许 Java 的入站访问。主机仍通过启动时显示的回环地址操作本地项目。

### 云端账号与共享图库

共享图库允许访客浏览审核通过的图片。通过邮箱验证码登录后，成员可以上传图片并撤回自己的分享。将项目中的候选图发布到公开图库需要项目所有者权限。浏览者可将图片复制到本地素材库，再拖入项目。局域网成员可以新增和使用工作区素材。编辑或移除工作区素材需在项目主机上操作。项目记录保存在 MySQL，候选图和导出文件保存在本机的数据目录。

在仓库根目录运行 `mvn package`，将生成的 `target/slidebranch-cloud.jar` 上传至安装了 Java 21 的服务器。在 Bash 中配置以下变量并启动服务。

```bash
export SLIDEBRANCH_CLOUD_DATA=/var/lib/slidebranch-cloud
export SLIDEBRANCH_CLOUD_ADMIN_EMAIL=admin@example.com
export SLIDEBRANCH_SMTP_USERNAME=your-account@qq.com
read -rsp 'QQ 邮箱 SMTP 授权码：' SLIDEBRANCH_SMTP_PASSWORD
printf '\n'
export SLIDEBRANCH_SMTP_PASSWORD
java -jar slidebranch-cloud.jar
```

`SLIDEBRANCH_CLOUD_DATA` 需由运行服务的账号创建并持有写权限。QQ 邮箱默认使用 `smtp.qq.com:465` 并开启 TLS。使用其他支持隐式 TLS 的邮箱时，设置 `SLIDEBRANCH_SMTP_HOST` 和 `SLIDEBRANCH_SMTP_PORT`。在邮箱设置中启用 SMTP 并生成授权码。所有有效邮箱均可申请注册，新成员须通过管理员审核。工作台最多缓存 30 秒的会话校验，收到云端拒绝后清除本地会话。云端暂不可用时，项目主机可继续访问尚未绑定账号的本地项目。

云端可由 systemd 管理并随服务器开机启动。服务器准备和手动发布步骤见 [云端部署](docs/cloud-deployment.md)。

云服务默认监听 `127.0.0.1:8090`。无域名时可从自己的电脑建立 SSH 隧道，再启动本机工作台。以下两个命令分别在两个终端运行。

```powershell
ssh -N -L 127.0.0.1:8090:127.0.0.1:8090 ubuntu@SERVER_IPV4
```

```powershell
$env:SLIDEBRANCH_CLOUD_URL = 'http://127.0.0.1:8090'
python tools/local_mysql.py start
python tools/local_mysql.py app
```

通过工作台显示的 `127.0.0.1` 地址打开，点「邮箱登录」测试本机登录，也可直接打开 `http://127.0.0.1:8090` 浏览图库。直接部署时，服务器与 Electron 都可使用 `SLIDEBRANCH_CLOUD_ORIGIN` 指定同一个云端地址。默认使用 HTTPS，IPv4 HTTP 测试可将 `SLIDEBRANCH_CLOUD_ALLOW_HTTP` 设为 `true`。Electron 读取 `SlideBranch.exe` 同目录的 `slidebranch-cloud.env`，服务器读取 systemd 的 `cloud.env`。反向代理对 `/authorize` 及其子路径按来源 IP 限流。HTTP 连接不会加密浏览器与云服务之间的验证码、会话和上传内容。

## 版本管理

在项目顶部点击「保存版本」，为当前稿创建命名版本。版本记录保存人、时间、项目风格、页面顺序、文字要求和各页采用图。

点击「版本管理」，可以按保存人和日期范围筛选手动保存的版本。点击版本进入全页对比。左侧用缩略图和页码标出新增、删除和修改的页面，选中后并排查看旧版及当前稿的文字和采用图。删除文字用红色标记，新增文字用绿色标记。也可将右侧目标切换为另一已保存版本。

项目所有者和编辑者可保存版本或从历史版本创建可编辑副本。查看者可浏览版本。项目所有者可删除版本。副本拥有独立的项目和页面，采用图复用同一份磁盘文件。

对比目标为「当前稿」时，所有者和编辑者可在有内容变更的页面上点「将此页恢复到当前稿」。恢复会替换该页的标题、类型、文字要求、页面风格和采用图，保留当前页序以及已有候选图。如果对比后页面又被修改，刷新后可重新确认。已经移入回收站的页面可先从回收站恢复。

新增或删除页面、修改文字要求、采用图片和恢复单页等协作操作继续记录在数据库中。业务修改与操作记录在同一事务提交。项目永久清理时，版本和操作记录一并移除。

版本引用的采用图纳入回收站的引用检查。项目在回收站时保留版本，项目永久清理时一并移除版本。

## 使用 RightAPI 生图与编辑

打开工作台右上角「设置」，填写 RightAPI 密钥、模型和尺寸并保存。设置适用于本机所有演示稿，重启后自动加载。密钥使用当前 Windows 账户加密保存在数据目录的 `settings.properties` 中。保留密钥框为空可单独调整模型或尺寸。

也可以通过环境变量配置。在项目目录打开 PowerShell，输入具有 GPT Image 绘图权限的 RightAPI 渠道密钥，再启动后端。

```powershell
$env:RIGHTAPI_KEY = [System.Net.NetworkCredential]::new('', (Read-Host 'RightAPI Key' -AsSecureString)).Password
& 'D:\java\bin\java.exe' -jar target/slidebranch.jar
```

启动信息中的 `[rightapi]` 表示已选择中转服务。默认使用 `gpt-image-2` 和 1536×864，可通过 `IMAGE_MODEL` 和 `IMAGE_SIZE` 修改。服务地址默认是 `https://api.site/v1`，覆盖时使用 `RIGHTAPI_BASE`。同时配置两种密钥时，新任务优先使用 RightAPI。

生成新方案提交到 `/images/generations`，编辑已有图片提交到 `/images/edits`，使用 JSON 携带参考图。后端每 3 秒查询一次任务，收到图片地址后下载并保存到本页。详见 [RightAPI 绘图文档](https://docs.rightapi.ai/docs/rc_draw/)。

## 接入其他 OpenAI 兼容生图服务

在启动 Java 的同一个终端中把密钥配置为 `IMAGE_API_KEY`。其他变量可选。

| 环境变量 | 默认值 | 用途 |
| --- | --- | --- |
| `IMAGE_API_KEY` | 空 | API 密钥，放在服务端进程环境中 |
| `IMAGE_API_BASE` | `https://api.openai.com/v1` | 图像 API 基地址 |
| `IMAGE_MODEL` | `gpt-image-2` | 模型名称 |
| `IMAGE_SIZE` | `1536x864` | 模型输出尺寸，根据所用服务调整 |
| `SLIDEBRANCH_DATA` | `data` | 素材和导出目录 |
| `SLIDEBRANCH_PORT` | `8080` | 本地 HTTP 端口 |

原图生成调用 `POST /images/generations`，修改调用 `POST /images/edits`，编辑图像以 multipart 字段 `image[]` 提交。适配器读取响应的 `data[0].b64_json`，接收 PNG 或 JPEG。自定义服务需要提供兼容的接口。

## 前端对接：页面与图片版本

以下路径均以 `/api` 为前缀。创建页面、保存要求、提交任务和上传图片成功时返回 HTTP 201 和 `{"id": ...}`。旧版页面标题和改名接口保留兼容。

| 操作 | 请求 | 前端处理 |
| --- | --- | --- |
| 添加页面 | `POST /decks/{deck}/slides`，传 `{}`；可传 `after` 指定插入位置 | 用返回的页面 ID 关联数据，按页序显示页码 |
| 读取演示稿 | `GET /decks/{deck}` | 用 `slide_id` 筛选本页的 `nodes`、`jobs`、`boards`。图片按 ID 升序返回，可逆序展示。每页可有多个 `parent_id: null` 的版本 |
| 保存页面要求 | `POST /slides/{slide}/requirements`，传当前 `revision`、`page_type`、`required_text`、`content`、`local_style` | 返回 `id` 和 `revision`，值为本页要求版本号。内容相同时版本号不变。旧 `/board` 路径和 `board` 参数仍可使用 |
| 生成新方案 | `POST /slides/{slide}/generate`，如 `{"board":8}` | 返回任务 ID。可传补充说明 `instruction`。使用当前页面要求和项目风格调用生图接口 |
| 修改图片 | 同一接口，如 `{"board":8,"parent":12,"instruction":"保留排版，把年份改为 2026"}` | 返回任务 ID。`parent` 可选本页任意图片。编辑接口接收该图和修改指令。省略或留空指令时，后端比较来源图与当前的页面要求；没有差异会返回 400。显式填写的指令按原文使用 |
| 上传图片 | `POST /slides/{slide}/upload`，请求体为图片字节，可传 `X-Board-Id` | 返回图片节点 ID。上传图也加入本页的候选版本 |
| 重命名页面 | `POST /slides/{slide}/rename`，如 `{"title":"空间布局","edit_revision":3}` | 标题用于页面列表和版本对比，不改变图片内容 |
| 采用图片 | `POST /slides/{slide}/select`，如 `{"node":12,"edit_revision":3}` | 传 `null` 取消采用。预览状态由前端维护，导出读取每页的 `selected_node_id` |
| 重试失败任务 | `POST /slides/{slide}/retry`，如 `{"job":21}` | 用原来的要求快照、父图和提示词提交新任务 |

页面要求保存在 `slide_requirements`，`slides.requirements_revision` 指向当前要求版本。新接口通过 `revision` 检查版本，上传时可用 `X-Requirements-Revision`。版本不符返回 409。同页旧图仍可作为 `parent`。API 从历史要求和项目风格组装 `requirements_snapshot_json`。上传和素材拖入的节点关联历史要求，生成任务还固定输出尺寸。重试任务引用原请求。

共享项目保存文字须提交读取时的 `requirements_revision`（参数 `revision` 或旧参数 `board`），改名、采用或取消采用须提交读取时的 `edit_revision`。缺少版本号返回 400，版本过期返回 409。未绑定账号的本地项目兼容省略版本号的旧脚本。响应中的 `slides[].board_id` 是要求版本号的兼容别名，`boards` 数组提供当前各页要求。`nodes[].generation_job_id`、`nodes[].parent_id` 和 `jobs[].parent_node_id` 也保留为兼容字段，实际表字段分别为 `job_id` 和 `source_node_id`。

首次出图和上传也需要显式采用。若有页面尚未采用图片，导出返回 409。导出任务创建后固定当时的页序和图片，之后换图不影响这次导出。

## 数据关系

工作台与云端共用一套表结构，每个空库执行一次建表脚本。旧版 19 表本机库请先按[升级说明](docs/implementation.md)迁移。初始化使用 [mysql.sql](database/mysql.sql)。图片存为文件，MySQL 按 SHA-256 记录和复用素材。

| 表 | 关系与用途 |
| --- | --- |
| `decks` | 一套演示稿包含多页和多次导出 |
| `slides` | 管理页序和当前选图，删除页面时保留历史 |
| `assets` | 保存文件名、格式、尺寸和校验值 |
| `slide_requirements` | 按页面和版本号保存页面要求 |
| `materials`、`material_tags` | 素材引用去重后的文件，每个标签单独保存 |
| `image_nodes` | 通过历史要求或任务关联页面，通过素材或直接引用关联图片文件 |
| `generation_jobs` | 任务记录执行参数和状态。首次任务保存输入引用，重试引用原请求，费用在查询时估算 |
| `principals`、`cloud_sessions` | 统一身份与独立登录会话 |
| `deck_members` | 每个项目内的成员权限 |
| `snapshots`、`deck_version_slides` | 保存内容版本及其页面，或记录 PPTX、PDF 导出任务 |
| `export_items` | 按导出页序保存当时选中的节点 |
| `event_log` | 记录项目活动与云端审计，分别通过视图查询 |

外键与触发器限制选图和父节点归属，节点生成后保持不可变。模型调用在数据库事务之外执行，成功后用短事务写入节点和状态。重启后会继续处理排队任务，中断的执行中任务标记为失败，可以从界面重试生成。导出时先保存图片和顺序的快照，再生成 16:9 文件。其他比例的图片按原比例居中，完整保留画面。全系统 15 张基本表、候选键和第三范式分析见[数据库设计](docs/database-design.md)。

备份工作台时先停止应用，再复制整个本地数据目录。

升级路径包含版本 5 的页面要求合并迁移，移除 `boards` 表。旧页面、图片、采用记录和导出明细沿用原 ID，历史 Job 和上传节点保留原页面要求。旧库没有记录的历史项目风格、尺寸和付费任务价格保留为未知，旧排队任务继续按执行时配置的尺寸处理。迁移在事务中完成，并在提交前检查所有外键。

## 素材库后端接口

以下路径均以 `/api` 为前缀，写请求沿用 `X-SlideBranch: 1`。前端可在现有编辑器中接入这些接口。

| 操作 | 请求 | 响应 / 行为 |
| --- | --- | --- |
| 上传素材 | `POST /library/upload?name=Logo&tag=brand&tag=logo`，请求体为 PNG/JPEG 原始字节 | 201，`{"id":...}`。名称可省略，默认“未命名素材”；标签可重复传 `tag`。中文参数需 URL 编码。最大 20 MB |
| 列表和筛选 | `GET /library?q=Logo&tag=brand` | `{"items":[...]}`，按名称包含关系和标签精确匹配筛选，两个条件同时生效 |
| 素材详情 | `GET /library/{item}` | 返回名称、`tags` 字符串数组、图片尺寸和 `usage_count` |
| 素材图片 | `GET /library/{item}/image` | 返回原始图片，可作为缩略图或预览来源 |
| 编辑名称、标签 | `PATCH /library/{item}`，如 `{"name":"公司 Logo","tags":["品牌","Logo"]}` | 返回更新后的详情，允许只提供一个字段；每个素材最多 20 个标签，每个标签最多 40 字符，重复标签自动去重 |
| 移除素材 | `DELETE /library/{item}` | 软删除素材条目，已有页面图片继续引用原文件 |
| 拖入页面 | `POST /slides/{slide}/library`，如 `{"item":3,"revision":2}` | 201，返回新增图片节点 ID。`revision` 可省略；已有选中图由用户显式采用后切换 |

`usage_count` 按该素材的图片节点数计算。同一页拖两次记两次，删页或删除演示稿后对应节点不计数，恢复页面后重新计入。拖入操作共享文件，基于该图改图才创建 Job，新结果不会增加素材拖入次数。

## Job 与费用

`GET /api/jobs/{job}` 返回任务详情，包括要求快照、`source_node_id`、`retry_of_job_id`、`provider_task_id`、单价和估算费用。RightAPI 返回异步任务号时立即保存，失败或本地超时后仍可用于核对。

价格按用户提供的按次报价配置，以整数美分存储，币种为 USD。

| 模型 | `unit_price_cents` |
| --- | --- |
| `gpt-image-2` | 10 |
| `gpt-image-2.5-flare`、`gpt-image-2.5-sunburst` | 20 |
| `gpt-image-2.6-flare`、`gpt-image-2.6-sunburst` | 20 |
| 本地演示模式 | 0 |

每次提交时固定模型、尺寸和单价。成功后 `estimated_cost_cents` 等于单价，`billing_status` 为 `estimated`。已定价付费任务排队、执行中或失败时为 `pending`，金额留空；未配置价格的模型和旧付费任务为 `unknown`。本地演示任务始终记 0。费用属于估算，失败和超时调用的实际收费需要供应商确认。重试沿用原要求快照、源图和提示词，新建 Job，并按重试时选择的模型和价格记录。

`GET /api/decks/{deck}/costs` 返回 `currency`、`estimated_cost_cents`、`job_count`、`pending_job_count` 和 `unknown_job_count`，演示稿详情也包含同样的 `costs` 字段。累计费用包含已删除页面的 Job，删除演示稿后仍可读取其费用汇总。若调用期间删页，已完成的生成结果和费用仍会保存。

完整字段和关系见 [数据库设计](docs/database-design.md)。

## 文稿导入、多候选生成与空间清理

在安装了 Microsoft PowerPoint 的 Windows 电脑上打开本机工作台，点击首页的「导入文稿」并选择 `.pptx` 文件（最多 100 MB、500 页）。工作台按原顺序把每页转为 PNG，保留原始宽高比，长边为 1920 像素。新项目以文件名命名，每页自动采用对应图片，可直接导出。文字和图形会合成一张静态图片，动画和可编辑对象不会保留。旧版 `.ppt` 文件请先在 PowerPoint 中另存为 `.pptx`。

在上述环境中执行 `mvn package` 后，可运行 `python tests/smoke_pptx.py`。测试在临时目录里导出并重新导入一份包含重复页的文稿，检查图片尺寸、顺序、自动采用和错误文件处理。

首页提供“导入文稿”和“下载文稿模板”。导入按页组织的 JSON 后创建一份新演示稿，并自动填入各页内容、必含文字与风格。示例见 [文稿模板](src/main/resources/web/import-example.json)。顶层提供必填的 title 和非空 slides 数组，style 可选。每页可填 title、page_type、required_text、content、local_style，缺省类型为“内容”，其他字段为空字符串。文件上限为 8 MB，页内内容字段沿用 4000 字符上限，任一页面校验失败时整份导入回滚。

左侧页面列表上方可选择每页候选数，界面支持 1 到 4 张。单页生图、修改图片和“生成所有页”均使用此数量。后端按设置中的“同时生图任务数”执行生图任务，默认 4，0 表示不限，每张结果各自对应一个 Job，分别记录费用与失败原因。整稿生成会根据各页当前要求创建新候选图，已有采用图由用户按需切换。整稿进度显示成功数和失败数，可一键重试该批失败任务。

| 操作 | 接口及行为 |
| --- | --- |
| 导入文稿 | POST /api/decks/import，请求体为模板 JSON，返回新演示稿 id |
| 导入 PowerPoint | POST /api/decks/import-pptx?title=项目名，请求体为 PPTX 文件，返回新演示稿 id，仅限本机 |
| 单页多个候选 | POST /api/slides/{slide}/generate，增加 count；修改图时继续传 parent 和 instruction。返回首个 id 以及全部 jobs ID |
| 整稿生成 | POST /api/decks/{deck}/generate，传 count，返回全部 jobs ID。未传 count 时每页生成一张，API 支持 1 到 16 张 |
| 回收站 | GET /api/trash，列出可恢复的项目、页面和候选图及到期时间 |
| 恢复记录 | POST /api/trash/restore，传 kind（deck、slide 或 candidate）和 id |
| 批量恢复 | POST /api/trash/restore-batch，传 items 数组，每项含 kind 和 id |
| 永久删除 | POST /api/trash/delete-batch，传 items 数组，仅处理可操作的回收站记录 |
| 回收站内容 | GET /api/trash/{kind}/{id}/contents，查看已删除项目或页面的页面要求与图片 |
| 单独处理候选图 | POST /api/trash/candidate/restore-to 或 delete，传候选图所属回收站记录的 kind、id 和图片节点 node。恢复时另传目标页面 slide |
| 移除候选图 | DELETE /api/nodes/{id}，采用图须先换图或取消采用 |
| 批量整理候选图 | POST /api/decks/{deck}/discard-candidates，只处理已有采用图的页面，返回 moved |
| 项目空间 | GET /api/decks 的每个项目包含 storage，其中 image_bytes 为去重图片文件大小，export_bytes 为导出文件大小，total_bytes 为两者之和 |

在首页或项目页面打开回收站，可以按项目、页面、候选图筛选，勾选后批量恢复。删除项目时，项目内的页面、图片和工作台内的导出随项目保留。删除页面时，页面和页内图片一起保留。点击「查看内容」可展开页面要求与图片，缩略图可点开查看原图。恢复上级时，之前单独删除的下级仍留在回收站。项目由所有者删除和恢复。有编辑权限的成员可以删除和恢复页面及候选图。

在已删除项目或页面的「查看内容」里，可以单独恢复或永久删除未采用的候选图。单独恢复可选择任意有编辑权限的有效项目和页面，图片在目标页面以候选图出现。采用图随原页面恢复。

回收站的保留期为 30 天。工作台在启动时及运行期间每天检查到期记录。用户也可以勾选记录后选择「永久删除所选」。清理先提交数据库状态，再删除磁盘文件。仍被其他图片节点、有效素材、历史导出或未完成的任务引用的文件会保留。永久删除项目时，项目在工作台内的导出副本也会清理。文件删除失败会在后续检查中重试。

首页项目卡片展示实际图片文件加导出文件的占用空间，包含回收站页面仍保留的文件，每个项目内部按文件去重。共享文件会分别计入引用它的项目，所有项目数字之和可能大于磁盘的实际总占用。数据库、设置与临时文件不计入此数字。

迁移保留原回收站时间和清理期限。

设置中的“同时生图任务数”保存到本机 settings.properties，保存后立即生效，重启后保留。调小数值时已运行的任务继续完成，新任务等到空位后启动。GET /api/settings 返回 generationConcurrency，POST /api/settings 可传非负整数 generationConcurrency，旧调用省略该字段时保留原值。
