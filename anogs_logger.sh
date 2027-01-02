#!/system/bin/sh
# ============================================================
# ANOGS Kernel-Level Logger for com.pubg.imobile
# Run via LADB / ADB shell on ROOTED device
# Usage: sh /sdcard/anogs_logger.sh
# Output: /storage/emulated/0/anogs_log/
# ============================================================

PKG="com.pubg.imobile"
HOST_PKG=""  # Auto-detect below
LOG_DIR="/storage/emulated/0/anogs_log"
TIMESTAMP=$(date +%Y%m%d_%H%M%S)
MAIN_LOG="$LOG_DIR/anogs_main_${TIMESTAMP}.log"
STRACE_LOG="$LOG_DIR/strace_${TIMESTAMP}.log"
LOGCAT_LOG="$LOG_DIR/logcat_${TIMESTAMP}.log"
PATH_LOG="$LOG_DIR/paths_read_${TIMESTAMP}.log"
CRASH_LOG="$LOG_DIR/crash_${TIMESTAMP}.log"

mkdir -p "$LOG_DIR"

echo "========================================" | tee "$MAIN_LOG"
echo " ANOGS Logger - $PKG" | tee -a "$MAIN_LOG"
echo " Started: $(date)" | tee -a "$MAIN_LOG"
echo "========================================" | tee -a "$MAIN_LOG"

# ---- Auto-detect host bbox package ----
detect_host_pkg() {
    for candidate in $(pm list packages 2>/dev/null | cut -d: -f2); do
        if [ -d "/data/data/$candidate/files/data/app/$PKG" ] || \
           [ -d "/data/data/$candidate/files/data/user/0/$PKG" ]; then
            HOST_PKG="$candidate"
            break
        fi
    done
    if [ -z "$HOST_PKG" ]; then
        # fallback: check SdCard structure
        for dir in /storage/emulated/0/Android/data/*/blackbox/0/$PKG; do
            if [ -d "$dir" ]; then
                HOST_PKG=$(echo "$dir" | sed "s|/storage/emulated/0/Android/data/||;s|/blackbox/.*||")
                break
            fi
        done
    fi
    echo "[*] Host BBox package: ${HOST_PKG:-NOT FOUND}" | tee -a "$MAIN_LOG"
}

# ---- Log bbox container paths ----
log_container_paths() {
    echo "" | tee -a "$MAIN_LOG"
    echo "=== CONTAINER PATH CHECK ===" | tee -a "$MAIN_LOG"

    # Internal data paths
    echo "--- Internal /data/data paths ---" | tee -a "$MAIN_LOG"
    if [ -n "$HOST_PKG" ]; then
        VBOX_ROOT="/data/data/$HOST_PKG/files"
        echo "VBoxRoot: $VBOX_ROOT" | tee -a "$MAIN_LOG"
        echo "Guest data dir: $VBOX_ROOT/data/user/0/$PKG" | tee -a "$MAIN_LOG"
        if [ -d "$VBOX_ROOT/data/user/0/$PKG" ]; then
            echo "  EXISTS: YES" | tee -a "$MAIN_LOG"
            ls -la "$VBOX_ROOT/data/user/0/$PKG/" 2>/dev/null | head -20 | tee -a "$MAIN_LOG"
        else
            echo "  EXISTS: NO" | tee -a "$MAIN_LOG"
        fi
        echo "Guest app dir: $VBOX_ROOT/data/app/$PKG" | tee -a "$MAIN_LOG"
        if [ -d "$VBOX_ROOT/data/app/$PKG" ]; then
            echo "  EXISTS: YES" | tee -a "$MAIN_LOG"
            ls -la "$VBOX_ROOT/data/app/$PKG/" 2>/dev/null | head -10 | tee -a "$MAIN_LOG"
        else
            echo "  EXISTS: NO" | tee -a "$MAIN_LOG"
        fi
        echo "Guest lib dir: $VBOX_ROOT/data/user/0/$PKG/lib" | tee -a "$MAIN_LOG"
        if [ -d "$VBOX_ROOT/data/user/0/$PKG/lib" ]; then
            echo "  EXISTS: YES" | tee -a "$MAIN_LOG"
            ls -la "$VBOX_ROOT/data/user/0/$PKG/lib/" 2>/dev/null | head -10 | tee -a "$MAIN_LOG"
        else
            echo "  EXISTS: NO" | tee -a "$MAIN_LOG"
        fi
    fi

    # External SdCard paths
    echo "" | tee -a "$MAIN_LOG"
    echo "--- External SdCard paths ---" | tee -a "$MAIN_LOG"
    SDCARD_ROOT="/storage/emulated/0/SdCard"
    echo "SdCard root: $SDCARD_ROOT" | tee -a "$MAIN_LOG"
    if [ -d "$SDCARD_ROOT" ]; then
        echo "  EXISTS: YES" | tee -a "$MAIN_LOG"
    else
        echo "  EXISTS: NO" | tee -a "$MAIN_LOG"
    fi
    echo "SdCard Android/data/$PKG: $SDCARD_ROOT/Android/data/$PKG" | tee -a "$MAIN_LOG"
    if [ -d "$SDCARD_ROOT/Android/data/$PKG" ]; then
        echo "  EXISTS: YES" | tee -a "$MAIN_LOG"
        ls -la "$SDCARD_ROOT/Android/data/$PKG/" 2>/dev/null | head -10 | tee -a "$MAIN_LOG"
    else
        echo "  EXISTS: NO" | tee -a "$MAIN_LOG"
    fi
    echo "SdCard Android/obb/$PKG: $SDCARD_ROOT/Android/obb/$PKG" | tee -a "$MAIN_LOG"
    if [ -d "$SDCARD_ROOT/Android/obb/$PKG" ]; then
        echo "  EXISTS: YES" | tee -a "$MAIN_LOG"
        ls -la "$SDCARD_ROOT/Android/obb/$PKG/" 2>/dev/null | head -10 | tee -a "$MAIN_LOG"
    else
        echo "  EXISTS: NO" | tee -a "$MAIN_LOG"
    fi

    # Blackbox scoped storage paths (CrashFix.txt FIX 6)
    echo "" | tee -a "$MAIN_LOG"
    echo "--- Blackbox scoped storage paths (FIX 6) ---" | tee -a "$MAIN_LOG"
    if [ -n "$HOST_PKG" ]; then
        BB_DATA="/storage/emulated/0/Android/data/$HOST_PKG/blackbox/0/$PKG"
        BB_SDCARD="/sdcard/Android/data/$HOST_PKG/blackbox/0/$PKG"
        echo "blackbox data: $BB_DATA" | tee -a "$MAIN_LOG"
        if [ -d "$BB_DATA" ]; then
            echo "  EXISTS: YES (FIX 6 working!)" | tee -a "$MAIN_LOG"
            ls -la "$BB_DATA/" 2>/dev/null | head -10 | tee -a "$MAIN_LOG"
        else
            echo "  EXISTS: NO (FIX 6 directory not created)" | tee -a "$MAIN_LOG"
        fi
    fi

    # Also check com.tencent.ig paths
    echo "" | tee -a "$MAIN_LOG"
    echo "--- com.tencent.ig paths (for comparison) ---" | tee -a "$MAIN_LOG"
    TENCENT_PKG="com.tencent.ig"
    if [ -n "$HOST_PKG" ]; then
        echo "Internal: /data/data/$HOST_PKG/files/data/user/0/$TENCENT_PKG" | tee -a "$MAIN_LOG"
        [ -d "/data/data/$HOST_PKG/files/data/user/0/$TENCENT_PKG" ] && echo "  EXISTS: YES" | tee -a "$MAIN_LOG" || echo "  EXISTS: NO" | tee -a "$MAIN_LOG"
        echo "SdCard: $SDCARD_ROOT/Android/data/$TENCENT_PKG" | tee -a "$MAIN_LOG"
        [ -d "$SDCARD_ROOT/Android/data/$TENCENT_PKG" ] && echo "  EXISTS: YES" | tee -a "$MAIN_LOG" || echo "  EXISTS: NO" | tee -a "$MAIN_LOG"
        echo "Blackbox: /storage/emulated/0/Android/data/$HOST_PKG/blackbox/0/$TENCENT_PKG" | tee -a "$MAIN_LOG"
        [ -d "/storage/emulated/0/Android/data/$HOST_PKG/blackbox/0/$TENCENT_PKG" ] && echo "  EXISTS: YES" | tee -a "$MAIN_LOG" || echo "  EXISTS: NO" | tee -a "$MAIN_LOG"
    fi
}

# ---- Get PID of running app ----
get_app_pid() {
    # Try host bbox first, then guest
    PID=""
    if [ -n "$HOST_PKG" ]; then
        PID=$(pidof "$HOST_PKG" 2>/dev/null | awk '{print $1}')
    fi
    if [ -z "$PID" ]; then
        PID=$(pidof "$PKG" 2>/dev/null | awk '{print $1}')
    fi
    echo "$PID"
}

# ---- Monitor file access with strace (kernel level) ----
start_strace() {
    echo "" | tee -a "$MAIN_LOG"
    echo "=== STARTING STRACE (kernel-level syscall trace) ===" | tee -a "$MAIN_LOG"

    APP_PID=$(get_app_pid)
    if [ -z "$APP_PID" ]; then
        echo "[!] App not running yet. Waiting for launch..." | tee -a "$MAIN_LOG"
        echo "[!] Start the app in your bbox, then this will auto-attach." | tee -a "$MAIN_LOG"
        while [ -z "$APP_PID" ]; do
            sleep 1
            APP_PID=$(get_app_pid)
        done
    fi

    echo "[*] Attached to PID: $APP_PID" | tee -a "$MAIN_LOG"
    ALL_PIDS=$(ls /proc/$APP_PID/task/ 2>/dev/null | tr '\n' ',' | sed 's/,$//')
    echo "[*] Threads: $ALL_PIDS" | tee -a "$MAIN_LOG"

    # Strace: trace file ops, network, process signals at kernel level
    # -f = follow forks/threads
    # -e trace=openat,open,access,stat,lstat,readlink,connect,kill = key syscalls
    # -e signal=all = capture all signals (SIGABRT = crash)
    strace -f -p "$APP_PID" \
        -e trace=openat,open,access,stat,lstat,readlink,connect,kill,exit_group \
        -e signal=SIGABRT,SIGSEGV,SIGKILL,SIGBUS \
        -t -T \
        -o "$STRACE_LOG" &
    STRACE_PID=$!
    echo "[*] strace PID: $STRACE_PID" | tee -a "$MAIN_LOG"
    echo "$STRACE_PID"
}

# ---- Monitor logcat for ANOGS/crash ----
start_logcat() {
    echo "" | tee -a "$MAIN_LOG"
    echo "=== STARTING LOGCAT MONITOR ===" | tee -a "$MAIN_LOG"

    # Capture: crashes, ANOGS, native hooks, IO redirects, signals
    logcat -c 2>/dev/null  # clear old logs
    logcat -v threadtime \
        -s "AndroidRuntime:E" \
        -s "DEBUG:*" \
        -s "ANOGS:*" \
        -s "anogs:*" \
        -s "libanogs:*" \
        -s "NativeIOHook:*" \
        -s "EliteCore:*" \
        -s "MundoCore:*" \
        -s "VCore:*" \
        -s "BlackBox:*" \
        -s "BBoxCore:*" \
        -s "art:E" \
        -s "linker:E" \
        -s "System.err:W" \
        -s "ActivityManager:I" \
        -s "WindowManager:E" \
        -s "lowmemorykiller:*" \
        -s "Zygote:*" \
        -s "kernel:*" \
        > "$LOGCAT_LOG" &
    LOGCAT_PID=$!
    echo "[*] logcat PID: $LOGCAT_PID" | tee -a "$MAIN_LOG"

    # Also capture ALL logcat with package filter for full picture
    logcat -v threadtime --pid="$(get_app_pid)" > "$LOG_DIR/logcat_full_${TIMESTAMP}.log" 2>/dev/null &
    echo "$LOGCAT_PID"
}

# ---- Real-time path monitor (extract from strace) ----
monitor_paths() {
    echo "" | tee -a "$MAIN_LOG"
    echo "=== PATH MONITOR ===" | tee -a "$MAIN_LOG"

    # Wait for strace to start writing
    sleep 3

    # Tail strace and filter paths in real-time
    tail -f "$STRACE_LOG" 2>/dev/null | while read -r line; do
        # Extract paths from openat/open/access/stat calls
        case "$line" in
            *openat*|*open\(*|*access\(*|*stat\(*|*lstat\(*|*readlink\(*)
                # Log interesting paths
                case "$line" in
                    */dev/virtpipe*|*/dev/socket/qemu*|*goldfish*|*ranchu*)
                        echo "[ANOGS PROBE] $line" | tee -a "$PATH_LOG"
                        echo "[ANOGS PROBE] $line" | tee -a "$MAIN_LOG"
                        ;;
                    *libanogs*|*anogs*)
                        echo "[ANOGS LIB] $line" | tee -a "$PATH_LOG"
                        echo "[ANOGS LIB] $line" | tee -a "$MAIN_LOG"
                        ;;
                    *blackbox*|*SdCard*|*EliteCore*)
                        echo "[BBOX PATH] $line" | tee -a "$PATH_LOG"
                        ;;
                    *com.tencent.ig*|*com.pubg.imobile*)
                        echo "[GAME PATH] $line" | tee -a "$PATH_LOG"
                        ;;
                    *keystore*|*attestation*|*safetynet*)
                        echo "[ATTESTATION] $line" | tee -a "$PATH_LOG"
                        echo "[ATTESTATION] $line" | tee -a "$MAIN_LOG"
                        ;;
                    */proc/self/maps*|*/proc/self/status*|*/proc/self/cmdline*)
                        echo "[PROC CHECK] $line" | tee -a "$PATH_LOG"
                        echo "[PROC CHECK] $line" | tee -a "$MAIN_LOG"
                        ;;
                    *su|*su\ *|*Superuser*|*magisk*|*Magisk*)
                        echo "[ROOT CHECK] $line" | tee -a "$PATH_LOG"
                        echo "[ROOT CHECK] $line" | tee -a "$MAIN_LOG"
                        ;;
                    *xposed*|*Xposed*|*lsposed*|*LSPosed*|*edxposed*)
                        echo "[XPOSED CHECK] $line" | tee -a "$PATH_LOG"
                        echo "[XPOSED CHECK] $line" | tee -a "$MAIN_LOG"
                        ;;
                esac
                ;;
            *SIGABRT*|*SIGSEGV*|*SIGKILL*|*SIGBUS*)
                echo "[CRASH SIGNAL] $line" | tee -a "$CRASH_LOG"
                echo "[CRASH SIGNAL] $line" | tee -a "$MAIN_LOG"
                ;;
            *exit_group*)
                echo "[EXIT] $line" | tee -a "$CRASH_LOG"
                echo "[EXIT] $line" | tee -a "$MAIN_LOG"
                ;;
            *connect*109*)  # AF_UNIX socket
                echo "[SOCKET] $line" | tee -a "$PATH_LOG"
                ;;
        esac
    done &
    MONITOR_PID=$!
    echo "[*] Path monitor PID: $MONITOR_PID" | tee -a "$MAIN_LOG"
    echo "$MONITOR_PID"
}

# ---- Crash watcher ----
watch_crash() {
    echo "" | tee -a "$MAIN_LOG"
    echo "=== CRASH WATCHER ===" | tee -a "$MAIN_LOG"

    ORIG_PID=$(get_app_pid)
    while true; do
        sleep 2
        CURR_PID=$(get_app_pid)
        if [ -z "$CURR_PID" ] && [ -n "$ORIG_PID" ]; then
            echo "" | tee -a "$CRASH_LOG"
            echo "!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!" | tee -a "$CRASH_LOG"
            echo "! APP CRASHED / KILLED at $(date)" | tee -a "$CRASH_LOG"
            echo "!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!" | tee -a "$CRASH_LOG"
            echo "" | tee -a "$CRASH_LOG"

            # Grab tombstone
            echo "=== TOMBSTONE ===" | tee -a "$CRASH_LOG"
            ls -t /data/tombstones/ 2>/dev/null | head -1 | while read -r tomb; do
                echo "Latest tombstone: /data/tombstones/$tomb" | tee -a "$CRASH_LOG"
                head -100 "/data/tombstones/$tomb" 2>/dev/null | tee -a "$CRASH_LOG"
            done

            # Grab dropbox crash
            echo "" | tee -a "$CRASH_LOG"
            echo "=== DROPBOX CRASH REPORT ===" | tee -a "$CRASH_LOG"
            dumpsys dropbox --print 2>/dev/null | grep -A 50 "$PKG\|$HOST_PKG" | head -100 | tee -a "$CRASH_LOG"

            # Last few strace lines before crash
            echo "" | tee -a "$CRASH_LOG"
            echo "=== LAST 50 STRACE LINES BEFORE CRASH ===" | tee -a "$CRASH_LOG"
            tail -50 "$STRACE_LOG" 2>/dev/null | tee -a "$CRASH_LOG"

            # Last logcat
            echo "" | tee -a "$CRASH_LOG"
            echo "=== LAST 100 LOGCAT LINES ===" | tee -a "$CRASH_LOG"
            logcat -d -v threadtime -t 100 2>/dev/null | tee -a "$CRASH_LOG"

            echo "" | tee -a "$MAIN_LOG"
            echo "[!!!] CRASH DETECTED - see $CRASH_LOG" | tee -a "$MAIN_LOG"
            echo "[*] Stopping monitors..." | tee -a "$MAIN_LOG"
            break
        fi
        ORIG_PID="$CURR_PID"
    done &
    CRASH_PID=$!
    echo "[*] Crash watcher PID: $CRASH_PID" | tee -a "$MAIN_LOG"
    echo "$CRASH_PID"
}

# ---- MAIN ----
echo "[*] Detecting host bbox package..." | tee -a "$MAIN_LOG"
detect_host_pkg

echo "[*] Checking container paths..." | tee -a "$MAIN_LOG"
log_container_paths

echo "" | tee -a "$MAIN_LOG"
echo "=== REDIRECT RULES THAT SHOULD BE ACTIVE ===" | tee -a "$MAIN_LOG"
if [ -n "$HOST_PKG" ]; then
    echo "CrashFix FIX 6 redirects:" | tee -a "$MAIN_LOG"
    echo "  /storage/emulated/0/Android/data/$PKG --> /storage/emulated/0/Android/data/$HOST_PKG/blackbox/0/$PKG" | tee -a "$MAIN_LOG"
    echo "  /sdcard/Android/data/$PKG --> /sdcard/Android/data/$HOST_PKG/blackbox/0/$PKG" | tee -a "$MAIN_LOG"
    echo "  /storage/emulated/0/Android/data/com.tencent.ig --> /storage/emulated/0/Android/data/$HOST_PKG/blackbox/0/com.tencent.ig" | tee -a "$MAIN_LOG"
    echo "  /sdcard/Android/data/com.tencent.ig --> /sdcard/Android/data/$HOST_PKG/blackbox/0/com.tencent.ig" | tee -a "$MAIN_LOG"
    echo "" | tee -a "$MAIN_LOG"
    echo "Original sdcard redirect:" | tee -a "$MAIN_LOG"
    echo "  /sdcard --> /storage/emulated/0/SdCard" | tee -a "$MAIN_LOG"
    echo "  /storage/emulated/0 --> /storage/emulated/0/SdCard" | tee -a "$MAIN_LOG"
    echo "" | tee -a "$MAIN_LOG"
    echo "NativeIOHook blocks:" | tee -a "$MAIN_LOG"
    echo "  /dev/virtpipe-sec (ANOGS pipe)" | tee -a "$MAIN_LOG"
    echo "  /dev/socket/qemu.emit (emulator)" | tee -a "$MAIN_LOG"
    echo "  ueventd.goldfish.rc / ueventd.ranchu.rc (emulator)" | tee -a "$MAIN_LOG"
    echo "  /dev/goldfish_pipe (emulator)" | tee -a "$MAIN_LOG"
fi

echo "" | tee -a "$MAIN_LOG"
echo "============================================" | tee -a "$MAIN_LOG"
echo "  Now launch BGMI in your bbox app." | tee -a "$MAIN_LOG"
echo "  Logger will auto-attach when app starts." | tee -a "$MAIN_LOG"
echo "  Press Ctrl+C to stop logging." | tee -a "$MAIN_LOG"
echo "============================================" | tee -a "$MAIN_LOG"

STRACE_PID=$(start_strace)
LOGCAT_PID=$(start_logcat)
MONITOR_PID=$(monitor_paths)
CRASH_PID=$(watch_crash)

# ---- Wait for Ctrl+C ----
cleanup() {
    echo "" | tee -a "$MAIN_LOG"
    echo "[*] Stopping all monitors..." | tee -a "$MAIN_LOG"
    kill $STRACE_PID $LOGCAT_PID $MONITOR_PID $CRASH_PID 2>/dev/null
    wait 2>/dev/null

    echo "" | tee -a "$MAIN_LOG"
    echo "=== SUMMARY ===" | tee -a "$MAIN_LOG"
    echo "Log directory: $LOG_DIR" | tee -a "$MAIN_LOG"
    echo "Main log:      $MAIN_LOG" | tee -a "$MAIN_LOG"
    echo "Strace log:    $STRACE_LOG" | tee -a "$MAIN_LOG"
    echo "Logcat log:    $LOGCAT_LOG" | tee -a "$MAIN_LOG"
    echo "Paths log:     $PATH_LOG" | tee -a "$MAIN_LOG"
    echo "Crash log:     $CRASH_LOG" | tee -a "$MAIN_LOG"
    echo "" | tee -a "$MAIN_LOG"

    if [ -f "$PATH_LOG" ]; then
        echo "=== PATH STATS ===" | tee -a "$MAIN_LOG"
        echo "ANOGS probes detected: $(grep -c 'ANOGS PROBE' "$PATH_LOG" 2>/dev/null || echo 0)" | tee -a "$MAIN_LOG"
        echo "ANOGS lib loads: $(grep -c 'ANOGS LIB' "$PATH_LOG" 2>/dev/null || echo 0)" | tee -a "$MAIN_LOG"
        echo "BBox paths accessed: $(grep -c 'BBOX PATH' "$PATH_LOG" 2>/dev/null || echo 0)" | tee -a "$MAIN_LOG"
        echo "Game paths accessed: $(grep -c 'GAME PATH' "$PATH_LOG" 2>/dev/null || echo 0)" | tee -a "$MAIN_LOG"
        echo "Attestation checks: $(grep -c 'ATTESTATION' "$PATH_LOG" 2>/dev/null || echo 0)" | tee -a "$MAIN_LOG"
        echo "Proc checks: $(grep -c 'PROC CHECK' "$PATH_LOG" 2>/dev/null || echo 0)" | tee -a "$MAIN_LOG"
        echo "Root checks: $(grep -c 'ROOT CHECK' "$PATH_LOG" 2>/dev/null || echo 0)" | tee -a "$MAIN_LOG"
        echo "Xposed checks: $(grep -c 'XPOSED CHECK' "$PATH_LOG" 2>/dev/null || echo 0)" | tee -a "$MAIN_LOG"
    fi

    if [ -f "$CRASH_LOG" ] && [ -s "$CRASH_LOG" ]; then
        echo "" | tee -a "$MAIN_LOG"
        echo "!!! CRASH WAS DETECTED - check $CRASH_LOG !!!" | tee -a "$MAIN_LOG"
    else
        echo "" | tee -a "$MAIN_LOG"
        echo "[OK] No crash detected during monitoring." | tee -a "$MAIN_LOG"
    fi

    echo "" | tee -a "$MAIN_LOG"
    echo "Stopped: $(date)" | tee -a "$MAIN_LOG"
    exit 0
}

trap cleanup INT TERM

# Keep running
while true; do
    sleep 5
    # Check if app is still there
    if [ -z "$(get_app_pid)" ]; then
        sleep 10
        if [ -z "$(get_app_pid)" ]; then
            echo "[!] App seems to have exited. Check crash_log." | tee -a "$MAIN_LOG"
        fi
    fi
done
