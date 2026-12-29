#!/usr/bin/env python3
"""Summarise :app:testDebugUnitTest results into the GitHub Actions step summary."""
import glob
import xml.etree.ElementTree as ET


def main() -> None:
    files = sorted(glob.glob("app/build/test-results/testDebugUnitTest/TEST-*.xml"))
    if not files:
        print("## 單元測試\n\n沒有測試結果檔（測試步驟可能在建置或編譯前就失敗）。")
        return
    tests = failures = errors = skipped = 0
    failed: list[str] = []
    for path in files:
        root = ET.parse(path).getroot()
        tests += int(root.get("tests", 0))
        failures += int(root.get("failures", 0))
        errors += int(root.get("errors", 0))
        skipped += int(root.get("skipped", 0))
        for case in root.iter("testcase"):
            if case.find("failure") is not None or case.find("error") is not None:
                failed.append(f"{case.get('classname')}.{case.get('name')}")
    passed = tests - failures - errors - skipped
    print("## 單元測試\n")
    print("| 項目 | 數量 |\n|---|---|")
    print(f"| 通過 | {passed} |")
    print(f"| 失敗 | {failures + errors} |")
    print(f"| 略過 | {skipped} |")
    print(f"| 總計 | {tests} |")
    if failed:
        print("\n失敗清單：\n" + "\n".join(f"- `{x}`" for x in failed))
    print(
        "\nInstrumented UI 測試（androidTest／emulator）**未執行**：PR CI 不啟動 emulator，"
        "需以 workflow_dispatch 手動執行 `instrumented` job。"
    )


if __name__ == "__main__":
    main()
