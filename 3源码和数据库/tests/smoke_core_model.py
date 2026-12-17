"""Verify all 15 projections with overlapping identifiers in a disposable schema."""
import subprocess
from mysql_fixture import Fixture, settings, test_directory
from local_mysql import ROOT, PORT, BIN, mysql, check


def smoke(data):
    settings(data)
    db = Fixture(data)
    seed = """

INSERT INTO workbench_identities(name,kind) VALUES
  ('one@example.org','archived'),('one@example.org','cloud'),('three@example.org','cloud');
UPDATE principals SET state='approved',registered_at=NOW() WHERE id=2;
INSERT INTO principals(name,state,linked,registered_at) VALUES('two@example.org','pending',FALSE,NOW());
INSERT INTO decks(title,owner_id) VALUES ('Proposal',2);
INSERT INTO deck_members VALUES(1,3,'editor');
INSERT INTO slides(deck_id,position,title) VALUES (1,1,'Cover');
INSERT INTO slide_requirements(slide_id,revision,page_type,required_text,content,local_style)
  VALUES (1,1,'cover','Title','','');
INSERT INTO assets(sha256,storage_key,mime_type,width,height,byte_size) VALUES('abc','one.png','image/png',1,1,1);
INSERT INTO library_items(asset_id,name) VALUES(1,'Same name');
INSERT INTO images(user_id,name,state,format,storage_id,width,height,byte_size,thumbnail_bytes)
  VALUES(2,'Same name','pending','png','one',1,1,1,1);
INSERT INTO image_nodes(library_item_id,requirements_id) VALUES(1,1);
UPDATE slides SET selected_node_id=1 WHERE id=1;
INSERT INTO deck_versions(deck_id,name,deck_title,deck_style,created_by) VALUES(1,'Initial','Proposal','',2);
INSERT INTO deck_version_slides(version_id,source_slide_id,position,title,page_type,required_text,content,local_style,asset_id)
  VALUES(1,1,1,'Cover','cover','Title','','',1);
INSERT INTO exports(deck_id,format,status) VALUES(1,'pdf','queued');
INSERT INTO export_items VALUES(2,1,1);
"""
    import os
    check(subprocess.run([str(BIN / "mysql.exe"), "--no-defaults", "--host=127.0.0.1",
                          f"--port={PORT}", "-uroot", db.name], input=seed.encode(),
                         env=dict(os.environ, MYSQL_PWD=db.password), capture_output=True))
    query = (ROOT / "database/core-model.sql").read_text(encoding="utf8")
    result = check(mysql(db.password, f"USE {db.name};\n" + query))
    counts = dict(line.split() for line in result.splitlines() if line.strip())
    expected = {f"E{i}": str(n) for i,n in enumerate([4,1,1,1,2,2],1)}
    expected.update({f"R{i}": str(n) for i,n in enumerate([2,1,1,1,1,2,1,1,1],1)})
    assert counts == expected, counts
    print("All 6 entity and 9 relationship counts passed.")


if __name__ == "__main__":
    with test_directory("core-", ROOT / "target") as folder:
        smoke(folder)
