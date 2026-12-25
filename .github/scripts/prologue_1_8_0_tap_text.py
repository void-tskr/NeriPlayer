import sys
import xml.etree.ElementTree as ET

label, path = sys.argv[1], sys.argv[2]
try:
    root = ET.parse(path).getroot()
except Exception:
    sys.exit(1)
for node in root.iter('node'):
    if node.attrib.get('text', '') != label:
        continue
    bounds = node.attrib.get('bounds', '')
    try:
        left, right = bounds.split('][')
        x1, y1 = map(int, left.strip('[').split(','))
        x2, y2 = map(int, right.strip(']').split(','))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        sys.exit(0)
    except Exception:
        pass
sys.exit(1)
