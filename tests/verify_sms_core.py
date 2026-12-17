"""Guardrails for the SMS-only fork; not a replacement for Android tests."""
from pathlib import Path
import re
import xml.etree.ElementTree as ET

root = Path(__file__).resolve().parents[1]
main = root / "app/src/main"
code = main / "kotlin/cn/ppps/forwarder"
wanted = ("EMAIL", "WEBHOOK", "WEWORK_ROBOT", "WEWORK_AGENT", "SMS", "SOCKET")
read = lambda path: (code / path).read_text()
sender_ui = read("fragment/SendersFragment.kt")
dispatch = read("utils/SendUtils.kt")
assert tuple(re.findall(r"^ +TYPE_(\w+) ->", dispatch, re.M)) == wanted
assert tuple(re.findall(r"TYPE_(\w+)", re.search(r"smsChannelTypes = listOf\((.*?)\)", sender_ui)[1])) == wanted
pages = re.findall(r'senders\.(\w+Fragment)"', sender_ui)
assert pages == ["EmailFragment", "WebhookFragment", "WeworkRobotFragment",
                 "WeworkAgentFragment", "SmsFragment", "SocketFragment"]
types = dict(re.findall(r"^const val TYPE_(\w+) = (\d+)$", read("utils/Constants.kt"), re.M))
assert [int(types[t]) for t in wanted] == [1, 3, 4, 5, 8, 15]
assert 'if (msgInfo.type != "sms")' in read("workers/SendWorker.kt")
assert "SmsCommandUtils" not in read("receiver/SmsReceiver.kt")
android = "{http://schemas.android.com/apk/res/android}"
manifest = ET.parse(main / "AndroidManifest.xml")
app = manifest.getroot().find("application")
receivers = {x.attrib[android + "name"] for x in app.findall("receiver")}
services = {x.attrib[android + "name"] for x in app.findall("service")}
assert receivers == {".receiver.BootCompletedReceiver", ".receiver.SmsReceiver"}
assert services == {".service.ForegroundService"}
for name in ("READ_CALL_LOG", "READ_CONTACTS", "ACCESS_FINE_LOCATION", "MANAGE_EXTERNAL_STORAGE"):
    assert not any(x.attrib[android + "name"].endswith("." + name) for x in manifest.getroot().findall("uses-permission"))
assert "getPhoneArea(" not in read("utils/PhoneUtils.kt")
assert 'R.string.tag_phone_area), "", encoderName' in read("entity/MsgInfo.kt")
assert 'R.string.insert_tag_phone_area' not in read("App.kt")
assert 'INSERT INTO "Frpc" VALUES' not in read("database/AppDatabase.kt").split(".addMigrations(")[0]
assert 'Frpc::class' in read("database/AppDatabase.kt") and 'Task::class' in read("database/AppDatabase.kt")
# Diagnostic traces must not be written or replayed; status and retry still exist.
assert not (code / "utils/interceptor/LoggingInterceptor.kt").exists()
assert "FileWriter" not in read("utils/Log.kt")
assert "SUMMARY_ONLY" in read("workers/UpdateLogsWorker.kt")
assert ".updateStatus(" in read("workers/UpdateLogsWorker.kt")
assert ".updateResponse(" not in read("workers/UpdateLogsWorker.kt")
assert "fun retrySendMsg(" in read("utils/SendUtils.kt")
for file in ("database/entity/Rule.kt", "utils/RuleLine.kt", "utils/RuleLineUtils.kt"):
    assert "Log.i(" not in read(file)
    assert "logg(" not in read(file)
assert "fun rematchSendMsg(" in read("utils/SendUtils.kt")
for sender in ("Email", "Sms", "Socket", "Webhook", "WeworkAgent", "WeworkRobot"):
    source = read(f"utils/sender/{sender}Utils.kt")
    assert "LoggingInterceptor" not in source
    assert "e.displayMessage)" not in source
    assert not re.search(r"updateLogs\(logId,\s*\w+,\s*(response|message|result.second)\)", source)
for xml in (main / "res").rglob("*.xml"):
    ET.parse(xml)
print("SMS Core: UI/dispatch parity, channel IDs, entry points, permissions and XML passed")
