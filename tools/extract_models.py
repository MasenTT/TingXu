"""Restore the original offline model files and ARM64 libraries from the matching APK."""
from pathlib import Path
import hashlib,zipfile,sys,shutil
root=Path(__file__).resolve().parents[1]
apk=Path(sys.argv[1])
def sha(path):
    h=hashlib.sha256()
    with open(path,'rb') as f:
        for data in iter(lambda:f.read(1024*1024),b''):h.update(data)
    return h.hexdigest()
assert sha(apk)==(root/'APK.sha256').read_text().split()[0],'APK version mismatch'
with zipfile.ZipFile(apk) as z:
    for line in (root/'assets.sha256').read_text().splitlines():
        digest,relative=line.split()
        dst=root/relative
        if dst.exists() and sha(dst)==digest:continue
        if dst.exists():raise ValueError('Will not overwrite modified file '+relative)
        dst.parent.mkdir(parents=True,exist_ok=True)
        source=('assets/models/' if relative.startswith('models/') else 'lib/arm64-v8a/')+dst.name
        tmp=dst.with_suffix('.part')
        with z.open(source) as r,tmp.open('wb') as w:shutil.copyfileobj(r,w)
        if sha(tmp)!=digest:raise ValueError('bad checksum '+relative)
        tmp.rename(dst)
        print('verified',relative)
