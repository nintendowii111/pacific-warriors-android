"""Lift the Pacific Warriors exe to C with pcrecomp. Usage: run_lift.py TOOLS EXE CATALOG OUTDIR"""
import json
import sys

tools, exe, catalog, out = sys.argv[1:5]
sys.path[:0] = [tools + '/lift', tools + '/pe', tools + '/disasm']

from drive32 import lift_image  # noqa: E402

stats, entries = lift_image(exe, catalog, out)
json.dump({'stats': stats, 'entries': len(entries)}, open(out + '/stats.json', 'w'), indent=1)
print(json.dumps(stats, indent=1))

# drive32 writes only the bodies; add the header and dispatch table the host links against.
names = ['sub_%08X' % a for a in sorted(entries)]
with open(out + '/recomp_funcs.h', 'w') as f:
    f.write('#pragma once\n#include <stdint.h>\n' + ''.join('void %s(void);\n' % n for n in names))
with open(out + '/recomp_dispatch.c', 'w') as f:
    f.write('#include "recomp_types.h"\n#include "recomp_funcs.h"\n'
            'const recomp_dispatch_entry_t recomp_dispatch_table[] = {\n'
            + ''.join('  {0x%08Xu,%s},\n' % (a, 'sub_%08X' % a) for a in sorted(entries))
            + '};\nconst uint32_t recomp_dispatch_count = %d;\n' % len(entries))
