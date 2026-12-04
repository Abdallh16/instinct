#!/usr/bin/env python3
"""Turn instrumented-test failures into GitHub annotations, so the reason is readable without the log."""
import glob
import xml.etree.ElementTree as ET

found = 0
for path in glob.glob('app/build/outputs/androidTest-results/**/*.xml', recursive=True):
    try:
        tree = ET.parse(path)
    except Exception:
        continue
    for case in tree.iter('testcase'):
        for bad in list(case.iter('failure')) + list(case.iter('error')):
            found += 1
            msg = (bad.get('message') or bad.text or 'no message').strip().replace('\n', ' ')[:350]
            name = "%s.%s" % (case.get('classname', '?'), case.get('name', '?'))
            print("::error file=app/src/androidTest/java/com/instinct/browser,line=1,title=%s::%s" % (name, msg))
if not found:
    print("::error::instrumented tests failed but no JUnit result files were found (the emulator may have failed to start)")
