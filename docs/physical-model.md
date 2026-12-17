# MySQL 物理模型

根据本机 MySQL 8.4 系统目录核对，共 19 张基本表、29 条外键。这里列出的外键包含技术依赖和同一对象内部的引用，不直接用来计算概念图中的菱形数量。

## 基本表对照

| 序号 | 基本表 | 模型对应及用途 |
| --- | --- | --- |
| 1 | `assets` | E4、E5、R7，按摘要去重的物理文件 |
| 2 | `audit_log` | 系统审计，保留注册、登录和审核记录 |
| 3 | `cloud_sessions` | 登录会话，令牌到期与撤销 |
| 4 | `cloud_users` | E1、R5，认证与注册审核 |
| 5 | `deck_members` | R1，协作者权限 |
| 6 | `deck_version_slides` | R7，保存时的页面内容 |
| 7 | `deck_versions` | E6、R6、R9，内容版本 |
| 8 | `decks` | E2、R1，项目、所有者与邀请 |
| 9 | `export_items` | R8，冻结的选图顺序 |
| 10 | `exports` | E6、R6，导出快照与任务状态 |
| 11 | `generation_jobs` | E4 的生成过程、费用与失败重试 |
| 12 | `image_nodes` | E4、R3、R4，候选图及其来源 |
| 13 | `images` | E5、R5，公开前审核 |
| 14 | `library_item_tags` | E5 的有序标签 |
| 15 | `library_items` | E5、R4，本地素材 |
| 16 | `project_activity` | 编辑事件，含归档版本名 |
| 17 | `slide_requirements` | E3，需求修订历史 |
| 18 | `slides` | E3、R2、R3，页面与采用指针 |
| 19 | `workbench_identities` | E1、R1、R9，协作身份和归档作者 |

## 全部外键

“允许空值”指子表的外键列。RESTRICT 和 NO ACTION 均阻止删除仍被引用的父记录，CASCADE 随父记录清除明细。

| 编号 | 子表列 | 引用列 | 允许空值 | 删除规则 |
| --- | --- | --- | --- | --- |
| 1 | `audit_log.actor_id` | `cloud_users.id` | 否 | NO ACTION |
| 2 | `cloud_sessions.user_id` | `cloud_users.id` | 否 | NO ACTION |
| 3 | `deck_members.deck_id` | `decks.id` | 否 | NO ACTION |
| 4 | `deck_members.user_id` | `workbench_identities.id` | 否 | NO ACTION |
| 5 | `deck_version_slides.asset_id` | `assets.id` | 是 | NO ACTION |
| 6 | `deck_version_slides.source_slide_id` | `slides.id` | 否 | NO ACTION |
| 7 | `deck_version_slides.version_id` | `deck_versions.id` | 否 | CASCADE |
| 8 | `deck_versions.created_by` | `workbench_identities.id` | 是 | NO ACTION |
| 9 | `deck_versions.deck_id` | `decks.id` | 否 | NO ACTION |
| 10 | `decks.owner_id` | `workbench_identities.id` | 是 | NO ACTION |
| 11 | `export_items.export_id` | `exports.id` | 否 | NO ACTION |
| 12 | `export_items.node_id` | `image_nodes.id` | 否 | NO ACTION |
| 13 | `exports.deck_id` | `decks.id` | 否 | NO ACTION |
| 14 | `generation_jobs.requirements_id` | `slide_requirements.id` | 是 | NO ACTION |
| 15 | `generation_jobs.retry_of_job_id` | `generation_jobs.id` | 是 | NO ACTION |
| 16 | `generation_jobs.source_node_id` | `image_nodes.id` | 是 | NO ACTION |
| 17 | `image_nodes.library_item_id` | `library_items.id` | 是 | NO ACTION |
| 18 | `image_nodes.own_asset_id` | `assets.id` | 是 | NO ACTION |
| 19 | `image_nodes.requirements_id` | `slide_requirements.id` | 是 | NO ACTION |
| 20 | `images.user_id` | `cloud_users.id` | 否 | NO ACTION |
| 21 | `library_item_tags.library_item_id` | `library_items.id` | 否 | CASCADE |
| 22 | `library_items.asset_id` | `assets.id` | 否 | NO ACTION |
| 23 | `project_activity.actor_id` | `workbench_identities.id` | 是 | NO ACTION |
| 24 | `project_activity.archived_deck_id` | `decks.id` | 是 | NO ACTION |
| 25 | `project_activity.slide_id` | `slides.id` | 是 | NO ACTION |
| 26 | `project_activity.version_id` | `deck_versions.id` | 是 | NO ACTION |
| 27 | `slide_requirements.slide_id` | `slides.id` | 否 | NO ACTION |
| 28 | `slides.deck_id` | `decks.id` | 否 | NO ACTION |
| 29 | `slides.selected_node_id` | `image_nodes.id` | 是 | NO ACTION |

## 需要结合触发器和事务检查的约束

- 选图外键仅验证候选图存在。触发器再校验同页归属。
- 当前页面的需求修订号通过事务和更新触发器维护，首版需求与页面一同写入。
- 导出项外键保证项目输出和候选图存在，触发器验证候选图归属于导出项目。
- 审核日志的目标编号按事件类别解释，允许删除图片后保留历史记录。

[工作台建表脚本](../src/main/resources/mysql.sql) · [云端建表脚本](../src/main/resources/mysql-cloud.sql) · [返回概念模型](database-design.md)
