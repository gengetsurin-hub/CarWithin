@echo off
chcp 65001 >nul
setlocal
set ADB=adb
where adb >nul 2>nul || set ADB=C:\Android\sdk\platform-tools\adb.exe
if not exist "%ADB%" set ADB=%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe
echo 使用 adb: %ADB%
"%ADB%" devices
echo.
echo === 准备 ===
echo 1) 车通电，仪表进入投屏/互联页（显示"加载中..."那个页面）
echo 2) 手机解锁并亮屏，USB 连着电脑
echo 3) 记下仪表 IP（通常是 192.168.4.1）
echo.
pause

"%ADB%" logcat -c
echo.
echo === 启动 ===
echo 手机若弹出"加入 KY_ADV_..."请点允许；
echo 若停在 CarWith 设置页，请点"无线 CarLife / CarLife 连接"。
echo.
"%ADB%" shell am start -n com.example.carwithin.kove/com.example.carwithin.MainActivity --ez debug_start true --es model KOVE_625X --es source xiaomi
echo.
echo 日志记录中。测试完成后按 Ctrl+C 结束。
echo 把本目录下 garage-log.txt 发回来即可。
"%ADB%" logcat -v time -s CarWithin CarLifeLink CarWithinPreview > "%~dp0garage-log.txt"
