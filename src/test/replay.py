"""Stream only the seven scan lines consumed by the Kotlin detector; no frame files."""
import sys
import cv2

video = cv2.VideoCapture(sys.argv[1])
assert video.isOpened() and round(video.get(cv2.CAP_PROP_FPS)) == 30
while True:
    ok, frame = video.read()
    if not ok:
        break
    assert frame.shape[:2] == (576, 1280)
    sys.stdout.buffer.write(cv2.cvtColor(frame[61:68], cv2.COLOR_BGR2RGBA).tobytes())
video.release()
