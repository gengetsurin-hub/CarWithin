#!/usr/bin/env bash
# 现场测试：车旁插上 USB 后运行 ./garage-test.sh
# 结束后把同目录 garage-log.txt 发回。
set -u
ADB="${ADB:-adb}"
if ! command -v "$ADB" >/dev/null 2>&1; then
  ADB="/c/Android/sdk/platform-tools/adb.exe"
fi
echo "使用 adb: $ADB"
"$ADB" devices
cat <<'TEXT'

=== 准备 ===
1) 车通电，仪表进入投屏/互联页（显示"加载中..."那个页面）
2) 手机解锁并亮屏，USB 连着电脑

按回车开始；手机若弹出"加入 KY_ADV_..."请点允许；
若停在 CarWith 设置页，请点"无线 CarLife / CarLife 连接"。
TEXT
read -r _

"$ADB" logcat -c
"$ADB" shell am start -n com.example.carwithin.kove/com.example.carwithin.MainActivity \
  --ez debug_start true --es model KOVE_625X --es source xiaomi
echo
echo "日志记录中，Ctrl+C 结束后把 garage-log.txt 发回。"
exec "$ADB" logcat -v time -s CarWithin CarLifeLink CarWithinPreview > "$(dirname "$0")/garage-log.txt"
