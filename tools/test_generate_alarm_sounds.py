import math
import struct
import tempfile
import unittest
import wave
from pathlib import Path

import generate_alarm_sounds as sounds


class AlarmSoundsTest(unittest.TestCase):
    def test_distinct_pitch_and_pulse_counts_with_pause(self):
        with tempfile.TemporaryDirectory() as directory:
            sounds.write_sounds(Path(directory))
            for name, pulses, frequency in (("alarm_single_low", 1, 440), ("alarm_triple_high", 3, 880),
                                            ("alarm_double_low", 2, 440), ("alarm_double_medium", 2, 660)):
                with self.subTest(name=name):
                    bundled = Path(__file__).resolve().parents[1] / "app/src/main/res/raw" / (name + ".wav")
                    generated = Path(directory) / (name + ".wav")
                    with wave.open(str(generated), "rb") as audio:
                        self.assertEqual((audio.getnchannels(), audio.getsampwidth(), audio.getframerate(),
                                          audio.getcomptype()), (1, 2, 22050, "NONE"))
                        samples = struct.unpack("<" + "h" * audio.getnframes(), audio.readframes(audio.getnframes()))
                    tone_size = int(22050 * 0.180)
                    self.assertEqual(len(samples), tone_size * (2 * pulses - 1) + 35280)
                    self.assertTrue(all(value == 0 for value in samples[-35280:]))
                    for pulse in range(pulses):
                        start = pulse * tone_size * 2
                        tone = samples[start:start + tone_size]
                        crossings = sum(a <= 0 < b for a, b in zip(tone, tone[1:]))
                        self.assertAlmostEqual(crossings / .180, frequency, delta=10)
                        self.assertGreater(math.sqrt(sum(v * v for v in tone) / len(tone)), 1000)
                        for index, value in enumerate(tone):
                            envelope = min(1.0, index / 110.0, (tone_size - 1 - index) / 110.0)
                            expected = int(11000 * envelope * math.sin(2 * math.pi * frequency * index / 22050))
                            self.assertEqual(expected, value, f"{name} pulse {pulse} sample {index}")
                        if pulse:
                            self.assertTrue(all(value == 0 for value in samples[start - tone_size:start]))
                    self.assertEqual(bundled.read_bytes(), generated.read_bytes())


if __name__ == "__main__":
    unittest.main()
