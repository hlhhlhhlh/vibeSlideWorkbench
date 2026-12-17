# SlideBranch 物理模型

本机 MySQL 8.4 的系统目录中有 15 张 InnoDB 基本表、13 个视图、27 条外键和 24 个触发器。另有审核过程 `review_submission` 和通过率函数 `approval_rate`。字段清单只统计基本表。

## 基本表与字段

| 基本表 | 字段（按定义顺序） |
| --- | --- |
| `assets` | id, sha256, storage_key, mime_type, width, height, byte_size, purged_at, file_deleted_at |
| `cloud_sessions` | token_hash, user_id, expires_at |
| `deck_members` | deck_id, user_id, permission |
| `deck_version_slides` | version_id, source_slide_id, position, title, page_type, required_text, content, local_style, asset_id |
| `decks` | id, title, created_at, style, deleted_at, purge_after, purged_at, owner_id, invite_token_hash, invite_permission, invite_expires_at |
| `event_log` | id, actor_id, target_id, action, slide_id, page_number, page_title, version_id, archived_deck_id, archived_version_name, created_at |
| `export_items` | export_id, position, node_id |
| `generation_jobs` | id, requirements_id, source_node_id, retry_of_job_id, project_style_at_submission, instruction, provider, model, image_size, provider_task_id, unit_price_cents, status, error_message, created_at, started_at, finished_at |
| `image_nodes` | id, own_asset_id, job_id, library_item_id, requirements_id, project_style_at_upload, created_at, cleared_at, deleted_at, purge_after |
| `material_tags` | material_id, tag, position |
| `materials` | id, name, created_at, asset_id, deleted_at, user_id, format, storage_id, width, height, byte_size, thumbnail_bytes, state |
| `principals` | id, name, kind, linked, state, registered_at |
| `slide_requirements` | id, slide_id, revision, page_type, required_text, content, local_style |
| `slides` | id, deck_id, position, title, selected_node_id, deleted_at, requirements_revision, purge_after, purged_at, edit_revision |
| `snapshots` | id, deck_id, created_at, name, deck_title, deck_style, created_by, format, status, error_message, finished_at, file_deleted_at |

## 外键

| 引用列 | 目标键 | 可空 | 删除规则 |
| --- | --- | --- | --- |
| `cloud_sessions.user_id` | `principals.id` | NO | NO ACTION |
| `deck_members.deck_id` | `decks.id` | NO | NO ACTION |
| `deck_members.user_id` | `principals.id` | NO | NO ACTION |
| `deck_version_slides.asset_id` | `assets.id` | YES | NO ACTION |
| `deck_version_slides.source_slide_id` | `slides.id` | NO | NO ACTION |
| `deck_version_slides.version_id` | `snapshots.id` | NO | CASCADE |
| `decks.owner_id` | `principals.id` | YES | NO ACTION |
| `event_log.actor_id` | `principals.id` | YES | NO ACTION |
| `event_log.archived_deck_id` | `decks.id` | YES | NO ACTION |
| `event_log.slide_id` | `slides.id` | YES | NO ACTION |
| `event_log.version_id` | `snapshots.id` | YES | NO ACTION |
| `export_items.export_id` | `snapshots.id` | NO | NO ACTION |
| `export_items.node_id` | `image_nodes.id` | NO | NO ACTION |
| `generation_jobs.requirements_id` | `slide_requirements.id` | YES | NO ACTION |
| `generation_jobs.retry_of_job_id` | `generation_jobs.id` | YES | NO ACTION |
| `generation_jobs.source_node_id` | `image_nodes.id` | YES | NO ACTION |
| `image_nodes.library_item_id` | `materials.id` | YES | NO ACTION |
| `image_nodes.own_asset_id` | `assets.id` | YES | NO ACTION |
| `image_nodes.requirements_id` | `slide_requirements.id` | YES | NO ACTION |
| `material_tags.material_id` | `materials.id` | NO | CASCADE |
| `materials.asset_id` | `assets.id` | YES | NO ACTION |
| `materials.user_id` | `principals.id` | YES | NO ACTION |
| `slide_requirements.slide_id` | `slides.id` | NO | NO ACTION |
| `slides.deck_id` | `decks.id` | NO | NO ACTION |
| `slides.selected_node_id` | `image_nodes.id` | YES | NO ACTION |
| `snapshots.created_by` | `principals.id` | YES | NO ACTION |
| `snapshots.deck_id` | `decks.id` | NO | NO ACTION |

## 视图

| 用途 | 视图 |
| --- | --- |
| 隔离工作台作者和注册用户 | workbench_identities、cloud_users |
| 区分本地与公共素材 | library_items、images |
| 区分版本与导出 | deck_versions、exports |
| 隔离项目操作和云端审计 | project_activity、audit_log |
| 关联当前需求、任务来源、文件、事件归属和标签 | slide_details、generation_job_details、image_node_details、project_activity_details、library_item_details |

前八个视图用 WITH CASCADED CHECK OPTION 限制通过视图写入的行。视图只区分业务范围，服务端仍须检查登录身份和访问权限。审核对象 target_id 由事件类型解释，保留删除前的对象编号，没有指向多个表的外键。

[统一建表脚本](../src/main/resources/mysql.sql) · [候选键与范式分析](database-design.md) · [迁移与测试](implementation.md)
