"""Guardrails for the SMS-only fork; not a replacement for Android tests."""
from argparse import ArgumentParser
from pathlib import Path
from subprocess import check_output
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
tools = "{http://schemas.android.com/tools}"
core_permissions = {
    "ACCESS_NETWORK_STATE", "ACCESS_WIFI_STATE", "INTERNET", "RECEIVE_BOOT_COMPLETED",
    "RECEIVE_SMS", "RECEIVE_MMS", "RECEIVE_WAP_PUSH", "READ_SMS", "SEND_SMS",
    "READ_PHONE_STATE", "READ_PHONE_NUMBERS", "FOREGROUND_SERVICE",
    "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", "POST_NOTIFICATIONS", "VIBRATE",
}

def system_permissions(names):
    return {"android.permission." + name for name in names}

declared = {node.attrib[android + "name"] for node in manifest.getroot().findall("uses-permission")
            if node.get(tools + "node") != "remove"}
assert declared == system_permissions(core_permissions), declared

parser = ArgumentParser(description=__doc__)
parser.add_argument("--apk", type=Path, nargs="+", help="Audit permissions after manifest merging")
parser.add_argument("--aapt", default="aapt", help="Android SDK build-tools aapt executable")
args = parser.parse_args()
if args.apk:
    # XAOP storage permissions remain for the existing Download certificate importer.
    # Cactus and WorkManager permissions are preserved for their background features.
    packaged_system = core_permissions | {
        "GET_TASKS", "WAKE_LOCK", "READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE",
    }
    for apk in args.apk:
        dump = check_output([args.aapt, "dump", "permissions", str(apk)], text=True)
        package = re.search(r"^package:\s*(\S+)$", dump, re.M).group(1)
        actual = set(re.findall(r"^uses-permission:\s+name='([^']+)'", dump, re.M))
        expected = system_permissions(packaged_system) | {package + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"}
        assert actual == expected, f"{apk}: unexpected={sorted(actual - expected)}, missing={sorted(expected - actual)}"
        print(f"APK permission audit passed: {apk.name} ({len(actual)} permissions)")
assert "getPhoneArea(" not in read("utils/PhoneUtils.kt")
assert 'R.string.tag_phone_area), "", encoderName' in read("entity/MsgInfo.kt")
assert 'R.string.insert_tag_phone_area' not in read("App.kt")
assert 'INSERT INTO "Frpc" VALUES' not in read("database/AppDatabase.kt").split(".addMigrations(")[0]
assert 'Frpc::class' in read("database/AppDatabase.kt") and 'Task::class' in read("database/AppDatabase.kt")
# Diagnostic traces must not be written or replayed; status and retry still exist.
assert not (code / "utils/interceptor/LoggingInterceptor.kt").exists()
assert "FileWriter" not in read("utils/Log.kt")
assert "SUMMARY_ONLY" in read("workers/UpdateLogsWorker.kt")
assert ".finishLegacy(" in read("workers/UpdateLogsWorker.kt")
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
# Webhook delivery uses a durable keyed outbox; other transports retain their request formats.
webhook_worker = read("workers/WebhookDeliveryWorker.kt")
assert "ExistingWorkPolicy.KEEP" in webhook_worker
assert "Worker.SEND_MSG_INFO" not in webhook_worker and "Worker.RULE" not in webhook_worker
assert webhook_worker.count("runAttemptCount > 0") == 1 and "adoptLegacy(" in webhook_worker
assert "outbox.beginWebhook(job)" in webhook_worker and "outbox.finish(" in webhook_worker
assert "isGlobalQuiet()" in webhook_worker and "isRuleQuiet(" in webhook_worker
assert "enqueueUniquePeriodicWork" in webhook_worker
assert "withTransaction" in read("forwarding/WebhookOutbox.kt")
assert "finishWebhook(" in read("forwarding/WebhookOutbox.kt")
assert "addNetworkInterceptor(exchange)" in read("utils/sender/WebhookUtils.kt")
assert "first.compareAndSet(false, true)" in read("forwarding/WebhookExchange.kt")
assert not (code / "utils/interceptor/NoContentInterceptor.kt").exists()
assert ".retryCount(0)" in read("utils/sender/WebhookUtils.kt")
for xml in (main / "res").rglob("*.xml"):
    ET.parse(xml)
print("SMS Core: UI/dispatch parity, channel IDs, entry points, permissions and XML passed")
