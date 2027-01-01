#!/usr/bin/env bash
set -euo pipefail
PKG=ru.studynotes.sfu
mkdir -p upgrade-output
trap 'adb logcat -d > upgrade-output/logcat.txt || true' EXIT
adb shell svc wifi disable
adb shell svc data disable
adb install "$LEGACY_APK"
adb shell dumpsys package "$PKG" | grep 'versionName=0.8.81'
adb shell am force-stop "$PKG"
DIR=$(adb shell run-as "$PKG" pwd | tr -d '\r')
export PHOTO="$DIR/files/upgrade-photo.png"
python3 - <<'PY'
import json, os, datetime, base64
now=datetime.datetime.now().replace(microsecond=0)
d=now.date().isoformat()
def lesson(i):
    return dict(id=f"legacy-{i}",date=d,subject="Legacy chemistry",kind="Practice",start="10:00",end="11:00",room="",teacher="",week="UNKNOWN",source="SFU")
schedules={"1":[lesson(1)],"2":[lesson(2)]}
state=dict(currentWeek="UNKNOWN",selectedSubgroup=2,updateChannel="stable",
    schedulesBySubgroup=schedules,originalSchedulesBySubgroup=schedules,lessons=schedules["2"],
    notes=[dict(id="legacy-note",subject="Legacy chemistry",date=(now.date()-datetime.timedelta(days=90)).isoformat(),manualSubgroup=2,createdAt=now.isoformat(),status="FINAL",draftText="legacy draft",finalText="legacy final\nпрост-\nранства\nx +\n   2 = 5\n2x²+5x-\n-3x+7=0",ocrMode="chatgpt_plan",ocrDiagnostics=dict(operationId="legacy-ocr",backendUrl="https://example.test",model="gpt-5.2",visualReview="skipped_after_retry",scienceReview="no_eligible_fragment",sameAsPrevious=False,seconds=48),ocrHistory=[dict(id="legacy-history-id",savedAt=now.isoformat(),kind="previous",text="legacy history",images=[os.environ["PHOTO"]],ocrMode="contextual",warnings=[],uncertain=[],links=[],anchors=[])],images=[os.environ["PHOTO"]],uncertain=[],pageLinks=[],sourceAnchors=[])],
    homeworks=[dict(id="legacy-hw",lessonId="legacy-1",subject="Legacy chemistry",assignedDate=d,dueDate=(now.date()+datetime.timedelta(days=7)).isoformat(),text="legacy homework",createdAt=now.isoformat(),completed=True,important=True)],
    lessonNotes={"legacy-1":"legacy lesson note"},lessonNoteDrafts={"legacy-1":"note draft"},
    homeworkDraftTexts={"legacy-1":"homework draft"},homeworkDraftDueDates={"legacy-1":d},
    localOpenAiInputTokens=123,localOpenAiCachedInputTokens=12,localOpenAiOutputTokens=45,localOpenAiCostUsd=0.125,
    openAiBalanceCorrectionUsd=0.5,openAiOperationUsage={"legacy-op":dict(inputTokens=123,cachedInputTokens=12,outputTokens=45,costUsd=0.125)},
    openAiTopUps=[dict(time=now.isoformat(),amountUsd=2.0)],hobbyRequestEvents=[dict(time=now.isoformat(),seconds=1.5)])
with open("upgrade-output/legacy-fixture.json","w") as f: json.dump(state,f)
stages=[f"primary:{i}" for i in range(1,6)]+["science","audit:1","audit:2"]
checkpoint=dict(schema=1,fingerprint="a"*64,review=True,science=True,totalPages=5,
    id="15ce43cd-8b12-4310-b0b8-6c92861ed704",requests=10,reportedRequests=8,inputTokens=80,outputTokens=40,
    lastError="Полная сверка · стр. 3/5. EOF: соединение прервано · этап: ожидание HTTP-заголовков · 112 с",
    completed={stage:dict(text=stage,input=10,output=5,searched=False,searchCalls=0,sources=[]) for stage in stages})
with open("upgrade-output/legacy-checkpoint.json","w") as f: json.dump(checkpoint,f,ensure_ascii=False)
with open("upgrade-output/photo.png","wb") as f: f.write(base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII="))
PY
adb shell run-as "$PKG" mkdir -p files
adb shell -T run-as "$PKG" sh -c "'cat > files/state.json'" < upgrade-output/legacy-fixture.json
adb shell -T run-as "$PKG" sh -c "'cat > files/upgrade-photo.png'" < upgrade-output/photo.png
adb shell run-as "$PKG" mkdir -p files/notes/legacy-note
adb shell -T run-as "$PKG" sh -c "'cat > files/notes/legacy-note/.plan-ocr-checkpoint.json'" < upgrade-output/legacy-checkpoint.json
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell dumpsys package "$PKG" | grep 'versionName=0.8.82'
adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r -e class ru.studynotes.sfu.UpgradePersistenceTest "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee upgrade-output/instrumentation.txt
grep -F 'OK (1 test)' upgrade-output/instrumentation.txt
adb shell run-as "$PKG" cat files/state.json > upgrade-output/migrated-state.json

adb shell am instrument -w -r -e class ru.studynotes.sfu.ui.EditorLayoutTest "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee upgrade-output/editor-layout.txt
grep -F 'OK (1 test)' upgrade-output/editor-layout.txt

