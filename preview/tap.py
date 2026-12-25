import subprocess as sp
from xml.etree import ElementTree as ET
import time,re
from pathlib import Path
out = Path('phone-check')
def adb(*argv):
    return sp.check_output(['adb',*map(str,argv)],timeout=32)
def shot(name):
    (out/(name+'.png')).write_bytes(adb('exec-out','screencap','-p'))
def read(name):
    time.sleep(.7)
    shot(name)
    for i in range(3):
        try:
            adb('shell','uiautomator','dump','/sdcard/window.xml')
            data=adb('exec-out','cat','/sdcard/window.xml')
            (out/(name+'.xml')).write_bytes(data)
            nodes=list(ET.fromstring(data).iter('node'))
            if any(n.get("package")=="android" and "Pixel Launcher isn't responding" in n.get("text","") for n in nodes):
                tap(find(nodes,"Wait"))
                time.sleep(3)
                shot(name)
                continue
            print(name, [n.get('text') or n.get('content-desc') for n in nodes if n.get('text') or n.get('content-desc')][:36],flush=True)
            return nodes
        except Exception:
            time.sleep(1)
    raise RuntimeError(name)
def find(nodes,*labels):
    for label in labels:
        for n in nodes:
            if any(v and label.casefold()==v.strip().casefold() for v in [n.get('text'),n.get('content-desc'),n.get('class')]):
                return n
    return None
def tap(n):
    assert n is not None
    x,y,r,b=map(int,re.findall(r'\d+',n.get('bounds')))
    adb('shell','input','tap',(x+r)//2,(y+b)//2)
def swipe():
    adb('shell','input','swipe',540,1690,540,640,390)
nodes=read('home')
for i in range(3):
    if find(nodes,'Expense') is not None:break
    swipe()
    nodes=read('look'+str(i))
tap(find(nodes,'Expense'))
nodes=read('form')
tap(find(nodes,'android.widget.EditText'))
time.sleep(.8)
adb('shell','input','text','850')
time.sleep(.6)
if 'mInputShown=true' in adb('shell','dumpsys','input_method').decode():
    adb('shell','input','keyevent',4)
nodes=read('amount')
if find(nodes,'Food') is None:
    tap(find(nodes,'Select expense type','Choose category'))
    nodes=read('categories')
    tap(find(nodes,'Food'))
    nodes=read('food')
for i in range(4):
    n=find(nodes,'Save expense')
    if n is not None: break
    swipe()
    nodes=read('scroll'+str(i))
tap(n)
time.sleep(.72)
shot('receipt')
time.sleep(.45)
shot('receipt2')
time.sleep(2)
nodes=read('saved')
assert find(nodes,'Save expense') is None
pkg='app.fynlo.preview.light6paisa'
adb('shell','am','force-stop',pkg)
adb('shell','am','start','-W','-n',pkg+'/app.fynlo.MainActivity')
time.sleep(5)
nodes=read('reopened')
assert any(n.get('package')==pkg for n in nodes)
print("Completed Android launch, expense and reopen flow")
