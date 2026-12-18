#!/system/bin/sh
# Runs ON the emulator as root (good-neighbour.sh pushes it to /data/bt with the jars): puts HciHal.java's HAL in
# place of the image's, pointed at soft-air.py on the host. sh device-setup.sh API PORT
api=$1; port=$2
cd /data/bt || exit 2
setenforce 0
if [ "$api" = 29 ]; then
  # The image has Bluetooth.apk and libbluetooth but no HAL, no manifest entry and no feature flags: declare
  # bluetooth@1.0 and the two features through bind mounts (the system partition stays untouched), then restart
  # hwservicemanager and the framework so they read them.
  sed 's#^\(<manifest[^>]*>\)#\1\n    <hal format="hidl"><name>android.hardware.bluetooth</name><transport>hwbinder</transport><version>1.0</version><interface><name>IBluetoothHci</name><instance>default</instance></interface><fqname>@1.0::IBluetoothHci/default</fqname></hal>#' /vendor/manifest.xml > manifest.xml
  mkdir -p perm && cp /vendor/etc/permissions/* perm/ 2>/dev/null
  echo '<permissions><feature name="android.hardware.bluetooth" /></permissions>' > perm/android.hardware.bluetooth.xml
  echo '<permissions><feature name="android.hardware.bluetooth_le" /></permissions>' > perm/android.hardware.bluetooth_le.xml
  chcon -R u:object_r:vendor_configs_file:s0 perm manifest.xml
  chmod 755 /data/bt perm; chmod 644 perm/* manifest.xml ./*.jar
  grep -q ' /vendor/manifest.xml ' /proc/mounts || mount --bind /data/bt/manifest.xml /vendor/manifest.xml
  grep -q ' /vendor/etc/permissions ' /proc/mounts || mount --bind /data/bt/perm /vendor/etc/permissions
  stop; sleep 2
  setprop sys.boot_completed 0  # so the caller can wait for the framework this start brings up
  setprop ctl.restart hwservicemanager; sleep 4
  start
  version=1.0
else
  # The image's stack is complete; only its HAL (bound to the emulator's own virtual controller) is replaced.
  svc bluetooth disable; sleep 2
  stop vendor.bluetooth-1-1
  chmod 755 /data/bt; chmod 644 ./*.jar
  version=1.1
fi
CLASSPATH=/data/bt/hcihal.jar setsid nohup app_process /system/bin HciHal 10.0.2.2 "$port" $version \
  > /data/bt/hal.log 2>&1 < /dev/null &
sleep 3
cat /data/bt/hal.log
