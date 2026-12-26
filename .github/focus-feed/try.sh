#!/usr/bin/env bash
# Tries the Focus Feed's app side on an emulator: playing on out of sight, the phone's controls, the floating window,
# the server's sound as the fallback, saved files.
set -u
PKG=$1
TRY=dev.hermeskotlin.android.TRY
bad=0
say() { echo; echo "$1"; }
check() { if [ "$2" = yes ]; then echo "PASS  $1"; else echo "FAIL  $1"; bad=$((bad + 1)); fi; }
get() { curl -s "http://localhost:8000/$1"; }
order() { curl -s -G "http://localhost:8000/order" --data-urlencode "$1" >/dev/null; sleep 2; }
heard() { get heard; }
has() { grep -q "$1" <<<"$2" && echo yes || echo no; }
is() { [ "$1" = "$2" ] && echo yes || echo no; }
pinned() { adb shell dumpsys activity activities | grep -q 'mode=pinned' && echo yes || echo no; }
# The phone's own view of what plays.
session() { adb shell dumpsys media_session | grep -A14 "FocusFeed $PKG" | tr -d '\r'; }
state() { session | grep -m1 -o 'state=PlaybackState {state=[A-Z]*' | grep -o '[A-Z]*$'; }
title() { session | grep -m1 -o 'description=[^,]*' | cut -d= -f2; }
# Whether the page's video really runs: its own clock, twice.
runs() { local a b; a=$(get 'now?t'); sleep 4; b=$(get 'now?t'); python3 -c "print('yes' if 2.5 < $b - $a < 8 else 'no')" 2>/dev/null || echo no; }
tried() { adb shell am broadcast -a $TRY -p "$PKG" "$@" >/dev/null; sleep 2; }
button() { adb shell am broadcast -a dev.hermeskotlin.focusfeed.BUTTON -p "$PKG" --es what "$1" >/dev/null; sleep 2; }
key() { adb shell cmd media_session dispatch "$1" >/dev/null; sleep 2; }
front() { adb shell am start -n "$PKG/dev.hermeskotlin.android.FocusFeedTryActivity" >/dev/null 2>&1; sleep 4; }
home() { adb shell input keyevent HOME; sleep 3; }
lock() { adb shell input keyevent SLEEP; sleep 3; }
look() { adb shell input keyevent WAKEUP; sleep 3; }
unlock() { look; adb shell wm dismiss-keyguard; sleep 1; adb shell input text 1234; adb shell input keyevent ENTER; sleep 4; }
locked() { adb shell dumpsys window | grep -q 'isKeyguardShowing=true\|mShowingLockscreen=true\|mDreamingLockscreen=true' && echo yes || echo no; }
# Reads the screen; it can only be read while nothing on it moves, so not with the card's bar running.
screen() { adb shell rm -f /sdcard/w.xml; adb shell uiautomator dump --windows /sdcard/w.xml >/dev/null 2>&1 || adb shell uiautomator dump /sdcard/w.xml >/dev/null 2>&1; adb shell cat /sdcard/w.xml; }
# The middle of the first thing on the screen with this name.
spot() { grep -o "<node[^>]*content-desc=\"$1\( track\)\?\"[^>]*" <<<"$2" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]*' | tr '\n' ' ' | awk 'NF>=4 {print int(($1+$3)/2), int(($2+$4)/2)}'; }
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

adb root >/dev/null; sleep 3; adb wait-for-device
adb shell settings put system screen_off_timeout 600000
adb shell locksettings set-pin 1234
adb shell am start -n "$PKG/dev.hermeskotlin.android.FocusFeedTryActivity" --es url http://10.0.2.2:8000/ ; sleep 15
echo "at the start: $(heard)"; check "the video plays" "$(runs)"
check "the controls are there while the app is in front" "$(is "$(state)" PLAYING)"

say "Left without the floating window"
order '{"set": {"float": false}}'; home; heard
check "no floating window" "$(is "$(pinned)" no)"; check "the app is not in front" "$(is "$(shown)" no)"
check "the page isn't told it is hidden" "$(is "$(get 'now?hidden')" False)"; check "the video plays on" "$(runs)"
sleep 60; check "still a minute later" "$(runs)"; check "the controls say so" "$(is "$(state)" PLAYING)"
key pause; check "pause" "$(is "$(get 'now?state')" 2)"; check "the controls say so too" "$(is "$(state)" PAUSED)"
key play; check "play, with the app out of sight" "$(runs)"
key next; sleep 2; check "next" "$(is "$(get 'now?id')$(title)" "cccccccccccVideo C")"; check "and it plays" "$(runs)"
key previous; key previous; sleep 2; check "previous, twice" "$(is "$(get 'now?id')$(title)" "aaaaaaaaaaaVideo A")"; check "and it plays" "$(runs)"
tried --el seek 100000; T=$(get 'now?t'); check "the bar: to 100 s (now $T)" "$(python3 -c "print('yes' if 100 <= $T < 108 else 'no')")"
key pause; adb shell cmd statusbar expand-notifications; sleep 3; S=$(screen); for n in Previous Play Next; do check "the card in the shade has $n" "$([ -n "$(spot $n "$S")" ] && echo yes || echo no)"; done
check "and a bar" "$(has 'class="android.widget.SeekBar"' "$S")"; check "and the title" "$(has 'text="Video A"' "$S")"
X=$(spot Play "$S"); adb shell input tap $X; sleep 2; check "its Play" "$(runs)"; adb shell cmd statusbar collapse; sleep 1

say "Then locked, with a PIN"
lock; check "it plays on" "$(runs)"; sleep 45; check "still after 45 seconds" "$(runs)"
key pause; look; check "the phone is locked" "$(locked)"; S=$(screen); X=$(spot Play "$S"); echo "Play at $X"; check "the card is on the lock screen" "$([ -n "$X" ] && echo yes || echo no)"
if [ -n "$X" ]; then
  adb shell input tap $X; sleep 2; check "its Play works without unlocking" "$(runs)"; adb shell input tap $X; sleep 3; check "its Pause too" "$(is "$(get 'now?state')" 2)"
  Y=$(spot Next "$S"); adb shell input tap $Y; sleep 3; check "its Next too" "$(is "$(get 'now?id')" bbbbbbbbbbb)"; check "and it is still locked" "$(locked)"
fi
unlock; check "unlocked" "$(is "$(locked)" no)"; heard

say "Paused in the app, left, and started from the controls"
front; order '{"what": "pause"}'; home; sleep 2; check "the page sleeps then" "$(is "$(get 'now?hidden')" True)"; check "the controls stay, paused" "$(is "$(state)" PAUSED)"
key play; check "play" "$(runs)"; key pause; front; order '{"what": "pause"}'; lock; key play; check "play, with the phone locked" "$(runs)"; unlock

say "Locked from the app itself, five times"
front; order '{"what": "play"}'; order '{"set": {"float": true}}'
for n in 1 2 3 4 5; do lock; check "lock $n" "$(runs)"; unlock; done
check "no floating window came of it" "$(is "$(pinned)" no)"; check "and it plays in the app" "$(runs)"

say "Locked in full screen"
full() { [ "$(get 'now?full')" = True ] || { adb shell input tap 500 1200; sleep 4; }; }
full; check "it fills the screen" "$(is "$(get 'now?full')" True)"; heard >/dev/null
for n in 1 2 3; do lock; check "lock $n: the sound goes on" "$(runs)"; unlock; check "and in the app again" "$(runs)"; done
H=$(heard); echo "$H"; check "without a second start" "$([ "$(has '"what": "play"' "$H")" = no ] && echo yes || echo no)"; check "and still fills the screen" "$(is "$(get 'now?full')" True)"
order '{"what": "pause"}'; lock; key play; check "paused in full screen, locked, Play from the controls" "$(runs)"; unlock; check "and in the app again" "$(runs)"
full; order '{"set": {"float": false}}'; home; check "left from full screen" "$(runs)"; front; check "and back" "$(runs)"; order '{"set": {"float": true}}'
[ "$(get 'now?full')" = True ] && { adb shell input keyevent BACK; sleep 3; }

say "Home button: floating window"
front; heard >/dev/null; home
H=$(heard)
# A slow emulator can deliver the message a little after the window shows: wait for it, up to 10 seconds.
for n in 1 2 3 4 5; do [ "$(has '"float", "on": true' "$H")" = yes ] && break; sleep 2; H="$H $(heard)"; done
echo "$H"; check "leaving the app opens the floating window" "$(pinned)"; check "the page is told" "$(has '"float", "on": true' "$H")"; check "it plays" "$(runs)"
sleep 20; check "the window stays by itself" "$(pinned)"; check "and plays" "$(runs)"
button toggle; check "its Pause button" "$(is "$(get 'now?state')" 2)"
button toggle; check "its Play button" "$(runs)"
A=$(get 'now?id'); button next; check "its Next button" "$([ "$A" != "$(get 'now?id')" ] && echo yes || echo no)"
key previous; check "previous from the controls" "$(is "$A" "$(get 'now?id')")"
key pause; check "pause from the controls" "$(is "$(get 'now?state')" 2)"; key play; check "play from the controls" "$(runs)"
tried --el seek 50000; T=$(get 'now?t'); check "the bar: to 50 s (now $T)" "$(python3 -c "print('yes' if 50 <= $T < 58 else 'no')")"
lock; check "locked while floating: it plays on" "$(runs)"; unlock; check "the window is back" "$(pinned)"; check "and plays" "$(runs)"
button sound; sleep 3; check "Sound only: the window has gone" "$(is "$(pinned)" no)"; check "the sound goes on" "$(runs)"

say "The floating window's own buttons"
front; order '{"op": "float"}'; sleep 2; check "the page's own button floats it" "$(pinned)"; B=$(place); echo "at $B"; set -- $B
if [ $# -lt 4 ]; then check "the floating window's place was found" no
else
  cx=$((($1 + $3) / 2)) cy=$((($2 + $4) / 2))
  adb shell input tap $cx $cy; sleep 1; adb shell input tap $cx $cy; sleep 4
  check "its full screen button opens the app" "$([ "$(pinned)" = no ] && shown)"; check "and the video plays on" "$(runs)"
  order '{"op": "float"}'; sleep 3; set -- $(place); echo "at $*"
  adb shell input tap $((($1 + $3) / 2)) $((($2 + $4) / 2)); sleep 1; X=$(spot Close "$(screen)"); echo "cross at $X"
  if [ -z "$X" ]; then check "the cross was found" no
  else
    # Its menu goes by itself; then the first tap only brings it back.
    for i in 1 2; do [ "$(pinned)" = yes ] && { adb shell input tap $X; sleep 1; }; done; sleep 4
    check "closed by its cross, the app stays away" "$([ "$(pinned)" = no ] && is "$(shown)" no)"; check "and paused" "$(is "$(get 'now?state')" 2)"; check "the controls have gone" "$(is "$(state)" "")"
  fi
fi

say "When the page can't play on, the server's sound does"
front; order '{"what": "play"}'; order '{"set": {"float": false}}'; get asked >/dev/null; heard >/dev/null; adb shell input keyevent HOME; order '{"what": "stuck", "on": true}'; sleep 8
H=$(heard); echo "$H"; check "the sound comes from the server" "$(has '"ev": "sound", "on": true' "$H")"; check "the controls say it plays" "$(is "$(state)" PLAYING)"
order '{"what": "stuck", "on": false}'; heard >/dev/null; front; H=$(heard); echo "$H"; check "back in the app: back to the video" "$(has '"ev": "sound", "on": false.*"playing": true' "$H")"; check "which plays" "$(runs)"
get 'refuse?on' >/dev/null; get asked >/dev/null; adb shell input keyevent HOME; order '{"what": "stuck", "on": true}'; sleep 12
N=$(get asked); check "refused: asked once, not again and again ($N)" "$(is "$N" 1)"; echo "$(session)"; check "the card says why" "$(has 'YouTube refuses' "$(session)")"; check "and is paused" "$(is "$(state)" PAUSED)"
order '{"what": "stuck", "on": false}'; heard >/dev/null; key play; check "its Play goes back to the video" "$(runs)"; front; H=$(heard); echo "$H"; check "the reason is said in the app" "$(has sorry "$H")"; get 'refuse?off' >/dev/null

say "Closed in the page"
order '{"op": "none"}'; sleep 1; order '{"what": "pause"}'; adb shell dumpsys activity services "$PKG" | grep -c 'FocusSoundService'
heard >/dev/null

say "A saved file"
order '{"op": "save", "key": "k", "path": "/api/save/aaaaaaaaaaa/m4a/file", "name": "Test sound.m4a", "mime": "audio/mp4"}'; sleep 8
heard; adb shell ls -la '"/sdcard/Download/Focus Feed/"'; check "in Downloads" "$(adb shell ls '"/sdcard/Download/Focus Feed/"' | grep -q 'Test sound.m4a' && echo yes || echo no)"

say "Log"; adb logcat -d | grep -E 'FocusSound|FocusPlayer|FATAL EXCEPTION|has died' | grep -v 'ActivityManager.*Allowed' | cut -c1-220 | tail -70
echo "failed: $bad"
[ "$bad" = 0 ]
