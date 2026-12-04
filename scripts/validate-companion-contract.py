#!/usr/bin/env python3
"""Validate all versioned contract schemas and fixtures locally. Requires jsonschema>=4.23,<5."""
import argparse
from pathlib import Path
import json
from jsonschema import Draft202012Validator, FormatChecker
from referencing import Registry, Resource
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--shared-root',type=Path,help='Optional exported SHARED directory to compare against Core.')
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
# WebSocket examples live in a subdirectory and are not the generic event envelopes above.
interactive=root/'schemas'/'1.6.0'
fixture=json.loads((interactive/'examples'/'multiplexed-chat.json').read_text(encoding='utf-8'))
def validate_chat(name, payload):
    schema=json.loads((interactive/f'{name}.schema.json').read_text(encoding='utf-8'))
    Draft202012Validator(schema, format_checker=FormatChecker()).validate(payload)

requests={request['requestId']:request for request in fixture['requests']}
for request in requests.values():
    validate_chat('chat-request', request)
for control in (fixture['control'], fixture['resume']):
    validate_chat('chat-control', control)
    assert control['conversationId']==requests[control['requestId']]['conversationId']
cursors={}
terminals={}
for frame in fixture['serverFramesInDeliveryOrder']:
    validate_chat('chat-frame', frame)
    request_id=frame['requestId']
    assert request_id not in terminals, f'Frame after terminal: {request_id}'
    assert frame['conversationId']==requests[request_id]['conversationId']
    assert frame['seq']==cursors.get(request_id, 0)+1, f'Non-contiguous fixture: {request_id}'
    cursors[request_id]=frame['seq']
    if frame.get('type') in {'COMPLETED', 'CANCELLED', 'ERROR'}:
        terminals[request_id]=frame['type']
assert set(terminals)==set(requests), 'Every fixture run must terminate exactly once'
print(f'Validated multiplexed WebSocket fixture: {len(requests)} requests, {sum(cursors.values())} frames.')
if args.shared_root:
    assert (root/'API_CONTRACT.md').read_bytes()==(args.shared_root/'API_CONTRACT.md').read_bytes(), 'Core and SHARED contracts differ'
print(f'All Core schemas checked; {count} examples validated.' + (' SHARED contract matches.' if args.shared_root else ' SHARED not checked.'))
