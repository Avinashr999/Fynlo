from pathlib import Path
from xml.etree import ElementTree as ET
checks=Path("checks")
def read(f):
    return (checks/f).read_text()
root=ET.fromstring(read("manifest.xml"))
a='{http://schemas.android.com/apk/res/android}'
package='app.fynlo.preview.light6round'
app=root.find("application")
assert root.get('package') == package
assert root.get(a+'sharedUserId') is None
assert app.get(a+'allowBackup') == 'false'
assert not any(app.get(a+key) == 'true' for key in ['debuggable','testOnly'])
permissions={n.get(a+'name') for n in root if n.tag.startswith('uses-permission')}
for suffix in ('INTERNET','READ_CONTACTS','READ_EXTERNAL_STORAGE','WRITE_EXTERNAL_STORAGE','MANAGE_EXTERNAL_STORAGE','POST_NOTIFICATIONS'):
    assert 'android.permission.'+suffix not in permissions, suffix
providers=[n.get(a+'authorities') for n in app.findall('provider')]
assert package+'.provider' in providers
assert all(p.startswith(package+'.') for group in providers for p in group.split(';')), providers
assert "application-label:'Fynlo Preview 6.2'" in read("badging.txt")
assert any('Verified using v2 scheme' in l and l.endswith('true') for l in read('signature.txt').splitlines())
print('Separate application, no shared UID, no backup, offline, signed.',providers)
