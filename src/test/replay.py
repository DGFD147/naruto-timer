"""Stream the HUD search area to the Kotlin detector without saving frames."""
import sys
import cv2

if "--image" in sys.argv:
    image = cv2.resize(cv2.imread(sys.argv[1]), (1280, 576), interpolation=cv2.INTER_AREA)
    sys.stdout.buffer.write(cv2.cvtColor(image[:115], cv2.COLOR_BGR2RGBA).tobytes())
    sys.exit()

video = cv2.VideoCapture(sys.argv[1])
assert video.isOpened() and round(video.get(cv2.CAP_PROP_FPS)) == 30
while True:
    ok, frame = video.read()
    if not ok:
        break
    assert frame.shape[:2] == (576, 1280)
    sys.stdout.buffer.write(cv2.cvtColor(frame[:115], cv2.COLOR_BGR2RGBA).tobytes())
video.release()
