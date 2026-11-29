"""Extract the engine_SRCS list from CuraEngine 4.13.2 CMakeLists into a CMake include."""
from pathlib import Path
import re

root = Path(__file__).resolve().parents[1]
cmake = (root / "vendor" / "curaengine-4.13.2" / "CMakeLists.txt").read_text(encoding="utf-8")
block = re.search(r"set\(engine_SRCS(.*?)\n\)", cmake, re.S).group(1)
sources = re.findall(r"src/[\w/\-]+\.cpp", block)
assert len(sources) > 80, len(sources)
lines = ["# Generated from CuraEngine 4.13.2 CMakeLists.txt - do not edit by hand.\n",
         "set(CURAENGINE_SOURCES\n"]
for src in sources:
    lines.append(f"    {src}\n")
lines.append(")\n")
out = root / "vendor" / "curaengine-4.13.2" / "android_sources.cmake"
out.write_text("".join(lines), encoding="utf-8")
print(f"wrote {out} ({len(sources)} sources)")
