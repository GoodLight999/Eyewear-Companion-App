#!/usr/bin/env python3
"""JUnit の XML を読んで、件数と失敗の中身を記録に出す（CI のログで読むため）。"""
import glob, os, sys
import xml.etree.ElementTree as ET

total = failed = skipped = 0
for root in sys.argv[1:]:
    for path in sorted(glob.glob(os.path.join(root, "**", "*.xml"), recursive=True)):
        try:
            tree = ET.parse(path)
        except ET.ParseError:
            continue
        for case in tree.iter("testcase"):
            total += 1
            if case.find("failure") is not None or case.find("error") is not None:
                failed += 1
                node = case.find("failure") if case.find("failure") is not None else case.find("error")
                print(f"::group::失敗 {case.get('classname')}.{case.get('name')}")
                print((node.get("message") or "")[:2000])
                print((node.text or "")[:6000])
                print("::endgroup::")
            elif case.find("skipped") is not None:
                skipped += 1
print(f"試験 {total} 件、失敗 {failed} 件、飛ばした {skipped} 件")
