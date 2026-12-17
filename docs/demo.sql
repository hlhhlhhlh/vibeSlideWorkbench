-- 在新建并已初始化的演示库中执行一次。数据为虚构课程示例。
SET NAMES utf8mb4;
START TRANSACTION;
INSERT INTO decks(title,style) VALUES ('数据库课设答辩','简洁、蓝白配色');
SET @deck=LAST_INSERT_ID();
INSERT INTO slides(deck_id,position,title) VALUES (@deck,1,'系统概览');
SET @slide=LAST_INSERT_ID();
INSERT INTO slide_requirements(slide_id,revision,page_type,required_text,content,local_style)
VALUES (@slide,1,'cover','演示稿协作工作台','展示一次从页面编辑到版本保存的流程','简洁');
INSERT INTO slides(deck_id,position,title) VALUES (@deck,2,'数据设计');
SET @slide=LAST_INSERT_ID();
INSERT INTO slide_requirements(slide_id,revision,page_type,required_text,content,local_style)
VALUES (@slide,1,'content','概念模型','说明用户、项目和页面的关系','');
COMMIT;
SELECT d.title,s.position,s.title,r.required_text FROM decks d JOIN slides s ON s.deck_id=d.id
JOIN slide_requirements r ON r.slide_id=s.id AND r.revision=s.requirements_revision
WHERE d.id=@deck ORDER BY s.position;
