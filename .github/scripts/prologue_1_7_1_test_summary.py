import glob, sys, xml.etree.ElementTree as ET
out_path = sys.argv[1] if len(sys.argv) > 1 else 'release-verify-output/full-unit-tests-summary.txt'
files = glob.glob('**/build/test-results/testDebugUnitTest/*.xml', recursive=True)
t = f = e = sk = 0
failed = []
for p in files:
    r = ET.parse(p).getroot()
    t += int(r.attrib.get('tests', 0)); f += int(r.attrib.get('failures', 0))
    e += int(r.attrib.get('errors', 0)); sk += int(r.attrib.get('skipped', 0))
    for tc in r.iter('testcase'):
        if tc.find('failure') is not None or tc.find('error') is not None:
            failed.append(tc.attrib.get('classname', '') + '.' + tc.attrib.get('name', ''))
with open(out_path, 'w') as out:
    out.write(f'suites={len(files)} tests={t} failures={f} errors={e} skipped={sk} passed={t-f-e-sk}\n')
    for x in sorted(failed):
        out.write('FAILED: ' + x + '\n')
print(open(out_path).read()[:3000])
