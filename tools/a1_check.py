#!/usr/bin/env python3
"""叮咚 A1 只读预检。需要 Python 3 和 Android SDK Platform-Tools。
仅查询本机已有授权 ADB 设备。不会安装软件、调试提权、读取账号文件或写入音箱。
"""
import argparse
import re
import subprocess
import sys


def adb(*args):
    result = subprocess.run(["adb", *args], stdout=subprocess.PIPE,
                            stderr=subprocess.PIPE, timeout=12)
    if result.returncode:
        return ""
    return result.stdout.decode("utf-8", "replace").strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("-s", "--serial", help="指定已连接设备，不显示在报告里")
    args = parser.parse_args()
    devices = [row.split() for row in adb("devices").splitlines()
               if len(row.split()) >= 2 and row.split()[1] == "device"]
    if args.serial:
        devices = [row for row in devices if row[0] == args.serial]
    if len(devices) != 1:
        sys.exit("请确认只有一台已授权设备，或用 -s 指定 adb devices 中的目标。")
    def read(command):
        return adb("-s", devices[0][0], "shell", command)
    print("叮咚 A1 只读预检  |  不提供自动安装判断")
    for title, cmd in (("Android", "getprop ro.build.version.release"),
                       ("处理器架构", "getprop ro.product.cpu.abi")):
        value = read(cmd)
        print(title, value if re.fullmatch(r"[A-Za-z0-9._-]{1,30}",value) else "未知")
    path = read("pm path com.dingdong.wake")
    print("应用路径", "样机同类外置路径" if re.fullmatch(
          r"package:/mnt/asec/com\.dingdong\.wake-\d+/pkg\.apk",path)
          else "其他路径或未安装，请先核实")
    version = re.search(r"versionName=([0-9.]+)", read("dumpsys package com.dingdong.wake"))
    print("应用版本", version[1] if version else "未识别")
    for file in ["/system/bin/a1audioctl","/system/bin/micbridge",
                 "/data/local/tmp/ddplay-lan","/system/bin/a1keys",
                 "/system/etc/a1-wifi-setup-net.sh"]:
        found = read("if [ -f "+file+" ]; then echo present; fi") == "present"
        print("可见" if found else "未找到或无读取权限",file)
    card = read("cat /proc/asound/card1/pcm0p/sub0/status")
    print("样机播放节点", "已关闭" if card == "closed" else "正在使用或无法确认")
    power = read("cat /sys/class/power_supply/ac/online")
    print("外部供电标志", power if power in ("0","1") else "未知")
    print("请核对原装供电、服务版本、私有配置、签名与备份。文件可见不代表兼容。")


if __name__ == "__main__":
    try:
        main()
    except FileNotFoundError:
        sys.exit("未找到 adb，请先安装 Android SDK Platform-Tools 并设置 PATH。")
    except (subprocess.TimeoutExpired, OSError):
        sys.exit("未完成检查，请检查连接及授权后再试。")
