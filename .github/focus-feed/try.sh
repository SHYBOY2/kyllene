#!/usr/bin/env bash
# Tries the Focus Feed's app side on an emulator: floating window, sound in a locked phone, saved files.
set -u
PKG=$1
bad=0
say() { echo "::group::$1"; }
end() { echo "::endgroup::"; }
check() { if [ "$2" = yes ]; then echo "PASS  $1"; else echo "FAIL  $1"; bad=$((bad + 1)); fi; }
order() { curl -s "http://localhost:8000/order?$1" >/dev/null; sleep 2; }
heard() { curl -s http://localhost:8000/heard; }
pinned() { adb shell dumpsys activity activities | grep -q 'mode=pinned\|windowingMode=pinned' && echo yes || echo no; }
session() { adb shell dumpsys media_session | grep -A12 "FocusFeed" | grep -m1 -o 'state=PlaybackState {state=[A-Z0-9()]*, position=[0-9]*'; }
sounds() { session | grep -q 'PLAYING\|state=3' && echo yes || echo no; }
button() { adb shell am broadcast -a dev.hermeskotlin.focusfeed.BUTTON -p "$PKG" --es what "$1" >/dev/null; sleep 2; }
front() { adb shell am start -n "$PKG/dev.hermeskotlin.android.FocusFeedTryActivity" >/dev/null; sleep 4; }
# The place a page was told to go on from when the sound was handed back.
back() { grep '"on": false' <<<"$1" | grep -o '"t": [0-9.]*' | tail -1 | grep -o '[0-9.]*'; }
# Where the floating window is, in whichever way this Android writes it.
place() { adb shell dumpsys activity activities | python3 -c '
import re, sys
l = sys.stdin.read().splitlines()
for i, x in enumerate(l):
    if "pinned" not in x: continue
    for y in l[i:i + 40]:
        for m in re.finditer(r"(?:Rect\((-?\d+), (-?\d+) - (-?\d+), (-?\d+)\)|\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\])", y):
            a = [int(v) for v in m.groups() if v]
            if 100 < a[2] - a[0] < 1000 and a[3] - a[1] > 50: print(*a); sys.exit()'; }
# Whether the app is what the user looks at.
shown() { adb shell dumpsys activity activities | grep -m1 'topResumedActivity\|ResumedActivity' | grep -q FocusFeedTry && echo yes || echo no; }
has() { grep -q "$1" <<<"$2" && echo yes || echo no; }

adb root >/dev/null; sleep 3; adb wait-for-device
adb shell settings put global window_animation_scale 1
adb shell settings put system screen_off_timeout 600000
adb shell am start -n "$PKG/dev.hermeskotlin.android.FocusFeedTryActivity" --es url http://10.0.2.2:8000/ ; sleep 15
echo "at the start: $(heard)"

say "Home button: floating window"
adb shell input keyevent HOME; sleep 4
H=$(heard); echo "$H"; check "leaving the app opens the floating window" "$(pinned)"; check "the page is told" "$(has '"float", "on": true' "$H")"
button toggle; check "its Pause button" "$(has pause "$(heard)")"
button toggle; check "its Play button" "$(has play "$(heard)")"
button next; check "its Next button" "$(has next "$(heard)")"
adb shell dumpsys activity activities | grep -i 'pictureInPictureArgs\|PictureInPictureParams' | head -3
end

say "Locked while floating"
adb shell input keyevent SLEEP; sleep 6
A=$(session); sleep 6; B=$(session); echo "$A / $B"; check "the sound goes on" "$(sounds)"; echo "$(heard)"
adb shell input keyevent WAKEUP; sleep 1; adb shell wm dismiss-keyguard; sleep 4
H=$(heard); echo "$H"; T1=$(back "$H"); check "unlocked: back to the video" "$(has '"on": false' "$H")"; check "the sound has ended" "$([ "$(sounds)" = no ] && echo yes || echo no)"
end

say "Opened again, then locked"
front; echo "$(heard)"; check "no floating window any more" "$([ "$(pinned)" = no ] && echo yes || echo no)"
adb shell input keyevent SLEEP; sleep 5; echo "$(session)"; check "the sound goes on" "$(sounds)"
sleep 40; echo "$(session)"; check "still after 45 seconds" "$(sounds)"
adb shell dumpsys activity services "$PKG" | grep -i 'FocusSoundService\|isForeground' | head -4
adb shell input keyevent WAKEUP; sleep 1; adb shell wm dismiss-keyguard; sleep 4
H=$(heard); echo "$H"; T2=$(back "$H"); check "unlocked: the video goes on from where the sound was ($T1 s, 45 s later $T2 s)" "$(python3 -c "print('yes' if 40 < float('${T2:-0}') - float('${T1:-999}') < 90 else 'no')")"
end

say "Sound only"
adb shell input keyevent HOME; sleep 4; check "floating" "$(pinned)"
button sound; sleep 3; echo "$(session)"; check "the sound alone" "$(sounds)"; check "the window has gone" "$([ "$(pinned)" = no ] && echo yes || echo no)"
adb shell cmd media_session dispatch next; sleep 4; adb shell dumpsys media_session | grep -A14 FocusFeed | grep -i 'description\|metadata'; check "next on the lock screen's controls" "$(has bbbbbbbbbbb "$(heard)")"
adb shell cmd media_session dispatch pause; sleep 2; check "pause there" "$([ "$(sounds)" = no ] && echo yes || echo no)"
adb shell cmd media_session dispatch play; sleep 2; check "play there" "$(sounds)"
front; check "it stays when the app opens" "$(sounds)"; heard
order '%7B%22op%22%3A%22video%22%7D'; H=$(heard); echo "$H"; check "Show the video" "$(has '"on": false' "$H")"; check "the sound has ended" "$([ "$(sounds)" = no ] && echo yes || echo no)"
end

say "The floating window's cross"
order '%7B%22op%22%3A%22play%22%7D'; order '%7B%22op%22%3A%22float%22%7D'; sleep 2; check "the page's own button floats it" "$(pinned)"; heard
B=$(place); echo "at $B"; set -- $B
if [ $# -lt 4 ]; then check "the floating window's place was found" no; adb shell dumpsys activity activities | grep -A12 pinned | head -40
else
  cx=$((($1 + $3) / 2)) cy=$((($2 + $4) / 2)); heard >/dev/null
  # The menu's middle button makes it large again.
  adb shell input tap $cx $cy; sleep 1; adb shell input tap $cx $cy; sleep 4
  H=$(heard); echo "$H"; check "its full screen button opens the app" "$([ "$(pinned)" = no ] && shown)"; check "and the video plays on" "$([ "$(has pause "$H")" = no ] && echo yes || echo no)"
  order '%7B%22op%22%3A%22play%22%7D'; order '%7B%22op%22%3A%22float%22%7D'; sleep 3; set -- $(place); echo "at $*"
  adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2)); sleep 1
  adb shell uiautomator dump --windows /sdcard/w.xml >/dev/null 2>&1 || adb shell uiautomator dump /sdcard/w.xml >/dev/null 2>&1
  X=$(adb shell cat /sdcard/w.xml | grep -o '<node[^>]*content-desc="Close"[^>]*' | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]*' | tr '\n' ' '); echo "cross at $X"; set -- $X; heard >/dev/null
  if [ $# -lt 4 ]; then check "the cross was found" no
  else
    # Its menu goes by itself; then the first tap only brings it back.
    for i in 1 2; do [ "$(pinned)" = yes ] && { adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2)); sleep 1; }; done; sleep 4
    H=$(heard); echo "$H"; check "closed by its cross, the app stays away" "$([ "$(pinned)" = no ] && [ "$(shown)" = no ] && echo yes || echo no)"; check "and paused" "$(has pause "$H")"; check "no sound goes on" "$([ "$(sounds)" = no ] && echo yes || echo no)"
  fi
fi
end

say "A saved file"
front; heard >/dev/null
order '%7B%22op%22%3A%22save%22%2C%22key%22%3A%22k%22%2C%22path%22%3A%22%2Fapi%2Fsave%2Faaaaaaaaaaa%2Fm4a%2Ffile%22%2C%22name%22%3A%22Test%20sound.m4a%22%2C%22mime%22%3A%22audio%2Fmp4%22%7D'; sleep 8
heard; adb shell ls -la '"/sdcard/Download/Focus Feed/"'; check "in Downloads" "$(adb shell ls '"/sdcard/Download/Focus Feed/"' | grep -q 'Test sound.m4a' && echo yes || echo no)"
end

say "Log"; adb logcat -d | grep -i 'FocusSound\|FocusPlayer\|FATAL\|AndroidRuntime' | tail -40; end
echo "failed: $bad"
[ "$bad" = 0 ]
