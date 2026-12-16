from pathlib import Path
import sys,subprocess,hashlib,zipfile
root=Path.home()/'Library/Android/sdk'
bt=root/'build-tools/36.0.0'
ndk=root/'ndk/28.2.13676358/toolchains/llvm/prebuilt/darwin-x86_64/bin'
apk=Path('build/TingXu-Lab-0.5.6-arm64.apk')
def cmd(*args):
    return subprocess.check_output(args,text=True)
assert 'Verifies' in cmd(bt/'apksigner','verify','--verbose',apk)
cmd(bt/'zipalign','-c','-P','16','4',apk)
perms=cmd(bt/'aapt2','dump','permissions',apk)
assert perms.count("uses-permission")==6 and all("android.permission."+x in perms for x in ("RECEIVE_BOOT_COMPLETED","FOREGROUND_SERVICE","FOREGROUND_SERVICE_DATA_SYNC","POST_NOTIFICATIONS","WAKE_LOCK","READ_CONTACTS")),perms
abi=cmd(bt/'aapt2','dump','badging',apk)
assert "versionCode='506'" in abi and "versionName='0.5.6-lab'" in abi
assert 'cn.tingxu.lab.MainActivity'  in abi and 'arm64-v8a' in abi
with zipfile.ZipFile(apk) as z:
    for f in Path('models').iterdir():
        if f.name.startswith('.'):continue
        h=hashlib.sha256()
        with z.open('assets/models/'+f.name) as rd:
            for b in iter(lambda:rd.read(1048576),b''):h.update(b)
        assert h.digest()==hashlib.sha256(f.read_bytes()).digest()
    dex=z.read('classes.dex')
    for n in ['Native','MainActivity','Decode','Listening']:
        assert ('Lcn/tingxu/lab/'+n+';').encode() in dex
    assert not any(n.endswith(('.wav','.pcm','.input','.mp3','.keystore','.m4a','.json')) for n in z.namelist())
    for name in ['tingxu','c++_shared','onnxruntime','sherpa-onnx-c-api']:
        lib='lib/arm64-v8a/lib'+name+'.so'
        f=Path('build/android')/lib
        assert z.read(lib)==f.read_bytes()
        elf=cmd(ndk/'llvm-readelf','-l',f)
        assert all(int(x.split()[-1],16)>=16384 for x in elf.splitlines() if 'LOAD' in x)
        if name=='tingxu':
            syms=cmd(ndk/'llvm-readelf','-Ws',f)
            assert all('Java_cn_tingxu_lab_Native_'+x in syms for x in ['analyze','convert'])
print('APK signature, alignment, permissions, DEX, 5 assets, JNI, 4 ARM64 libs OK')
