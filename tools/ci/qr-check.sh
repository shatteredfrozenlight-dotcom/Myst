#!/usr/bin/env bash
# Independent check of the desktop QR encoder: writes QR images and decodes them with zxing-cpp (pip install zxing-cpp pillow).
set -e
cd "$(dirname "$0")/../.."
OUT=$(mktemp -d)
B=$(mktemp -d)
# junit + hamcrest jars: set JUNIT_CP, or it uses the ones bundled with Gradle in /opt/gradle-8.14.3
CP=${JUNIT_CP:-/opt/gradle-8.14.3/lib/junit-4.13.2.jar:/opt/gradle-8.14.3/lib/hamcrest-core-1.3.jar}
javac -nowarn -cp "$CP" -d "$B" $(find core/src/main/java desktop/src/main/java desktop/src/test/java/myst/desktop/QrEncoderTest.java -name '*.java') 2>&1 | grep -v "^Note:" || true
java -Dqr.out="$OUT" -cp "$B:$CP" org.junit.runner.JUnitCore myst.desktop.QrEncoderTest | grep -E "^OK|Failures"
python3 - "$OUT" <<'P'
import sys, glob, os, zxingcpp
from PIL import Image
bad = 0
for p in sorted(glob.glob(sys.argv[1] + '/*.png')):
    want = open(p[:-4] + '.txt', encoding='utf-8').read()
    r = zxingcpp.read_barcodes(Image.open(p))
    ok = bool(r) and r[0].text == want
    bad += not ok
    print(os.path.basename(p), 'OK' if ok else 'FAIL')
sys.exit(1 if bad else 0)
P
