# SlideBranch

SlideBranch 用整页图片制作演示稿。每页可以保存多个生成、上传或编辑得到的图片版本，采用的版本用于导出。

## 本地运行

需要 JDK 21 和 Maven。Windows 上若 `java -version` 显示 Java 8，先在当前 PowerShell 中设置 JDK 路径。下面是这台电脑上的示例。

```powershell
$env:JAVA_HOME = 'D:\back\JAVA_21'
mvn package
& "$env:JAVA_HOME\bin\java.exe" -jar target/slidebranch.jar
```

打开 [http://127.0.0.1:8080](http://127.0.0.1:8080)。Windows 新安装 Maven 后，新开 PowerShell 以加载更新的 PATH。

首次运行默认进入本地演示模式。生成原图时使用占位图，修改时在父图上叠加本次指令，便于在没有 API 密钥时验证整个流程。

## 多用户与项目共享

1. 点右上角「账号」，注册并登录。首个账号成为本机工作区管理员，并接管已有的本地项目。启用账号前可继续按原来的单用户方式使用。
2. 用普通窗口和无痕窗口打开同一个工作台地址，分别登录两个账号。每个账号首页只显示自己创建、导入或别人共享给它的项目。
3. 项目所有者打开项目后点「邀请协作」，可按用户名添加成员，或生成邀请链接。查看者可以浏览和下载已有导出，编辑者可以修改页面。共享权限由项目所有者维护。

绘图设置由首个账号管理，素材库在工作区内共享。启动本副本时使用独立的数据目录，可从上游 v5 数据库升级。

### 多台电脑分工编辑

1. 正常打开工作台并登录。项目所有者打开演示稿，点「邀请协作」，选择权限并生成链接。工作台自动开启局域网共享。
2. 点「复制链接」发给同一局域网的队友。队友打开邀请链接、登录或注册后会加入对应项目，可以各自分工编辑不同页面。
3. 邀请链接有效期为 24 小时。生成新链接会替换旧链接，也可主动撤销。移除成员或把编辑者降为查看者时，当前链接一并失效。

邀请使用同一局域网的 HTTP 地址，主机需保持工作台运行。若防火墙拦截，可在可信专用网络允许 Java 的入站访问。也可用 `SLIDEBRANCH_BIND` 手动指定主机网卡的私有 IPv4 地址。

## 生成可编辑页面

在「设置 → 组件生成（文本模型）」填写 API 地址、模型名称以及服务需要的密钥。Right Code 的 GPT/Codex 渠道填 `https://api.site/v1`，工作台会调用 `/responses`。Gemini 文本模型填 `https://api.site/v1beta/models`，工作台会调用对应模型的流式接口。其他服务可填兼容 `/chat/completions` 的基础地址，或直接填完整的 `/responses` 地址。也可以在启动前配置 `LAYOUT_API_BASE`、`LAYOUT_MODEL` 和 `LAYOUT_API_KEY`。本机保存的密钥使用 Windows 用户数据保护服务加密。

填写页面内容后点「生成可编辑页面」。文本模型安排独立的文字框和图片组件，照片和插画由设置中的绘图模型生成。每页至多生成 3 张组件图片，分别进入生图队列并记录费用。空白页首次成功生成时会自动应用方案；已有布局的页面可在「布局方案」中预览并应用。应用时会保留原布局，之后可以切换回来。其他成员在生成期间修改页面时，结果仍保存为方案，应用前会检查页面版本。

页面下方的「修改整页」以已保存的页面为起点。一次提示词可同时修改文字、排版和图片组件，只有需要更改画面或新插图时才调用绘图模型。旧布局保存在「布局方案」里。

「全部生成布局」会为每张已填写内容的页面新增一个方案。若要生成整页图片候选，使用页面文字面板的「生成候选图」或图片面板的「全部生图」。

## 页面布局

在页面标题旁点击「编辑布局」，可插入本页候选图或素材库图片。在 16:9 画布上拖动元素、拖右下角手柄缩放，也可以在右侧输入位置和尺寸。在「文字内容」中选中一段文字后，可单独修改该段的字体、字号和颜色。

在候选图预览中点「用这张图排版」，可以用该图铺满画布。底图锁定在最底层，已有元素会保留。再次从另一张候选图进入时可以更换底图。可在元素列表选中底图并移除。

编辑器支持撤销、重做和复制元素。拖动或缩放元素时，可用参考线吸附到画布或其他元素的边缘与中心。取消勾选「吸附对齐」可以自由调整。

「保存布局」保留可编辑草稿。点击「导出 → 可编辑 PPTX」可将文字框及其中的局部格式和独立图片写入 PowerPoint。仅有采用图的旧页面会把该图放在一个图片对象中。要导出图片式 PDF，可以从布局生成整页候选图并采用。

当前布局存在 `slides.layout_json`，保存项目版本时会随页面写入 `deck_version_slides.layout_json`。可选方案存在 `slides.layout_options_json`。回收站清理会检查当前布局、可选方案和历史布局对图片的引用。

旧稿件和历史版本中已有的母版、形状可继续预览和导出。

## 版本管理

在项目顶部点击「保存版本」，为当前稿创建命名版本。版本记录保存人、时间、项目风格、页面顺序、文字要求和各页采用图。

点击「版本管理」，已保存版本和协作操作按日期显示在同一条时间线里，可以按编辑者和日期范围筛选。点击版本进入全页对比。左侧用缩略图和页码标出新增、删除和修改的页面，选中后并排查看旧版及当前稿的文字和采用图。删除文字用红色标记，新增文字用绿色标记。也可将右侧目标切换为另一已保存版本。

项目所有者和编辑者可保存版本或从历史版本创建可编辑副本。查看者可浏览版本。项目所有者可删除版本。副本拥有独立的项目和页面，采用图复用同一份磁盘文件。

对比目标为「当前稿」时，所有者和编辑者可在有内容变更的页面上点「将此页恢复到当前稿」。恢复会替换该页的标题、类型、文字要求、页面风格和采用图，保留当前页序以及已有候选图。如果对比后页面又被修改，刷新后可重新确认。已经移入回收站的页面可先从回收站恢复。

时间线显示操作人、新增或删除的页面、文字要求和采用图变更、单页恢复等记录。业务修改与记录在同一事务提交。操作记录从引入日志功能后开始积累，已有版本会一同显示。项目永久清理时，版本和操作记录一并移除。

版本引用的采用图纳入回收站的引用检查。项目在回收站时保留版本，项目永久清理时一并移除版本。

## 使用 RightAPI 生图与编辑

打开工作台右上角「设置」，填写 RightAPI 密钥、模型和尺寸并保存。设置适用于本机所有演示稿，重启后自动加载。密钥使用当前 Windows 账户加密保存在数据目录的 `settings.properties` 中。保留密钥框为空可单独调整模型或尺寸。

也可以通过环境变量配置。在项目目录打开 PowerShell，输入具有 GPT Image 绘图权限的 RightAPI 渠道密钥，再启动后端。

```powershell
$env:RIGHTAPI_KEY = [System.Net.NetworkCredential]::new('', (Read-Host 'RightAPI Key' -AsSecureString)).Password
& 'D:\back\JAVA_21\bin\java.exe' -jar target/slidebranch.jar
```

启动信息中的 `[rightapi]` 表示已选择中转服务。默认使用 `gpt-image-2` 和 1536×864，可通过 `IMAGE_MODEL` 和 `IMAGE_SIZE` 修改。服务地址默认是 `https://api.site/v1`，覆盖时使用 `RIGHTAPI_BASE`。同时配置 RightAPI 和直连图像 API 的密钥时，这些模型优先使用 RightAPI。

在「组件生成」中已有百炼工作空间地址和密钥时，选择 `qwen-image-3.0` 或 `qwen-image-3.0-pro` 作为绘图模型，即可通过同一个百炼工作空间生成候选图。启动信息显示 `[bailian]`。

若用 Right Code 的 Gemini 绘图模型，在「绘图模型」填 `gemini-3-pro-image-preview` 等生图模型 ID，密钥须绑定该模型所在的绘图渠道。工作台会将尺寸换算成模型支持的宽高比与分辨率档位。

生成新方案提交到 `/images/generations`，编辑已有图片提交到 `/images/edits`，使用 JSON 携带参考图。后端每 3 秒查询一次任务，收到图片地址后下载并保存到本页。详见 [RightAPI 绘图文档](https://docs.rightapi.ai/docs/rc_draw/)。

## 接入其他 OpenAI 兼容生图服务

在启动 Java 的同一个终端中把密钥配置为 `IMAGE_API_KEY`。其他变量可选。

| 环境变量 | 默认值 | 用途 |
| --- | --- | --- |
| `IMAGE_API_KEY` | 空 | API 密钥，放在服务端进程环境中 |
| `IMAGE_API_BASE` | `https://api.openai.com/v1` | 图像 API 基地址 |
| `IMAGE_MODEL` | `gpt-image-2` | 模型名称 |
| `IMAGE_SIZE` | `1536x864` | 模型输出尺寸，根据所用服务调整 |
| `SLIDEBRANCH_DATA` | `data` | SQLite、素材和导出目录 |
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
| 采用图片 | `POST /slides/{slide}/select`，如 `{"node":12}` | 仅在用户点「采用」时调用。预览状态由前端维护，导出读取每页的 `selected_node_id` |
| 重试失败任务 | `POST /slides/{slide}/retry`，如 `{"job":21}` | 用原来的要求快照、父图和提示词提交新任务 |

页面要求直接保存在 `slides`，`requirements_revision` 是本页内递增的版本号。新接口通过 `revision` 检查版本，上传时可用 `X-Requirements-Revision`。版本不符返回 409。同页旧图仍可作为 `parent`。每个 Job 的 `requirements_snapshot_json` 固定当时的要求和项目风格，`image_size` 固定输出尺寸。上传和素材拖入的节点独立保存要求快照，支持之后比较要求变化。

现有前端继续使用 `/board`、`board` 和 `X-Board-Id`。响应中的 `slides[].board_id` 是版本号的兼容别名，`boards` 数组提供当前各页要求；历史快照从 Job 或上传节点读取。`nodes[].generation_job_id`、`nodes[].parent_id` 和 `jobs[].parent_node_id` 也保留为兼容字段，实际表字段分别为 `job_id` 和 `source_node_id`。

首次出图和上传也需要显式采用。若有页面尚未采用图片，导出返回 409。导出任务创建后固定当时的页序和图片，之后换图不影响这次导出。

## 数据关系

数据库使用 SQLite，服务启动时执行 [schema.sql](src/main/resources/schema.sql)。图片存为文件，SQLite 按 SHA-256 记录和复用素材。

| 表 | 关系与用途 |
| --- | --- |
| `decks` | 一套演示稿包含多页和多次导出 |
| `slides` | 管理页序和当前选图，删除页面时保留历史 |
| `assets` | 保存文件名、格式、尺寸和校验值 |
| `library_items` | 保存素材名称和标签，引用去重后的文件 |
| `image_nodes` | 记录所属页面、文件、可选的来源素材和来源 Job；一个 Job 最多有一张结果图 |
| `generation_jobs` | 固定源图、页面要求快照、提示词、模型、尺寸和单价，记录执行状态和估算费用 |
| `exports` | 记录 PPTX 或 PDF 的导出任务 |
| `export_items` | 按导出页序保存当时选中的节点 |
| `project_activity` | 记录一次项目操作及其操作者，可关联被改动的页面和所用的项目版本 |

外键限制选图和父节点归属，节点生成后保持不可变。模型调用在数据库事务之外执行，成功后用短事务写入节点和状态。重启后会继续处理排队任务，中断的执行中任务标记为失败，可以从界面重试生成。导出时先保存图片和顺序的快照，再生成 16:9 文件。其他比例的图片按原比例居中，完整保留画面。

应用供本机单用户使用。备份时先停止应用，再复制整个数据目录。

升级路径包含版本 5 的页面要求合并迁移，移除 `boards` 表。旧页面、图片、采用记录和导出明细沿用原 ID，历史 Job 和上传节点保留原页面要求。旧库没有记录的历史项目风格、尺寸和付费任务价格保留为未知，旧排队任务继续按执行时配置的尺寸处理。迁移在事务中完成，并在提交前检查所有外键。

## 素材库后端接口

素材库支持上传图片、保存页面采用图和保存当前预览的候选图。保存时可选择已有分类、当场新建分类或保留未分类。素材库支持按分类查看，素材卡片上的「整理」可修改分类、名称和标签。

以下路径均以 `/api` 为前缀，写请求沿用 `X-SlideBranch: 1`。前端可在现有编辑器中接入这些接口。

| 操作 | 请求 | 响应 / 行为 |
| --- | --- | --- |
| 上传素材 | `POST /library/upload?name=Logo&tag=brand&tag=logo`，请求体为 PNG/JPEG 原始字节 | 201，`{"id":...}`。名称可省略，默认“未命名素材”；标签可重复传 `tag`。中文参数需 URL 编码。最大 20 MB |
| 列表和筛选 | `GET /library?q=Logo&tag=brand` | `{"items":[...]}`，按名称包含关系和标签精确匹配筛选，两个条件同时生效 |
| 素材分类 | `GET /library/categories` | 返回自定义分类。素材列表可用 `category` 传分类 ID 或 `uncategorized` |
| 保存项目图片 | `POST /slides/{slide}/save-material` 或 `POST /nodes/{node}/save-material` | 传 `name`、可选 `tags`、`category_id` 或 `category_name`。页面保存采用图，候选图保存指定节点，沿用原图片文件 |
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

首页提供“导入文稿”和“下载文稿模板”。导入按页组织的 JSON 后创建一份新演示稿，并自动填入各页内容、必含文字与风格。示例见 [文稿模板](src/main/resources/web/import-example.json)。顶层提供必填的 title 和非空 slides 数组，style 可选。每页可填 title、page_type、required_text、content、local_style，缺省类型为“内容”，其他字段为空字符串。文件上限为 8 MB，页内内容字段沿用 4000 字符上限，任一页面校验失败时整份导入回滚。

左侧页面列表上方可选择每页候选数，界面支持 1 到 4 张。单页生图、修改图片和“生成所有页”均使用此数量。后端按设置中的“同时生图任务数”执行生图任务，默认 4，0 表示不限，每张结果各自对应一个 Job，分别记录费用与失败原因。整稿生成会根据各页当前要求创建新候选图，已有采用图由用户按需切换。整稿进度显示成功数和失败数，可一键重试该批失败任务。

| 操作 | 接口及行为 |
| --- | --- |
| 导入文稿 | POST /api/decks/import，请求体为模板 JSON，返回新演示稿 id |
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

数据库启动时迁移至版本 14。可编辑 PPTX 复用导出任务表，将提交时的布局记录在 `exports.layout_snapshot_json`。先前的导出和下载继续有效。

设置中的“同时生图任务数”保存到本机 settings.properties，保存后立即生效，重启后保留。调小数值时已运行的任务继续完成，新任务等到空位后启动。GET /api/settings 返回 generationConcurrency，POST /api/settings 可传非负整数 generationConcurrency，旧调用省略该字段时保留原值。
