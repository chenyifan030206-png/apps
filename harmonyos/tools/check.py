"""Offline checks only. Never signs, logs in, submits to AppGallery or contacts a network."""
from pathlib import Path
from zipfile import ZipFile
import hashlib, io, json, sys
from PIL import Image
root = Path(__file__).resolve().parents[1]
app = root/'AppScope'
entry = root/'entry/src/main'
def load(path):
    return json.loads(path.read_text(encoding='utf-8'))
def require(ok, message):
    if not ok:
        raise SystemExit('BLOCKED: '+message)
    print('OK',message)
def images(front,back):
    with Image.open(front) as icon, Image.open(back) as base:
        require(icon.size == base.size == (1024,1024),'two full-size icon layers')
        require(icon.convert('RGBA').getchannel('A').getextrema()==(0,255),'foreground transparency')
        require(base.convert('RGBA').getchannel('A').getextrema()==(255,255),'opaque background incl. corners')
profile=load(app/'app.json5')['app']
mod=load(entry/'module.json5')['module']
label=load(app/'resources/base/element/string.json')['string'][0]
require(label=={'name':'app_name','value':'清影'} and profile['label']==mod['abilities'][0]['label']=='$string:app_name','display name and entry label')
require(profile['bundleName']=='studio.qingying.raw' and profile['versionCode']==100 and profile['versionName']=='0.1.0','candidate identity; AGC must match independently')
require(mod['deviceTypes']==['phone'] and not mod.get('requestPermissions'),'phone, no blanket or network permissions')
require(profile['icon']==mod['abilities'][0]['icon']=='$media:qingying_layered','layered icon referenced by application and launcher')
media=app/'resources/base/media'
layers=load(media/'qingying_layered.json')['layered-image']
require(layers=={'foreground':'$media:aperture','background':'$media:night'},'layer descriptor')
images(media/'aperture.png',media/'night.png')
with Image.open(root/'docs/display-icon-216.png') as thumb:
    require(thumb.size==(216,216) and thumb.mode=='RGB','separate display image')
require((entry/'ets/pages/Index.ets').is_file() and load(entry/'resources/base/profile/main_pages.json')['src']==['pages/Index'],'entry page')
require('libqingying.so' in load(root/'entry/oh-package.json5')['dependencies'],'native module dependency')
if len(sys.argv)==1:
    print('SOURCE_ONLY; not an installed application, signed artifact, UX report, or invitation')
    sys.exit(0)
package=Path(sys.argv[1])
require(package.suffix=='.app' and package.is_file(),'Release .app input')
print('SHA256',hashlib.sha256(package.read_bytes()).hexdigest())
with ZipFile(package) as bundle:
    haps=[f for f in bundle.namelist() if f.endswith('.hap')]
    require(len(haps)==1,'one HAP for this phone entry module')
    with ZipFile(io.BytesIO(bundle.read(haps[0]))) as hap:
        manifest=json.loads(hap.read('module.json'))
        actual=manifest['app']
        require(all(profile[k]==actual.get(k) for k in ['bundleName','versionCode','versionName']),'compiled package identity')
        require(actual.get('debug') is False,'release debug flag is explicitly false')
        require(not manifest['module'].get('requestPermissions'),'compiled manifest permission list')
        require('phone' in manifest['module']['deviceTypes'],'compiled phone target')
        require(any(n.endswith('arm64-v8a/libqingying.so') for n in hap.namelist()),'ARM64 engine present')
        def resource(name):
            hits=[f for f in hap.namelist() if f.endswith('/'+name)]
            require(len(hits)==1,'unambiguous packaged '+name+' (if obfuscated, inspect manually)')
            return hap.read(hits[0])
        require(json.loads(resource('qingying_layered.json'))['layered-image']==layers,'packaged icon metadata')
        images(io.BytesIO(resource('aperture.png')),io.BytesIO(resource('night.png')))
print('CONTENT_CHECK_ONLY; signature, signing profile, AGC match and cloud UX verdict still required')
