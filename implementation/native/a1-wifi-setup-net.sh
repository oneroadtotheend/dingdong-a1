#!/system/bin/sh
# Local provisioning network only. No upstream routing or cloud dependency.
PATH=/system/bin:/system/xbin
export PATH
LOCK=/dev/.a1-wifi-setup-net.lock
mkdir "$LOCK" 2>/dev/null || exit 0
echo $$ >"$LOCK/pid"
owned=0
cleanup() {
    if [ "$owned" = 1 ]; then
        ndc tether interface remove wlan0 >/dev/null 2>&1
        ndc tether stop >/dev/null 2>&1
        ip addr del 192.168.43.1/24 dev wlan0 >/dev/null 2>&1
        owned=0
    fi
}
trap 'cleanup; rm -f "$LOCK/pid"; rmdir "$LOCK" 2>/dev/null' EXIT
trap 'exit 0' TERM INT
prefs=/data/data/com.dingdong.wake/shared_prefs/wifi-setup.xml
while true; do
    if busybox grep -q 'name="pending" value="true"' "$prefs" 2>/dev/null &&
       busybox pidof hostapd >/dev/null 2>&1; then
        if [ "$owned" = 0 ]; then
            # Android's factory Wi-Fi service starts hostapd without tether DHCP.
            if ndc interface setcfg wlan0 192.168.43.1 24 up | busybox grep -q '^200 '; then
                ndc tether interface add wlan0 >/dev/null 2>&1
                if ndc tether start 192.168.43.2 192.168.43.254 | busybox grep -q '^200 '; then
                    owned=1
                    echo 'A1_WIFI_SETUP: local DHCP ready on 192.168.43.1/24'
                fi
            fi
        fi
    else
        cleanup
    fi
    sleep 1
done
