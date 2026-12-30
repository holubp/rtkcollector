"""Check the foreground-service declaration without requiring Android native tools."""

from pathlib import Path
import unittest
import xml.etree.ElementTree as ET


class AlarmManifestTest(unittest.TestCase):
    def test_tts_is_a_service_visibility_query_only(self):
        manifest = Path(__file__).resolve().parents[1] / "app/src/main/AndroidManifest.xml"
        root = ET.parse(manifest).getroot()
        name = "{http://schemas.android.com/apk/res/android}name"
        self.assertEqual(["android.intent.action.TTS_SERVICE"],
                         [a.get(name) for a in root.findall("queries/intent/action")])
        self.assertEqual({
            "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE",
            "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
            "android.permission.INTERNET",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.CHANGE_NETWORK_STATE",
            "android.permission.ACCESS_NETWORK_STATE",
            "android.permission.POST_NOTIFICATIONS",
            "android.permission.WAKE_LOCK",
        }, {p.get(name) for p in root if p.tag.startswith("uses-permission")})

    def test_external_gnss_provider_is_selectable_without_enabling_debugging(self):
        src = Path(__file__).resolve().parents[1] / "app/src"
        name = "{http://schemas.android.com/apk/res/android}name"
        ignore = "{http://schemas.android.com/tools}ignore"
        permission = "android.permission.ACCESS_MOCK_LOCATION"
        for variant in ("debug", "release"):
            manifest = ET.parse(src / variant / "AndroidManifest.xml").getroot()
            self.assertEqual(["uses-permission"], [node.tag for node in manifest])
            self.assertEqual(permission, manifest[0].get(name))
            if variant == "release":
                self.assertEqual({name: permission, ignore: "MockLocation"}, manifest[0].attrib)
        main = ET.parse(src / "main/AndroidManifest.xml").getroot()
        self.assertNotIn(permission, [p.get(name) for p in main.findall("uses-permission")])
        self.assertNotIn("{http://schemas.android.com/apk/res/android}debuggable",
                         main.find("application").attrib)

    def test_connected_device_eligibility_survives_usb_permission_revocation(self):
        """The owner-approved normal qualifier must not rely on an attached USB device."""
        manifest = Path(__file__).resolve().parents[1] / "app/src/main/AndroidManifest.xml"
        root = ET.parse(manifest).getroot()
        name = "{http://schemas.android.com/apk/res/android}name"
        node = "{http://schemas.android.com/tools}node"
        permissions = {element.get(name) for element in root.findall("uses-permission") if element.get(node) != "remove"}
        self.assertIn("android.permission.CHANGE_NETWORK_STATE", permissions)
        self.assertIn("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK", permissions)
        self.assertNotIn("android.permission.FOREGROUND_SERVICE_DATA_SYNC", permissions)
        self.assertNotIn("android.permission.ACCESS_NETWORK_STATE", permissions)
        self.assertTrue(any(element.get(name) == "android.permission.ACCESS_NETWORK_STATE"
                            and element.get(node) == "remove" for element in root.findall("uses-permission")))
        service = next(element for element in root.findall("application/service")
                       if element.get(name) == ".recording.RecordingForegroundService")
        types = service.get("{http://schemas.android.com/apk/res/android}foregroundServiceType").split("|")
        self.assertEqual({"connectedDevice", "mediaPlayback"}, set(types))


if __name__ == "__main__":
    unittest.main()
