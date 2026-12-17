"""Exercise production 21→22 migration and DAO SQL with an in-memory synthetic Room fixture.

Run after :app:assembleDebug. This checks SQLite constraints and transaction recovery,
not Android JobScheduler, WorkManager lifecycle, or a real user's database.
"""
from pathlib import Path
import json
import re
import sqlite3

root = Path(__file__).resolve().parents[1]
src = root / "app/src/main/kotlin/cn/ppps/forwarder"
generated = root / "app/build/generated/source/kapt/debug/cn/ppps/forwarder/database"


def java_sql(path):
    return [json.loads(s) for s in re.findall(r'execSQL\((".*?")\);', path.read_text())]


def query(path, method):
    source = (src / "database" / "dao" / path).read_text()
    preceding = source.split(f"fun {method}(", 1)[0]
    annotation = preceding.rsplit("@Query", 1)[1]
    return "".join(json.loads(s) for s in re.findall(r'("(?:[^"\\]|\\.)*")', annotation))


def transition(db, key, old, new):
    return db.execute(query("WebhookDispatchDao.kt", "transition"), {"key": key, "from": old, "to": new}).rowcount


ddl = java_sql(generated / "AppDatabase_Impl.java")
old_tables = [x for x in ddl if x.startswith(("CREATE TABLE IF NOT EXISTS", "CREATE INDEX IF NOT EXISTS",
                                             "CREATE UNIQUE INDEX IF NOT EXISTS", "CREATE VIEW"))
              and "WebhookDispatch" not in x and "room_master_table" not in x]
app_db = (src / "database" / "AppDatabase.kt").read_text()
migration = app_db.split("val MIGRATION_21_22", 1)[1]
migration_ddl = [re.search(r'"""(.*?)"""', migration, re.S).group(1)]
migration_ddl += [s for s in re.findall(r'execSQL\("(.*?)"\)', migration) if s.startswith("CREATE INDEX")]
db = sqlite3.connect(":memory:")
db.execute("PRAGMA foreign_keys=ON")
for sql in old_tables:
    db.execute(sql)
db.execute("PRAGMA user_version=21")
db.execute("INSERT INTO Sender (id,name,type,status,json_setting,time) VALUES (10,'SYNTHETIC',3,1,'{}',10)")
db.execute('INSERT INTO Msg (id,type,"from",content,time) VALUES (20,\'sms\',\'source\',\'SYNTHETIC\',20)')
db.execute("INSERT INTO Rule (id,type,sender_id,sender_list,time) VALUES (30,'sms',10,'10',30)")
db.execute("INSERT INTO Logs (id,msg_id,rule_id,sender_id,time,forward_status,forward_response) "
           "VALUES (40,20,30,10,40,2,'legacy summary'),(41,20,30,10,41,1,'')")
take_snapshot = lambda: [db.execute("SELECT * FROM " + name).fetchall() for name in ("Sender", "Msg", "Rule", "Logs")]
before = take_snapshot()
db.commit()
with db:
    for sql in migration_ddl:
        db.execute(sql)
    db.execute("PRAGMA user_version=22")
assert take_snapshot() == before
assert not db.execute("PRAGMA foreign_key_check").fetchall()

fresh = sqlite3.connect(":memory:")
for sql in ddl:
    if sql.startswith(("CREATE TABLE IF NOT EXISTS", "CREATE INDEX IF NOT EXISTS")) and "WebhookDispatch" in sql:
        fresh.execute(sql)
for pragma in ("table_info", "foreign_key_list"):
    assert db.execute(f"PRAGMA {pragma}(WebhookDispatch)").fetchall() == fresh.execute(f"PRAGMA {pragma}(WebhookDispatch)").fetchall()
assert {x[1] for x in db.execute("PRAGMA index_list(WebhookDispatch)")} == {
    "sqlite_autoindex_WebhookDispatch_1", "index_WebhookDispatch_log_id", "index_WebhookDispatch_stage",
}

finish = query("LogsDao.kt", "finishWebhook")
legacy = query("LogsDao.kt", "finishLegacy")
update = {"id": 41, "status": 2, "summary": "SYNTHETIC_OK"}
unfinished = query("WebhookDispatchDao.kt", "unfinishedKeys")
active = query("WebhookDispatchDao.kt", "activeForLog")
insert_job = "INSERT INTO WebhookDispatch VALUES (?,?,0,'test-fingerprint',0,1,0)"
with db:
    db.execute(insert_job, ("first", 41))
    assert db.execute(active, {"logId": 41}).fetchone()[0] == 1
    assert transition(db, "first", 0, 1) == 1
    assert transition(db, "first", 0, 1) == 0
    # A concurrent legacy failure cannot overwrite the active attempt.
    assert db.execute(legacy, {"id": 41, "status": 0, "summary": "competing"}).rowcount == 0

try:
    with db:
        assert transition(db, "first", 1, 2) == 1
        assert db.execute(finish, update).rowcount == 1
        raise InterruptedError("synthetic interruption before recording continuation")
except InterruptedError:
    pass
assert db.execute("SELECT stage FROM WebhookDispatch WHERE key='first'").fetchone() == (1,)
assert db.execute("SELECT forward_status FROM Logs WHERE id=41").fetchone() == (1,)

with db:
    assert transition(db, "first", 1, 2) == 1
    assert db.execute(finish, update).rowcount == 1
    db.execute("INSERT INTO Logs (id,msg_id,rule_id,sender_id,time) VALUES (42,20,30,10,42)")
    db.execute(insert_job, ("next", 42))
# Both are visible after the commit; scheduling a wake-up is no longer part of correctness.
assert db.execute("SELECT forward_status FROM Logs WHERE id=41").fetchone() == (2,)
assert db.execute(unfinished).fetchall() == [("next",)]
assert transition(db, "first", 0, 1) == 0
try:
    db.execute(insert_job, ("next", 42))
    raise AssertionError("stable key must not accept duplicate rows")
except sqlite3.IntegrityError:
    pass
# A started-but-unconfirmed attempt becomes terminal without replaying its payload.
with db:
    assert transition(db, "next", 0, 1) == 1
    assert transition(db, "next", 0, 1) == 0
    assert transition(db, "next", 1, 2) == 1
    assert db.execute(finish, {"id": 42, "status": 0, "summary": "UNKNOWN"}).rowcount == 1
assert not db.execute(unfinished).fetchall()
assert db.execute("SELECT forward_response FROM Logs WHERE id=42").fetchone() == ("UNKNOWN",)
db.execute("DELETE FROM Logs WHERE id=42")
assert db.execute(unfinished).fetchall() == []
assert db.execute("SELECT forward_response FROM Logs WHERE id=40").fetchone() == ("legacy summary",)
print("Webhook outbox SQLite: exact migration/Room schema, old data, guarded writes, rollback, recovery, dedup and cascade passed")
