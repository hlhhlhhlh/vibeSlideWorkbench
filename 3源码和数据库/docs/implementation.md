# SlideBranch 数据库实现报告

## 设计与实现的对应关系

[核心概念模型](database-design.md)描述 6 类实体、9 类联系。[物理模型](physical-model.md)列出15 张基本表和 27 条外键。旧版 19 表数据库须先迁移。两端同库时，在 MySQL 客户端选择启动器 status 显示的业务库后执行 `source database/core-model.sql`，返回 E1 至 E6、R1 至 R9 的实例数。仅在工作台和配套云端使用同一库时执行，分库部署不要跨服务授权。

重复接受同一邀请沿用已有权限。查看邀请不能降低编辑权限，编辑邀请可将查看者升级。所有者主动降级成员时会撤销原邀请，避免被旧链接重新提升。复测命令如下。

```powershell
python tests/smoke_3nf.py
python tests/smoke_core_model.py
python tests/smoke_concurrency.py
```

## 1. 运行环境与部署

本次使用 MySQL 8.4.13、Connector/J 9.3.0、Java 21 以上版本与 Maven。工作台和云端分别打包为 slidebranch.jar 与 slidebranch-cloud.jar。两者使用 shared/MySql.java 建立连接，统一按 UTC 读写时间。项目库由工作台管理，账号和公共图库由云端服务管理。工作台通过 HTTP 请求云端，无需从浏览器连接数据库。

### 一键启动与状态检查

Windows 下运行 start-slidebranch.cmd。配置方法见 [启动说明](../README.md)。启动器按数据库、账号服务、工作台的顺序检查就绪状态。已配置外部服务时复用对应服务。本机数据库已初始化时不重复导入。工作台顶部「管理员登录」使用原有验证码流程，后台接口仍校验服务端身份。

GET /api/services 返回工作台、数据库和账号服务三项状态。工作台用 JDBC isValid 检查当前连接，账号服务的 GET /api/health 检查账号、会话、图库和日志四个数据源能否读取。状态接口不返回密码、数据库地址或管理员邮箱。未配置、连接失败、旧版不支持检测以及账号库异常分别提示。测试命令为 python tests/smoke_launcher.py。

### 分别启动服务

从项目根目录执行。当前电脑已完成初始化，直接运行以下命令即可。app 会尝试启动本项目的 MySQL 实例。工作台默认监听 8080，端口被占用时先设置环境变量 SLIDEBRANCH_PORT。

```powershell
python tools/local_mysql.py app
```

仅在新电脑首次部署时执行以下步骤。准备 JDK 21 或更高版本，将 MYSQL_BIN 指向包含 mysqld.exe 的目录。运行前先关闭旧版工作台及旧云服务。

```powershell
$env:MYSQL_BIN = 'C:\Program Files\MySQL\MySQL Server 8.4\bin'
mvn package
python tools/local_mysql.py init
python tools/local_mysql.py status
```

init 只接受尚未创建的 data/mysql-local 目录。脚本在 127.0.0.1 的 13317 端口创建独立实例，生成两个随机密码。应用使用 slidebranch 账号，拥有业务库读写和例程执行权限。credentials.json 存有明文凭据，限制该目录访问，禁止提交或随报告打包。停止工作台和云服务后，可用 python tools/local_mysql.py stop 关闭该实例。不要手动启动已停止的实例目录中的第二个数据库进程。

### 云端联调

在另一个终端设置 SLIDEBRANCH_CLOUD_ADMIN_EMAIL、SLIDEBRANCH_SMTP_USERNAME 和 SLIDEBRANCH_SMTP_PASSWORD。发信服务器配置见 [云端部署](cloud-deployment.md)。运行 python tools/local_mysql.py cloud。启动工作台前设置以下变量，再在工作台点击邮箱登录。

```powershell
$env:SLIDEBRANCH_CLOUD_URL = 'http://127.0.0.1:8090'
python tools/local_mysql.py app
```

独立部署时，两端可分别用 SLIDEBRANCH_MYSQL_URL、SLIDEBRANCH_MYSQL_USER、SLIDEBRANCH_MYSQL_PASSWORD 配置 JDBC 连接，直接运行对应 JAR。URL 示例为 jdbc:mysql://127.0.0.1:3306/slidebranch。使用已建好的空库，每个库仅执行一次 database/mysql.sql。不要在同一项目库上启动不同数据目录的工作台。

## 2. 数据迁移与回退

### 从本机旧版 MySQL 升级

仅用于由 tools/local_mysql.py 管理、工作台和配套云端共用的旧 19 表库。先停止两个 Java 服务和其他写入，备份文件目录与数据库。首次安装直接使用 init，已切换的电脑无需再升级。

```powershell
mvn package
python tools/local_mysql.py start
python tools/upgrade_3nf.py
python tools/local_mysql.py status
```

脚本锁住两个数据目录，从 slidebranch 一致性快照生成新库 slidebranch3nf。它不会覆盖已存在的目标库。逐字段比对转换后的记录，核对视图行数并确认源数据未变后，授予应用账号目标库读写和例程执行权限，最后创建 data/mysql-local/use-3nf。启动器根据此标记选择新库。外部 JDBC 配置优先，脚本不会切换外部数据库。

迁移保留云端账号、公共图片、导出文件对应的编号。按规范化邮箱合并匹配的云身份，归档作者单独保留。重排冲突编号时同步修改工作台引用，公共标签按原顺序逐行保存。旧 MySQL 登录会话保留。旧账号、图库分属不同服务时不要跨服务合并身份。

回退前停止两端服务，另行保存切换后的新数据。恢复迁移时点的文件目录、旧版程序和原库配置，将 use-3nf 标记改名停用。两个库不会自动同步。迁移过程不会删除原库，图片和导出文件仍使用原目录。

### SQLite 历史数据与离线导入

tools/migrate_mysql.py 用只读连接读取 SQLite v13 或 v14，先检查外键、当前需求指针和重试顺序。导入时先创建表，按映射写入历史记录，再创建外键、视图、触发器。这样不会把已完成任务当成新任务拦截。新建外键时 InnoDB 检查已有引用。DDL 分阶段提交，失败后应检查错误并换新空库重试。

手动迁移可用下列命令生成一次性 SQL，在新的空库中通过 mysql 客户端执行 source target/import.sql。增加 --cloud cloud-data 可同时导入 accounts.db 和 gallery/gallery.db，省略该参数时创建空的云端表。导入文件包含业务数据，应妥善保管并在核验后移除。

```powershell
python tools/migrate_mysql.py target/import.sql --workspace data
```

迁移不复制图片和导出文件，保留 assets、exports 和 gallery/images 相对路径。切换前备份数据库与文件目录。旧 SQLite 文件保持原状。回退时关闭新服务，恢复同一时间点的旧文件目录与旧版程序。切换后产生的 MySQL 变更不会自动回写 SQLite。

| 本机核验项 | 旧库 | 新库 |
| --- | ---: | ---: |
| MySQL 基本表（含云端） | 19 | 15 |
| 全部基本表数据行 | 46 | 46 |
| 项目 / 页面 | 3 / 10 | 3 / 10 |
| 页面需求 / 图片节点 | 12 / 7 | 12 / 7 |
| 素材文件记录 / 生成任务 / 项目活动 | 7 / 1 / 6 | 7 / 1 / 6 |

## 3. 注册、审核与日志

1. 新成员首次通过邮箱验证码验证，CloudAuth 创建 pending 账号并提示等待审核。未通过的账号拿不到授权码。配置管理员首次验证直接启用。
2. 管理员打开账号面板中的「审核与日志」，在注册审核页按邮箱查找申请。通过后，申请人重新登录即可进入工作台。驳回后该邮箱继续被阻止。
3. 成员提交公共图片时，CloudGallery 校验格式、尺寸和配额，保存原图和缩略图。待审图片在公共查询、详情和直接图片请求中均不可见，管理员可打开原图核对。
4. 工作台将审核请求转发到云端的 POST /api/admin。云端先校验会话和管理员身份，再调用 review_submission。过程以对象类别、对象编号及待审状态为更新条件。只有更新一行才能记录审核事件并提交。重复请求回滚，返回 409。
5. 注册、会话创建和素材上传通过触发器写入 audit_log。管理员可以按邮箱或事件编码搜索，如 image_approved。页面显示待审数，以及 approval_rate 函数计算的累计通过率。两类日志写入 event_log，audit_log 和 project_activity 分别展示云端与工作台事件。

```sql
SELECT approval_rate(2, 3) AS percent_approved;
SELECT event_type, COUNT(*) AS events
FROM audit_log GROUP BY event_type ORDER BY events DESC;
EXPLAIN SELECT id FROM images WHERE state='pending' ORDER BY id DESC LIMIT 12;
```

## 4. 分页与并发

项目和本地素材在筛选后每页显示 12 条，保留原客户端排序。云端图库按编号倒序，每页 48 条，窗口函数返回匹配总量。审核和日志按编号倒序，每页 12 条，使用参数化 LIMIT 与 OFFSET。上述工作台列表均提供上一页、下一页和输入页码跳转。历史版本和费用明细保留原游标接口。

同一工作台内的 JDBC 事务由 Database.transaction 串行执行。多人编辑采用版本号校验，过期请求返回 409。队列按状态和编号建立联合索引。更新、失败重试与导出快照的约束见 [设计报告](database-design.md)。

## 5. 验证记录

在本机独立实例运行时执行下列测试。每组创建随机的测试库，完成后删除自己创建的测试库。

| 命令 | 复测内容 | 结果 |
| --- | --- | --- |
| python tests/smoke_coursework.py | Excel 往返、导入回滚、生成选图、权限、Word 报告、素材清理、回收站恢复 | 通过 |
| python tests/smoke_concurrency.py | 双客户端改名、文本保存、换图、版本恢复及冲突回滚 | 通过 |
| python tests/smoke_queue.py | 中断恢复、非法状态迁移、领取顺序、重试来源 | 通过 |
| python tests/smoke_statistics.py | 并列排名、累计费用、明细翻页和越权访问 | 通过 |
| python tests/smoke_cloud_session.py | 模拟云端登录回调、分享权限和会话撤销 | 通过 |
| python tests/smoke_review.py | 真实云服务和测试会话、权限、重复审核、图片直链、日志分页、两次通过一次驳回得到 66.67% | 通过 |

云端测试未连接真实 SMTP。未执行 PPTX 导入故障排查、Windows 安装包或远程服务器部署。
