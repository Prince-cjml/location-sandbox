#!/system/bin/sh

# RoboSandbox Magisk module installer
MODDIR=${0%/*}

# Ensure Zygisk is enabled
if [ -f /data/adb/magisk/util_functions.sh ]; then
    . /data/adb/magisk/util_functions.sh
fi

# Create the socket directory (for IPC)
mkdir -p /dev/socket
chmod 755 /dev/socket

# Set permissions on the module directory
set_perm_recursive $MODDIR 0 0 0755 0755

ui_print "✓ RoboSandbox installed"
ui_print "  Control app: com.robosandbox"
ui_print "  IPC socket: /dev/socket/robosandbox"
