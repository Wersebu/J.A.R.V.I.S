#!/usr/bin/env python3
"""Validate all versioned contract schemas and fixtures locally. Requires jsonschema>=4.23,<5."""
from pathlib import Path
import argparse
import json
from jsonschema import Draft202012Validator, FormatChecker
from referencing import Registry, Resource
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--shared-root',type=Path,help='Additionally compare an explicitly selected SHARED export')
args=parser.parse_args()
root=Path(__file__).resolve().parents[1]/'docs'/'companion'
count=0
for directory in (root/'schemas').iterdir():
    if not directory.is_dir():continue
    schemas={path.stem.removesuffix('.schema'):dict(json.loads(path.read_text(encoding='utf-8')),**{'$id':path.resolve().as_uri()}) for path in directory.glob('*.schema.json')}
    registry=Registry().with_resources((schema['$id'],Resource.from_contents(schema)) for schema in schemas.values())
    for schema in schemas.values():Draft202012Validator.check_schema(schema)
    for path in directory.glob('*.example.json'):
        payload=json.loads(path.read_text(encoding='utf-8'));name='event' if 'eventId' in payload else 'capabilities' if path.name.startswith('capabilities') else 'memory' if path.name.startswith('memory.') else 'state'
        Draft202012Validator(schemas[name],registry=registry,format_checker=FormatChecker()).validate(payload);count+=1
if args.shared_root:
    assert (root/'API_CONTRACT.md').read_bytes()==(args.shared_root/'API_CONTRACT.md').read_bytes(), 'Core and selected SHARED contract differ'
print(f'All Core schemas checked; {count} examples validated; SHARED ' + ('matches.' if args.shared_root else 'not selected.'))
