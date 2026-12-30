#!/usr/bin/env bash
set -euo pipefail
mapfile -t devices < <(adb devices | awk '$2=="device" {print $1}')
[[ ${#devices[@]} -eq 1 && "${devices[0]}" =~ ^emulator-[0-9]+$ ]]
a=(adb -s "${devices[0]}")
[[ "$("${a[@]}" shell getprop ro.build.version.sdk | tr -d '\r')" == 30 ]]
mkdir -p orion-ci-out
trap '"${a[@]}" logcat -d -t 300 >orion-ci-out/logcat.txt || true' EXIT
"${a[@]}" shell svc wifi disable
"${a[@]}" shell svc data disable
"${a[@]}" shell wm size 240x320
"${a[@]}" shell wm density 160
"${a[@]}" shell cmd uimode night no
"${a[@]}" install -t .ci-inputs/orion-app.apk
"${a[@]}" shell appops set com.shomer.pdfreader MANAGE_EXTERNAL_STORAGE allow
# Original generated, unlinked, three-page text PDF. No user documents or network.
python3 - <<'PY'
from pathlib import Path
objects=[b'<< /Type /Catalog /Pages 2 0 R >>',
 b'<< /Type /Pages /Count 3 /Kids [3 0 R 5 0 R 7 0 R] >>']
for n in range(1,4):
 term = 'SHOMERQA' if n == 3 else 'OTHERPAGE'
 stream=f'BT /F1 14 Tf 12 120 Td (Synthetic page {n}) Tj 0 -24 Td ({term}) Tj ET'.encode()
 objects += [f'<< /Type /Page /Parent 2 0 R /MediaBox [0 0 180 150] /Resources << /Font << /F1 9 0 R >> >> /Contents {4+2*(n-1)} 0 R >>'.encode(),f'<< /Length {len(stream)} >>\nstream\n'.encode()+stream+b'\nendstream']
objects += [b'<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>']
pdf=bytearray(b'%PDF-1.4\n'); offsets=[0]
for i,obj in enumerate(objects,1):
 offsets.append(len(pdf));pdf+=f'{i} 0 obj\n'.encode()+obj+b'\nendobj\n'
xref=len(pdf);pdf+=f'xref\n0 {len(offsets)}\n0000000000 65535 f \n'.encode()
for off in offsets[1:]: pdf+=f'{off:010} 00000 n \n'.encode()
pdf+=f'trailer\n<< /Size {len(offsets)} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n'.encode()
Path('/tmp/shomer-native-qa.pdf').write_bytes(pdf)
PY
"${a[@]}" shell mkdir -p /sdcard/Download
"${a[@]}" push /tmp/shomer-native-qa.pdf /sdcard/Download/shomer-native-qa.pdf
"${a[@]}" shell am start -W -n com.shomer.pdfreader/universe.constellation.orion.viewer.OrionViewerActivity -a android.intent.action.VIEW -d file:///sdcard/Download/shomer-native-qa.pdf -t application/pdf
key() { "${a[@]}" shell input keyevent "$1"; sleep 0.3; }
capture() { "${a[@]}" exec-out screencap -p > "orion-ci-out/$1.png"; }
expect() {
 local file=$1 id=$2 text=$3
 for i in $(seq 1 14); do
   "${a[@]}" shell uiautomator dump /sdcard/qa-window.xml >/dev/null 2>&1 || true
   "${a[@]}" pull /sdcard/qa-window.xml "orion-ci-out/$file.xml" >/dev/null 2>&1 || true
   if python3 - "$id" "$text" "orion-ci-out/$file.xml" <<'PY'
from xml.etree import ElementTree as E
import sys
try: nodes=list(E.parse(sys.argv[3]).iter('node'))
except Exception: sys.exit(1)
id,text=sys.argv[1:3]
for n in nodes:
 if n.get('resource-id','').endswith(':'+id) or n.get('resource-id','').endswith('/'+id):
  if text == '*' or n.get('text')==text: sys.exit(0)
sys.exit(1)
PY
   then echo "PASS $file: $id $text"; return; fi
   sleep 1
 done
 echo "FAIL $file: $id $text"; cat "orion-ci-out/$file.xml"; exit 1
}
geometry() {
 python3 - "$@" <<'PYCODE'
import re,sys
from xml.etree import ElementTree as E
p,kind=sys.argv[1:]
nodes=list(E.parse(p).iter('node'))
def allid(i):return [n for n in nodes if n.get('resource-id','').endswith('/'+i)]
def box(n):return tuple(map(int,re.findall(r'\d+',n.get('bounds'))))
def one(i):
 a=allid(i)
 assert a,(i,p)
 return box(a[0])
def height(i):
 x1,y1,x2,y2=one(i);return y2-y1
def within(i):
 x1,y1,x2,y2=one(i);assert 0<=x1<x2<=240 and 0<=y1<y2<=320,(i,one(i))
if kind=='menu':
 for i in ('shomer_menu_header','shomer_menu_list','dpad_softkey_bar'):within(i)
 assert height('shomer_menu_header')==32,one('shomer_menu_header')
 assert height('dpad_softkey_bar')==32,one('dpad_softkey_bar')
 assert one('shomer_menu_header')[3]<=one('shomer_menu_list')[1]<one('shomer_menu_list')[3]<=one('dpad_softkey_bar')[1]
 assert not any(n.get('resource-id') in ('android:id/button1','android:id/button2','android:id/button3') for n in nodes)
elif kind=='files':
 for i in ('toolbar','sliding_tabs','dpad_softkey_bar'):within(i);assert height(i)==32,(i,one(i))
 tabs=allid('shomer_tab_label')
 if tabs:
  assert [n.get('text') for n in tabs]==['Files','Recent'],[(n.get('text'),box(n)) for n in tabs]
 else:
  rail=one('sliding_tabs'); labels={n.get('text') or n.get('content-desc') for n in nodes if rail[1]<=box(n)[1]<box(n)[3]<=rail[3]}
  assert {'Files','Recent'}<=labels,labels
 assert one('toolbar')[3]<one('sliding_tabs')[1] and one('sliding_tabs')[3]<=one('dpad_softkey_bar')[1]
 assert not any(n.get('class','').endswith('Button') and n.get('text','').upper() in ('DOWNLOADS','DOCUMENTS') for n in nodes)
elif kind=='file-row':
 within('shomer_file_row')
 assert height('shomer_file_row')>=44,one('shomer_file_row')
 assert height('fileImage')==32,one('fileImage')
 assert one('fileName')[3]<=one('fileMeta')[1],(one('fileName'),one('fileMeta'))
elif kind=='footer':
 assert height('dpad_softkey_bar')==32,one('dpad_softkey_bar')
elif kind=='option':
 assert height('option_soft_left')==32 and height('option_soft_right')==32
 a=one('option_soft_left');b=one('option_soft_right');assert b[2]-a[0]>=220 and b[3]>=280,(a,b)
 assert not any(n.get('resource-id','').endswith('/option_dialog_bottom_apply') for n in nodes)
elif kind=='search':
 for i in ('searchPrev','searchNext','searchClose'):assert height(i)==32,(i,one(i))
 assert one('searchText')[3]<=one('searchPrev')[1]
 field=one('searchText');assert field[2]-field[0]>=220,field
elif kind=='settings':
 # Accessibility flattens nonfocusable Preference containers; derive actual row spacing
 # from the combined title+summary centre and the following single-line title centre.
 def label(t):return next(n for n in nodes if n.get('text')==t)
 a=box(label('Application Theme')); sv=next(n for n in nodes if n.get('resource-id')=='android:id/summary' and n.get('bounds') and box(n)[1]==a[3]); b=box(sv)
 c=box(label('Full screen')); delta=(c[1]+c[3]-a[1]-b[3])/2
 assert 44<=delta<=52,(a,b,c,delta)
 assert sum(n.get('text')=='Full screen' for n in nodes)==1
 print('PASS actual Preference title-centre spacing',delta)
else: raise AssertionError(kind)
print('PASS exact released Shomer geometry',kind,p)
PYCODE
}
reference_pixels() {
 local rgb=$1
 "${a[@]}" exec-out screencap | python3 -c 'import sys,struct;a=sys.stdin.buffer.read();w,h,_=struct.unpack_from("<III",a);p=a[-w*h*4:];color=bytes.fromhex(sys.argv[1]);count=sum(p[i:i+3]==color for i in range(0,len(p),4));print("PASS exact Shomer reference pixel",sys.argv[1],count);assert count>100' "$rgb"
}
expect keypad-first-guide dpad_softkey_right Back
geometry orion-ci-out/keypad-first-guide.xml menu
reference_pixels f1f7fd
reference_pixels cfdff0
# Emulator may begin in touch mode with no selected child; verify after actual keypad movement.
key KEYCODE_DPAD_DOWN
capture guide
reference_pixels a9cbf1
key KEYCODE_SOFT_RIGHT
expect opening totalPages /3
expect footer dpad_softkey_center Next
expect footer-files dpad_softkey_right Files
geometry orion-ci-out/footer-files.xml footer
header_pixels() {
 local rgb=$1
 "${a[@]}" exec-out screencap | python3 -c 'import sys,struct;a=sys.stdin.buffer.read();w,h,_=struct.unpack_from("<III",a);p=a[-w*h*4:];color=bytes.fromhex(sys.argv[1]);c=sum(p[i:i+3]==color for i in range(24*w*4,min(55,h)*w*4,4));print("PASS Shomer reader header pixels",sys.argv[1],c);assert c>100' "$rgb"
}
header_pixels cfdff0
capture reader
# Fit width to ensure a short page occupies one view. Then direct OK advances.
key KEYCODE_5
expect page-one page 1
key KEYCODE_DPAD_CENTER
expect page-two page 2
key KEYCODE_4
expect previous page 1
key KEYCODE_DPAD_CENTER
expect page-two-again page 2
scene_hash() {
  "${a[@]}" exec-out screencap | python3 -c 'import sys,struct,hashlib; a=sys.stdin.buffer.read();w,h,_=struct.unpack_from("<III",a);p=a[-w*h*4:];print(hashlib.sha256(b"".join(p[(y*w+12)*4:(y*w+w-12)*4] for y in range(70,min(250,h-35)))).hexdigest())'
}
before=$(scene_hash)
key KEYCODE_VOLUME_UP
key KEYCODE_VOLUME_UP
key KEYCODE_VOLUME_UP
sleep 1
zoomed=$(scene_hash)
[[ "$before" != "$zoomed" ]]
expect zoom-stays-page page 2
key KEYCODE_DPAD_RIGHT
sleep 1
panned=$(scene_hash)
[[ "$zoomed" != "$panned" ]]
expect pan-stays-page page 2
key KEYCODE_5
echo "PASS direct zoom and pan"
expect fit-stays-page page 2
key KEYCODE_2
expect goto-editor page_picker_message 2
geometry orion-ci-out/goto-editor.xml option
capture goto
key KEYCODE_MOVE_END
key KEYCODE_DEL
"${a[@]}" shell input text 3
expect goto-target page_picker_message 3
key KEYCODE_SOFT_RIGHT
expect goto-applied page 3
key KEYCODE_4
expect goto-return page 2
key KEYCODE_SOFT_LEFT
expect menu-footer dpad_softkey_right Back
geometry orion-ci-out/menu-footer.xml menu
capture menu
key KEYCODE_DPAD_DOWN
key KEYCODE_DPAD_DOWN
key KEYCODE_DPAD_CENTER
expect navigation-group shomer_menu_header Navigation
geometry orion-ci-out/navigation-group.xml menu
key KEYCODE_SOFT_RIGHT
expect group-back shomer_menu_header Menu
key KEYCODE_SOFT_RIGHT
expect menu-back page 2
key KEYCODE_3
expect search searchText '*'
expect search-native-footer searchClose Back
geometry orion-ci-out/search-native-footer.xml search
capture search
"${a[@]}" shell input text SHOMERQA
key KEYCODE_DPAD_CENTER
expect search-query searchText SHOMERQA
sleep 3
key KEYCODE_SOFT_RIGHT
expect return-search dpad_softkey_center Next
expect search-found-unique-page page 3
key KEYCODE_8
expect bookmark-editor add_bookmark_text '*'
expect bookmark-soft option_soft_right '*'
geometry orion-ci-out/bookmark-soft.xml option
capture bookmark-editor
"${a[@]}" shell input text QAbookmark
key KEYCODE_SOFT_RIGHT
expect bookmark-saved dpad_softkey_center Next
key KEYCODE_7
expect bookmarks bookmark_entry '*'
capture bookmarks
key KEYCODE_BACK
expect reader-return dpad_softkey_center Next
expect bookmark-page-retained page 3
key KEYCODE_SOFT_RIGHT
expect files-footer dpad_softkey_right Back
geometry orion-ci-out/files-footer.xml files
capture files
key KEYCODE_SOFT_LEFT
expect files-menu shomer_menu_header "*"
key KEYCODE_DPAD_DOWN
key KEYCODE_DPAD_CENTER
expect file-locations shomer_menu_header Locations
key KEYCODE_SOFT_RIGHT
expect locations-back shomer_menu_header "*"
key KEYCODE_SOFT_RIGHT
expect files-menu-return dpad_softkey_right Back
reference_pixels cfdff0
reference_pixels a9cbf1
key KEYCODE_DPAD_RIGHT
expect recent-file-row fileName shomer-native-qa.pdf
expect actual-recent-file-meta fileMeta "PDF  ·  Download"
geometry orion-ci-out/actual-recent-file-meta.xml file-row
capture recent
key KEYCODE_SOFT_RIGHT
expect progress-retained dpad_softkey_center Next
expect files-page-retained page 3
echo "Synthetic PDF native keypad journey passed"

# Themes through their real settings entry, using keypad selection only.
focus_text() {
 local target=$1
 for i in $(seq 1 20); do
   "${a[@]}" shell uiautomator dump /sdcard/qa-window.xml >/dev/null 2>&1 || true
   "${a[@]}" pull /sdcard/qa-window.xml orion-ci-out/theme-focus.xml >/dev/null 2>&1 || true
   if python3 - "$target" <<'PYCODE'
from xml.etree import ElementTree as E
import sys
try:r=E.parse('orion-ci-out/theme-focus.xml').getroot()
except Exception:sys.exit(1)
for n in r.iter('node'):
 if (n.get('focused')=='true' or n.get('selected')=='true') and not n.get('class','').endswith(('ListView','RecyclerView')) and any(c.get('text')==sys.argv[1] for c in n.iter('node')):sys.exit(0)
sys.exit(1)
PYCODE
   then return; fi
   if [[ "$i" -lt 10 ]]; then key KEYCODE_DPAD_DOWN; else key KEYCODE_DPAD_UP; fi
 done
 echo "Cannot focus $target"; cat orion-ci-out/theme-focus.xml; exit 1
}
palette() {
 local rgb=$1
 "${a[@]}" exec-out screencap | python3 -c 'import sys,struct,collections;a=sys.stdin.buffer.read();w,h,_=struct.unpack_from("<III",a);p=a[-w*h*4:];color=bytes.fromhex(sys.argv[1]);count=sum(p[i:i+3]==color for i in range(0,len(p),4));print("palette pixels",sys.argv[1],count);assert count>200' "$rgb"
}
open_appearance() {
 "${a[@]}" shell input keyevent --longpress KEYCODE_SOFT_LEFT
 sleep 1
 focus_text Appearance
 key KEYCODE_DPAD_CENTER
}
choose_theme() {
 local theme=$1
 focus_text "Application Theme"
 key KEYCODE_DPAD_CENTER
 focus_text "$theme"
 key KEYCODE_DPAD_CENTER
 sleep 2
}
open_appearance
choose_theme "Shomer Dark"
palette 0b0e13
expect dark-settings-footer dpad_softkey_right Back
capture settings-dark
geometry orion-ci-out/dark-settings-footer.xml settings
key KEYCODE_SOFT_RIGHT
key KEYCODE_SOFT_RIGHT
expect dark-reader-header page 3
header_pixels 161b22
capture reader-dark
open_appearance
choose_theme "Shomer Light"
palette e2ecf7
expect light-settings-footer dpad_softkey_right Back
capture settings-light
geometry orion-ci-out/light-settings-footer.xml settings
choose_theme "Follow system"
"${a[@]}" shell cmd uimode night yes
sleep 2
palette 0b0e13
"${a[@]}" shell cmd uimode night no
sleep 2
palette e2ecf7
echo "PASS explicit Light/Dark and Follow system"
# Return through both settings levels. The reader must reopen with its original document.
key KEYCODE_SOFT_RIGHT
key KEYCODE_SOFT_RIGHT
expect theme-reader-return totalPages /3
expect theme-reader-footer dpad_softkey_center Next
expect theme-page-retained page 3
echo "PASS reader survives theme changes"

# Exit is a real menu action, not merely dismissing the overlay.
key KEYCODE_SOFT_LEFT
expect exit-menu dpad_softkey_right Back
for i in $(seq 1 32); do "${a[@]}" shell input keyevent KEYCODE_DPAD_DOWN; done
focus_text Exit
key KEYCODE_DPAD_CENTER
sleep 1
"${a[@]}" shell dumpsys activity activities >orion-ci-out/exit-activities.txt
grep -E '(mResumedActivity|topResumedActivity)' orion-ci-out/exit-activities.txt | tee orion-ci-out/exit-resumed.txt
! grep -F 'OrionViewerActivity' orion-ci-out/exit-resumed.txt
echo "PASS Exit finishes the reader"
