# TireSense Android v2.1 - automatic BLE scanning and compact dashboard

Changes: Bluetooth symbol replaces BLE text in the top navigation; dashboard controls are replaced by one dropdown navigation menu; a spinning progress indicator appears during scanning; scanning begins automatically on launch after Nearby Devices permission; the dashboard has no manual scan button and no View BLE Data button. BLE Data remains accessible from the dropdown menu for troubleshooting. AUMOVIO logo, silver car, gray theme, app icon, 4 MAC settings, filling assistant, and manufacturer 0x004B connectionless receiver remain.

The app scans only while running; no background service. The spinner indicates scan activity, not a percentage or successful sensor reception. A phone with Bluetooth disabled must have Bluetooth enabled before scanning starts. The decoder uses a 9-byte 0x41 manufacturer payload and CRC8 0x07/init 0xFF; pressure is interpreted big-endian, per the provided byte-order table. Real sensor validation remains necessary.

Build: upload contents to GitHub root; Actions > Build TireSense APK > Run workflow; download artifact. APK build has not been executed here.

## Launcher icon update
The launcher icon has been replaced by the exact user-provided blue tire-pressure warning symbol on a dark navy background. All other UI and BLE functions remain unchanged.
