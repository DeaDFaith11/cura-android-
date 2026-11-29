"""Generate a small binary STL cube for smoke-testing the Android slicer."""
import struct
import sys
from pathlib import Path

size_x, size_y, size_z = 20.0, 20.0, 10.0
vertices = [
    (0, 0, 0), (size_x, 0, 0), (size_x, size_y, 0), (0, size_y, 0),
    (0, 0, size_z), (size_x, 0, size_z), (size_x, size_y, size_z), (0, size_y, size_z),
]
faces = [
    (0, 2, 1), (0, 3, 2),        # bottom
    (4, 5, 6), (4, 6, 7),        # top
    (0, 1, 5), (0, 5, 4),        # front
    (1, 2, 6), (1, 6, 5),        # right
    (2, 3, 7), (2, 7, 6),        # back
    (3, 0, 4), (3, 4, 7),        # left
]

data = bytearray(b"test cube".ljust(80, b" "))
data += struct.pack("<I", len(faces))
for face in faces:
    a, b, c = (vertices[i] for i in face)
    ux, uy, uz = (b[j] - a[j] for j in range(3))
    vx, vy, vz = (c[j] - a[j] for j in range(3))
    nx, ny, nz = (uy * vz - uz * vy, uz * vx - ux * vz, ux * vy - uy * vx)
    data += struct.pack("<12fH", nx, ny, nz, *a, *b, *c, 0)

out = Path(sys.argv[1] if len(sys.argv) > 1 else "cube.stl")
out.write_bytes(data)
print(f"wrote {out} ({len(data)} bytes, {len(faces)} triangles)")
