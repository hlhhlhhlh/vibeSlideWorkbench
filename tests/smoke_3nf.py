"""Exercise identifier collisions, session bytes, tag ordering and first registration."""
import json
import secrets
from mysql_fixture import ACCOUNT, check, mysql
from upgrade_3nf import convert, install


def smoke():
    password = json.loads(ACCOUNT.read_text())["root"]
    schema = "sb_test_" + secrets.token_hex(10)
    when = "2026-01-01 00:00:00"
    source = {
        "cloud_users": [dict(id=1,email="one@example.org",state="approved",created_at=when)],
        "workbench_identities": [dict(id=1,name="one@example.org",kind="archived"),
                                 dict(id=2,name="one@example.org",kind="cloud"),
                                 dict(id=3,name="new@example.org",kind="cloud")],
        "cloud_sessions": [dict(token_hash=b"\0\xff", user_id=1,expires_at=123456)],
        "assets": [dict(id=1,sha256="a",storage_key="b",mime_type="image/png",width=1,height=1,byte_size=5)],
        "images": [dict(id=1,user_id=1,name="Public",tags_json='["蓝色","A"]',format="png",
                        storage_id="public",width=1,height=1,byte_size=5,thumbnail_bytes=4,
                        created_at=when+".012",state="pending")],
        "library_items": [dict(id=1,asset_id=1,name="Local",created_at=when)],
        "library_item_tags": [dict(library_item_id=1,tag="A",position=1)],
        "decks": [dict(id=1,title="Deck",owner_id=2,created_at=when,style="",invite_token_hash="x",
                       invite_permission="viewer",invite_expires_at=0)],
        "exports": [dict(id=1,deck_id=1,format="pdf",status="queued",created_at=when)],
        "deck_versions": [dict(id=1,deck_id=1,name="V",deck_title="D",deck_style="",created_by=1,created_at=when)],
        "project_activity": [dict(id=1,actor_id=2,action="VERSION_SAVED",version_id=1,created_at=when)],
        "audit_log": [dict(id=1,actor_id=1,event_type="upload",target_id=1,happened_at=when)]
    }
    data = convert(source)
    def query(sql):
        return check(mysql(password, f"USE {schema}; " + sql))
    try:
        install(schema,data,password)
        assert query("SELECT owner_id FROM decks") == "1"
        assert query("SELECT created_by FROM deck_versions") == "2"
        assert query("SELECT version_id FROM project_activity") == "2"
        assert query("SELECT id FROM library_items") == "2"
        assert query("SELECT GROUP_CONCAT(tag ORDER BY position) FROM material_tags WHERE material_id=1") == "蓝色,A"
        assert query("SELECT COUNT(*) FROM audit_log") == "1"
        register = """INSERT INTO principals(name,state,registered_at,linked)
            VALUES('new@example.org','pending',CURRENT_TIMESTAMP,FALSE) AS incoming
            ON DUPLICATE KEY UPDATE registered_at=COALESCE(principals.registered_at,CURRENT_TIMESTAMP),
            state=IF(0=1,'approved',COALESCE(principals.state,incoming.state))"""
        query(register)
        query(register)
        assert query("SELECT state FROM cloud_users WHERE id=4") == "pending"
        assert query("SELECT COUNT(*) FROM audit_log WHERE event_type='registration'") == "1"
        query("DELETE FROM deck_versions WHERE id=2")
        assert query("SELECT archived_version_name FROM project_activity") == "V"
        query("DELETE FROM project_activity")
        assert query("SELECT COUNT(*) FROM audit_log") == "2"
        query("DELETE FROM images WHERE id=1")
        assert query("SELECT material_id FROM material_tags") == "2"
        print("Unified schema migration and scope isolation passed.")
    finally:
        check(mysql(password, f"DROP DATABASE IF EXISTS {schema}"))


if __name__ == "__main__":
    smoke()
