#!/system/bin/sh
# Bounded boot-only recovery for the factory Broadcom driver.
# Keep saved networks, SELinux and the Android Wi-Fi preference unchanged.
PATH=/system/bin:/system/xbin
export PATH
LOCK=/dev/.a1-wifi-boot.lock
mkdir "$LOCK" 2>/dev/null || exit 0
trap 'rmdir "$LOCK" 2>/dev/null' EXIT
pairing() { busybox grep -q 'name="pending" value="true"' /data/data/com.dingdong.wake/shared_prefs/wifi-setup.xml 2>/dev/null; }
say() { echo "A1_WIFI_BOOT: $*"; log -t A1WifiBoot "$*"; }
# Old BusyBox has no timeout applet. Bound each potentially blocking operation.
bounded() {
    # Isolate job accounting from Android mksh command substitutions.
    /system/bin/busybox sh -c '
        PATH=/system/bin:/system/xbin; export PATH
        limit=$1; shift
        "$@" &
        job=$!
        ( sleep "$limit"; kill -TERM "$job" 2>/dev/null ) &
        guard=$!
        wait "$job"
        result=$?
        kill "$guard" 2>/dev/null
        wait "$guard" 2>/dev/null
        exit "$result"
    ' a1-timeout "$@"
}

has_address() {
    ip -4 addr show dev wlan0 | busybox grep -q 'inet '
}
has_route() {
    ip route | busybox grep -q '^default .* dev wlan0'
}
ready() {
    ip link show dev wlan0 | busybox grep -q 'state UP' && has_address && has_route
}
associated() {
    bounded 4 /system/bin/wpa_cli -p /data/misc/wifi/sockets -i wlan0 status 2>/dev/null | busybox grep -q '^wpa_state=COMPLETED'
}
say 'started; waiting for framework'
n=0
while [ "$(getprop sys.boot_completed)" != 1 ] && [ "$n" -lt 45 ]; do
    sleep 2
    n=$((n + 1))
done
if [ "$(getprop sys.boot_completed)" != 1 ]; then
    say 'framework timeout; no changes made'
    exit 1
fi
if [ "$(bounded 4 /system/bin/sh /system/bin/settings get global wifi_on 2>/dev/null)" = 0 ]; then
    say 'Wi-Fi disabled by user; leaving disabled'
    exit 0
fi
# Factory framework performs two failed supplicant startup rounds. Do not
# declare success during its pending driver-unload window (observed at ~45s).
say 'allowing factory Wi-Fi startup to settle'
sleep 55
stable() {
    checks=0
    while [ "$checks" -lt 8 ]; do
        ready && associated || return 1
        sleep 3
        checks=$((checks + 1))
    done
    return 0
}
attempt=1
while [ "$attempt" -le 3 ]; do
    if pairing; then say 'local provisioning active; skipping boot recovery'; exit 0; fi
    if ready && stable; then
        say 'ready: interface, association, IPv4 and route stable for 24s'
        ip -4 addr show dev wlan0
        exit 0
    fi
    if pairing; then say 'local provisioning active; skipping boot recovery'; exit 0; fi
    say "recovery attempt $attempt/3"
    # Running as root loads the existing firmware when framework startup fails.
    bounded 15 ifconfig wlan0 up || say 'interface bring-up failed'
    if [ "$(getprop init.svc.wpa_supplicant)" != running ]; then
        setprop ctl.start wpa_supplicant
    fi
    n=0
    while ! associated && [ "$n" -lt 10 ]; do
        sleep 2
        n=$((n + 1))
    done
    if associated; then
        if ! ready; then
            say 'associated; requesting DHCP through netcfg'
            bounded 30 netcfg wlan0 dhcp || say 'DHCP request failed or timed out'
        fi
    else
        say 'association not ready; keeping saved configuration'
    fi
    attempt=$((attempt + 1))
    sleep 3
done
if ready && stable; then
    say 'ready after recovery: interface, association, IPv4 and route stable for 24s'
    ip -4 addr show dev wlan0
    exit 0
fi
say 'recovery exhausted; inspect driver and access point; audio left running'
exit 1
