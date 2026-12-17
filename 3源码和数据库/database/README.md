# MySQL 数据库

使用 MySQL 8.4 和 UTF-8。通过项目启动器初始化时会自动加载表结构，跳过第 1 步。

1. **建库**　在新建的空库中执行 [mysql.sql](mysql.sql) 一次，创建 15 张基本表、13 个视图、27 条外键、24 个触发器、1 个函数和 1 个存储过程。需要支持 DELIMITER 的 MySQL 客户端。
2. **演示**　在同一库执行 [demo.sql](demo.sql) 一次，新增一份演示稿、两页文稿和两条初始页面需求。演示数据为虚构内容。
3. **核验**　执行 [core-model.sql](core-model.sql) 返回 6 类实体和 9 类联系的实例数。仅导入上述示例时应有 1 个项目、2 个页面和 2 条项目包含页面的联系。

在项目根目录启动 MySQL 命令行客户端，连接到独立的新实例后，可按以下顺序手工安装。数据库名可按需调整。

```sql
CREATE DATABASE slidebranch CHARACTER SET utf8mb4;
USE slidebranch;
SOURCE database/mysql.sql
SOURCE database/demo.sql
SOURCE database/core-model.sql
```

手动安装后请按[项目说明](../README.md)配置外部 JDBC 连接。应用读写账号需有本库的 SELECT、INSERT、UPDATE、DELETE 和 EXECUTE 权限。
