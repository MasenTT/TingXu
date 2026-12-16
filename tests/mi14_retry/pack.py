from pathlib import Path
from hashlib import sha256
b=Path('build')
old=(b/'小米14-一键验收.command').read_text()
s=old[:old.index("echo '1/3")].replace('小米14-真机结果.txt','小米14-复测结果.txt').replace('TingXu-DeviceCheck.apk','TingXu-DeviceCheck-v2.apk').replace('8ecc0c9e37d91112a6f8c8a9fd4029c77411c22912d8620e5a438519c60defce',sha256((b/'TingXu-DeviceCheck-v2.apk').read_bytes()).hexdigest()).replace('小米 14 真机验收','小米 14 诊断与复测')
diag=Path('tests/mi14_retry/diagnose.sh').read_text()
s+=diag[diag.index('diag(){'):diag.index('diag 2>&1')].replace('head -65','head -35')
s+='''echo '1/3 记录上一次运行的退出原因。'
diag || true
echo '2/3 更新测试组件，保留原应用和数据。'
phone shell pm path cn.tingxu.lab | grep -q 'package:' || fail '未找到听叙主应用'
phone install --no-incremental -r -t "$testapk" || fail '测试组件安装失败'
echo '3/3 开始四项测试。请保持解锁，等待结果。'
result="$(mktemp "$here/.txretry.XXXXXX")"
trap 'rm -f "$result"' EXIT
phone shell am instrument -w -r cn.tingxu.lab.devicecheck/.RealDevice | tee "$result" || { diag || true; fail '设备中断'; }
if ! grep -Fq 'TX SUMMARY 4/4' "$result" || ! grep -Eq 'INSTRUMENTATION_CODE: -1[[:space:]]*$' "$result";then
  diag || true
  fail '复测未通过，已记录诊断信息'
fi
'''
s+=old[old.index('for n in mandarin.wav'):]
s=s.replace('[ ! -f "$here/TingXu-Lab-0.2.1-arm64.apk" ]','[ ! -f "$here/TingXu-DeviceCheck-v2.apk" ]')
f=b/'小米14-诊断并复测.command'
f.write_text(s)
f.chmod(0o700)
test=Path('tests/xiaomi/check-launcher.sh').read_text().replace('build/*command','build/小米14-诊断并复测.command').replace('if [ "$2" = am ];then','if [ "$2" = pm ];then echo "package:/test";exit;fi\nif [ "$2" = am ];then')
Path('tests/mi14_retry/simulate.sh').write_text(test)
