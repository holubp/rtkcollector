# USB presence and read-only receiver firmware

Approved by the operator on 2026-12-26. See UI-DEVICE-001 and UI-FIRMWARE-001.

An idle Home badge reflects USB presence for the selected setup. DEV DISCN
means no matching receiver; READY is not proof of a position or working baud.
Starting and recording take precedence over USB presence. Presence updates on
attachment, removal and resume without opening a device.

Developer tools > Firmware shows the receiver and host speed. Get firmware
version is an explicit, offline, idle-only bounded USB transaction with the
same exclusion as console maintenance. Display the result beneath the button.
No initialisation, device reconfiguration, session, continuous logging or
automatic query. Unknown and generic receivers receive no proprietary probes.

For a verified UM980 response only, Check firmware archive reads the public
UM980 directory over HTTPS. Compare standard builds in the same version
series only. Link to the third-party listing and refer to UPrecise; do not
offer firmware installation. The app sends no identifiers or version to
GitHub. The listing cannot establish compatibility or vendor approval.

Protocol references: [Unicore N4 7.3.1](https://en.unicore.com/uploads/file/Unicore%20Reference%20Commands%20Manual%20For%20N4%20High%20Precision%20Products_V2_EN_R1.6.pdf#page=151),
[u-blox MON-VER](https://content.u-blox.com/sites/default/files/documents/u-blox-F9-HPG-1.51_InterfaceDescription_UBXDOC-963802114-13124.pdf),
[UM980 listing](https://github.com/AlksSAV/gnss-firmware/tree/main/Firmware/Unicore/um980).
