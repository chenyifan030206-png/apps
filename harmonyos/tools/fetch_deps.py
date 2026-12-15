"""Restore only the five pinned production dependencies used by this HarmonyOS port."""
import concurrent.futures, pathlib, re, subprocess
root=pathlib.Path(__file__).resolve().parents[2]
manifest=(root/'scripts/fetch-deps.ps1').read_text(encoding='utf-8-sig')
pins=re.findall(r"Name = '([^']+)'; Url = '(https://github.com/[A-Za-z0-9._/-]+)'; Commit = '([a-f0-9]{40})'",manifest)
selected={'LibRaw','libjpeg-turbo','libtiff','libpng','Little-CMS'}
jobs=[p for p in pins if p[0] in selected]
if len(jobs)!=len(selected) or {p[0] for p in jobs}!=selected: raise SystemExit('Unknown source lock')
def checkout(item):
    name,url,sha=item
    path=root/'external'/name
    def git(*args):
        return subprocess.check_output(['git','-C',str(path),*args],text=True).strip()
    if not path.exists():
        path.mkdir(parents=True)
        git('init','-q')
        git('fetch','--depth=1',url,sha)
        git('checkout','--detach','FETCH_HEAD')
    if git('rev-parse','HEAD')!=sha or git('status','--porcelain','--untracked-files=normal'):
        raise RuntimeError('Wrong revision or modified source: '+name)
    print(name,sha)
with concurrent.futures.ThreadPoolExecutor(3) as pool:
    list(pool.map(checkout,jobs))
