# Finger Paint Lab

Test bench for Finger Paint: the phone watches the hand (MediaPipe Hands, on the phone, offline)
and draws everything itself; its screen is cast to a TV with the phone's own screen casting
(no Chromecast, no browser on the TV). Nothing here is the product.

Tests (menu on the left; it hides while a test runs so the TV shows only the test):
1. Tracking: slow / medium / fast, 30 s each (hand lost how often, how long; with the 0.5 s hold).
2. Gestures: point, fist, open hand, peace, two hands, 3 times each, random order.
3. Trace on the TV: circle, zigzag, square; how far off the line, how much covered.
4. Distance: 0.5 / 1 / 1.5 / 2 m from the phone.
5. Casting delay clock: photograph the phone and the TV together; the two numbers differ by the delay.

Results: `Download/FingerPaintLab/*.json` on the phone (Files by Google), plus a summary on screen.
Settings: light, front/back camera, exposure (auto, 1/250, 1/500 at top ISO), hold on/off, camera picture shown/hidden.

Build: GitHub Actions (`fplab-apk` artifact). Local Android builds don't fit this machine.
Signing: test-only key in the repo so updates install over each other. Not a release key.
