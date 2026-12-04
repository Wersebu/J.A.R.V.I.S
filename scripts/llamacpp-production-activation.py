#!/usr/bin/env python3
"""Operator-run Ubuntu measurement and existing Core API activation. No process killing/deployment.
Only `activate` changes Core selection; baseline/measure/check write local evidence only.
"""
import argparse, base64, concurrent.futures, csv, hashlib, io, json, os, pathlib, socket
import struct, subprocess, threading, time, urllib.request, urllib.error, zlib

RESERVE_MIB = 2048  # Existing Core policy, never lowered to make a measurement pass.

def request(base, path, body=None, token=None, method=None, stream=False):
    headers = {'Content-Type': 'application/json'}
    if token: headers['Authorization'] = 'Bearer ' + token
    req = urllib.request.Request(base + path, data=None if body is None else json.dumps(body).encode(), headers=headers, method=method)
    with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(req, timeout=600) as response:
        if not stream: return json.load(response)
        text, reasoning_chars = [], 0
        for line in response:
            line = line.decode().strip()
            if not line.startswith('data:'): continue
            data = line[5:].strip()
            if data == '[DONE]': break
            item = json.loads(data)
            if 'error' in item: raise RuntimeError('STREAM_ERROR')
            for choice in item.get('choices', []):
                delta = choice.get('delta', {})
                text.append(delta.get('content') or '')
                reasoning_chars += len(delta.get('reasoning_content') or delta.get('reasoning') or '')
        return {'content': ''.join(text), 'reasoningChars': reasoning_chars}

def write(path, value):
    path = pathlib.Path(path); path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')

def gpu():
    def query(args):
        return list(csv.reader(subprocess.check_output(['nvidia-smi', *args, '--format=csv,noheader,nounits'], text=True, timeout=5).splitlines(), skipinitialspace=True))
    rows = query(['--query-gpu=uuid,memory.total,memory.free,memory.used'])
    if len(rows) != 1: raise RuntimeError('GPU_SCOPE_UNVERIFIED: this Core guard requires a single visible GPU')
    uuid, total, free, used = rows[0]
    processes = query(['--query-compute-apps=gpu_uuid,pid,used_gpu_memory,process_name'])
    try:
        return {'uuid': uuid, 'totalMiB': int(total), 'freeMiB': int(free), 'usedMiB': int(used),
                'processes': [{'pid': int(r[1]), 'usedMiB': int(r[2]), 'name': r[3]} for r in processes if r[0] == uuid], 'observedAt': time.time()}
    except (ValueError, IndexError):
        raise RuntimeError('GPU_ACCOUNTING_UNAVAILABLE: nvidia-smi per-process memory is not numeric or accessible; do not estimate a budget from N/A') from None

def limits(base):
    props = request(base, '/props')
    try: slots = request(base, '/slots')
    except urllib.error.HTTPError as error:
        if error.code not in (403, 404, 501): raise
        slots = None
    if isinstance(slots, list) and slots:
        valid = len(slots) == 3 and all(s.get('n_ctx') == 8192 for s in slots)
    else:
        valid = props.get('total_slots') == 3 and props.get('default_generation_settings', {}).get('n_ctx') == 8192
    if not valid: raise RuntimeError('RUNTIME_LIMITS_NOT_VERIFIED: require three slots with n_ctx=8192 in /slots or explicit per-slot /props')
    return {'props': props, 'slots': slots, 'verifiedSlots': 3, 'verifiedContextPerSlot': 8192}

def validate_profile(profile):
    expected = {'contextSize': 24576, 'parallelSlots': 3, 'maxOutputTokens': 2048, 'gpuLayers': 99,
                'cacheTypeK': 'q8_0', 'cacheTypeV': 'q8_0', 'flashAttention': 'on', 'reasoning': 'on',
                'reasoningEffort': 'low', 'jinja': True, 'memoryMapping': True, 'timeoutSeconds': 180}
    p = profile['parameters']
    for key, value in expected.items():
        if type(p.get(key)) is not type(value) or p[key] != value: raise RuntimeError('INVALID_PARAMETER: ' + key)
    if set(p['declaredCapabilities']) != {'VISION', 'TOOLS', 'REASONING'}: raise RuntimeError('UNVERIFIED_CAPABILITY_DECLARATION')
    for key in ['temperature', 'topP', 'topK', 'repeatPenalty', 'seed', 'batchSize', 'microBatchSize', 'cpuThreads']:
        if key in p: raise RuntimeError('UNMEASURED_BACKEND_OVERRIDE: ' + key)

def validate_process(pid, profile, model_root):
    proc = pathlib.Path('/proc') / str(pid)
    argv = (proc / 'cmdline').read_bytes().decode().rstrip('\0').split('\0')
    cwd = (proc / 'cwd').resolve()
    expected_exe = pathlib.Path('/opt/jarvis/engines/llamacpp/current/bin/llama-server').resolve()
    if (proc / 'exe').resolve() != expected_exe: raise RuntimeError('PROCESS_EXECUTABLE_MISMATCH')
    def value(*flags):
        for i, arg in enumerate(argv):
            if arg in flags and i + 1 < len(argv): return argv[i + 1]
            for flag in flags:
                if arg.startswith(flag + '='): return arg.split('=', 1)[1]
        return None
    bindings = [(profile['model'], value('-m', '--model')),
                (profile['parameters']['mmproj'], value('--mmproj')),
                (profile['parameters']['chatTemplate'], value('--chat-template-file'))]
    for expected, actual in bindings:
        if not actual or (cwd / actual).resolve(strict=True) != (model_root / expected).resolve(strict=True): raise RuntimeError('PROCESS_MODEL_PATH_MISMATCH')
    for flags, expected in [(('-c', '--ctx-size'), '24576'), (('-np', '--parallel'), '3'),
                            (('-ngl', '--n-gpu-layers', '--gpu-layers'), '99'), (('-fa', '--flash-attn'), 'on'),
                            (('-ctk', '--cache-type-k'), 'q8_0'), (('-ctv', '--cache-type-v'), 'q8_0'),
                            (('--reasoning',), 'on'), (('--reasoning-effort',), 'low'), (('--host',), '127.0.0.1'), (('--port',), '8082')]:
        if value(*flags) != expected: raise RuntimeError('PROCESS_FLAG_MISMATCH: ' + flags[0])
    if '--jinja' not in argv or '--no-jinja' in argv or '--no-mmap' in argv: raise RuntimeError('PROCESS_FLAG_MISMATCH: jinja/mmap')
    for flag in ['-b', '--batch-size', '-ub', '--ubatch-size', '-t', '--threads', '--temp', '--top-p', '--top-k', '--seed']:
        if value(flag) is not None: raise RuntimeError('UNMEASURED_BACKEND_OVERRIDE: ' + flag)
    return {'pid': pid, 'executable': str(expected_exe), 'cwd': str(cwd), 'modelBindings': [str((model_root / x[0]).resolve()) for x in bindings]}

def image_url():
    # A generated known-ground-truth image: red left half and blue right half. No OCR claim.
    width, height = 256, 128
    raw = b''.join(b'\0' + b'\xff\0\0' * 128 + b'\0\0\xff' * 128 for _ in range(height))
    def chunk(kind, data): return struct.pack('!I', len(data)) + kind + data + struct.pack('!I', zlib.crc32(kind + data) & 0xffffffff)
    png = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('!2I5B', width, height, 8, 2, 0, 0, 0)) + chunk(b'IDAT', zlib.compress(raw)) + chunk(b'IEND', b'')
    return 'data:image/png;base64,' + base64.b64encode(png).decode()

def backend_tests(base):
    if request(base, '/health').get('status') != 'ok': raise RuntimeError('BACKEND_HEALTH_NOT_OK')
    model = request(base, '/v1/models')['data'][0]['id']
    def chat(messages, **extra): return request(base, '/v1/chat/completions', {'model': model, 'messages': messages, 'max_tokens': 2048, **extra}, stream=bool(extra.get('stream')))
    stream = chat([{'role': 'user', 'content': 'Calculate 19 times 23. Answer briefly.'}], stream=True)
    if '437' not in stream['content'] or stream['reasoningChars'] < 1: raise RuntimeError('STREAM_OR_REASONING_NOT_VERIFIED')
    messages = [{'role': 'user', 'content': 'Call read_probe for Warsaw, then report the returned measurement. Never guess it.'}]
    tool = {'type': 'function', 'function': {'name': 'read_probe', 'description': 'Read the diagnostic measurement', 'parameters': {'type': 'object', 'properties': {'city': {'type': 'string'}}, 'required': ['city']}}}
    first = chat(messages, tools=[tool]); assistant = first['choices'][0]['message']; calls = assistant.get('tool_calls', [])
    if len(calls) != 1 or calls[0]['function']['name'] != 'read_probe': raise RuntimeError('TOOL_CALL_NOT_VERIFIED')
    arguments = calls[0]['function']['arguments']; arguments = json.loads(arguments) if isinstance(arguments, str) else arguments
    if str(arguments.get('city', '')).lower() != 'warsaw': raise RuntimeError('TOOL_ARGUMENTS_INVALID')
    messages += [assistant, {'role': 'tool', 'tool_call_id': calls[0]['id'], 'content': '{"measurement":99937,"source":"local diagnostic probe"}'}]
    if '99937' not in (chat(messages, tools=[tool])['choices'][0]['message'].get('content') or ''): raise RuntimeError('TOOL_ROUNDTRIP_NOT_VERIFIED')
    vision = chat([{'role': 'user', 'content': [{'type': 'image_url', 'image_url': {'url': image_url()}}, {'type': 'text', 'text': 'Name the color of the LEFT half and the RIGHT half in English.'}]}])['choices'][0]['message'].get('content') or ''
    if 'red' not in vision.lower() or 'blue' not in vision.lower() or vision.lower().index('red') > vision.lower().index('blue'): raise RuntimeError('VISION_COLORS_NOT_VERIFIED')
    barrier = threading.Barrier(3)
    def one(_):
        barrier.wait(timeout=10); started = time.monotonic(); response = chat([{'role': 'user', 'content': 'Reply with OK.'}]); content = response['choices'][0]['message'].get('content') or ''
        if 'OK' not in content: raise RuntimeError('PARALLEL_REPLY_NOT_VERIFIED')
        return {'seconds': time.monotonic() - started, 'usage': response.get('usage')}
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool: parallel = list(pool.map(one, range(3)))
    return {'streaming': 'PASS', 'reasoning': 'PASS', 'toolCalling': 'PASS', 'toolResultRoundtrip': 'PASS', 'visionColors': 'PASS', 'parallel': parallel, 'ocr': 'NOT_VERIFIED', 'structuredOutput': 'NOT_VERIFIED'}

def structured_probe(base, model):
    # Use the same response_format envelope as Core; verify actual content, not HTTP 200.
    schema = {'type': 'object', 'properties': {'code': {'type': 'string', 'enum': ['probe-ok']}},
              'required': ['code'], 'additionalProperties': False}
    result = request(base, '/v1/chat/completions', {
        'model': model, 'messages': [{'role': 'user', 'content': 'Return code probe-ok using the supplied schema.'}],
        'stream': True, 'max_tokens': 1024,
        'response_format': {'type': 'json_schema', 'json_schema': {'name': 'response', 'strict': True, 'schema': schema}},
    }, stream=True)
    try:
        valid = json.loads(result['content']) == {'code': 'probe-ok'}
    except ValueError:
        valid = False
    if not valid:
        raise RuntimeError('STRUCTURED_OUTPUT_NOT_VERIFIED')
    return 'PASS'

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mode', choices=['baseline', 'prepare-measurement', 'measure', 'activate', 'check', 'probe'])
    parser.add_argument('--profile', type=pathlib.Path, default=pathlib.Path('config/llamacpp-production-selection.json'))
    parser.add_argument('--model-root', type=pathlib.Path, default=pathlib.Path('/mnt/dysk8tb/llamacpp-models'))
    parser.add_argument('--baseline', type=pathlib.Path, default=pathlib.Path('activation-baseline.json'))
    parser.add_argument('--output', type=pathlib.Path, default=pathlib.Path('activation-evidence.json'))
    parser.add_argument('--ready-profile', type=pathlib.Path, default=pathlib.Path('llamacpp-production-ready.json'))
    parser.add_argument('--pid', type=int); parser.add_argument('--token-file', type=pathlib.Path)
    parser.add_argument('--core', default='http://127.0.0.1:8080'); parser.add_argument('--backend', default='http://127.0.0.1:8082')
    args = parser.parse_args()
    if args.core != 'http://127.0.0.1:8080' or args.backend != 'http://127.0.0.1:8082': parser.error('This deployment procedure is loopback-only, Core8080 / llama8082')
    if args.mode == 'probe':
        # Exercises only the running loopback backend. No Core token, switching, unloading or restart.
        model = request(args.backend, '/v1/models')['data'][0]['id']
        tests = backend_tests(args.backend)
        tests['structuredOutput'] = structured_probe(args.backend, model)
        report = {'mode': 'probe', 'model': model, 'backendTests': tests, 'productionAcceptance': 'NOT_VERIFIED'}
        write(args.output, report)
        print('BACKEND_PROBE_PASS')
        return
    if args.mode == 'prepare-measurement':
        if not args.token_file: parser.error('prepare-measurement requires --token-file and a maintenance window')
        token = args.token_file.read_text().strip()
        state = request(args.core, '/api/v1/inference/state', token=token)
        companion = request(args.core, '/api/v1/companion/state', token=token)
        if state['selection']['engine'] != 'ollama' or state['status'] != 'READY' or companion['metrics']['busy']: raise SystemExit('ENGINE_BUSY_OR_NOT_OLLAMA: do not measure while tasks are active')
        for model in request('http://127.0.0.1:11434', '/api/ps').get('models', []):
            request('http://127.0.0.1:11434', '/api/generate', {'model': model['name'], 'keep_alive': 0, 'stream': False})
        deadline = time.monotonic() + 30
        while request('http://127.0.0.1:11434', '/api/ps').get('models'):
            if time.monotonic() > deadline: raise SystemExit('OLLAMA_UNLOAD_TIMEOUT')
            time.sleep(.25)
        time.sleep(2)  # Let driver accounting settle before capturing the baseline.
        write(args.baseline, gpu()); print('BASELINE_CAPTURED; keep Core idle during manual measurement'); return
    if args.mode == 'baseline': write(args.baseline, gpu()); return
    profile = json.loads(args.profile.read_text(encoding='utf-8')); validate_profile(profile)
    report = {'mode': args.mode, 'observedAt': time.time(), 'productionAcceptance': 'NOT_VERIFIED', 'ocr': 'NOT_VERIFIED', 'structuredOutput': 'NOT_VERIFIED'}
    try:
        if args.mode == 'measure':
            if not args.pid: parser.error('measure requires --pid for the operator-owned manual llama-server')
            baseline = json.loads(args.baseline.read_text(encoding='utf-8'))
            if time.time() - baseline['observedAt'] > 3600: raise RuntimeError('BASELINE_STALE: measure within one hour')
            report['process'] = validate_process(args.pid, profile, args.model_root)
            deadline = time.monotonic() + 180
            while True:
                try:
                    if request(args.backend, '/health').get('status') == 'ok': break
                except (OSError, ValueError): pass
                if time.monotonic() > deadline: raise RuntimeError('MODEL_LOAD_TIMEOUT')
                time.sleep(1)
            report['limits'] = limits(args.backend); samples = []; report['samples'] = samples; stop = threading.Event(); sample_errors = []
            def sample():
                while not stop.is_set():
                    try: samples.append(gpu())
                    except Exception as error: sample_errors.append(type(error).__name__)
                    stop.wait(.25)
            thread = threading.Thread(target=sample); thread.start()
            try: report['backendTests'] = backend_tests(args.backend)
            finally: stop.set(); thread.join(timeout=10)
            if thread.is_alive() or sample_errors or not samples: raise RuntimeError('GPU_MEASUREMENT_INCOMPLETE')
            for s in samples:
                if s['uuid'] != baseline['uuid']: raise RuntimeError('GPU_CHANGED')
                if any('ollama' in p['name'].lower() and p['usedMiB'] > 0 for p in s['processes']): raise RuntimeError('OLLAMA_RELOADED_DURING_MEASUREMENT')
            own = [p['usedMiB'] for s in samples for p in s['processes'] if p['pid'] == args.pid]
            if not own or min(own) <= 0: raise RuntimeError('GPU_PROCESS_NOT_VERIFIED')
            budget = max(max(own), max(s['usedMiB'] - baseline['usedMiB'] for s in samples))
            report.update(samples=samples, baseline=baseline, measuredBudgetMiB=budget, reserveMiB=RESERVE_MIB)
            if budget + RESERVE_MIB > baseline['freeMiB']: raise RuntimeError('INSUFFICIENT_OR_UNVERIFIED_VRAM: measured model plus existing reserve does not fit baseline free VRAM; do not lower the budget')
            profile['parameters']['gpuBudgetMiB'] = budget
            write(args.ready_profile, profile); report['readyProfileSha256'] = hashlib.sha256(args.ready_profile.read_bytes()).hexdigest()
            report['status'] = 'MEASURED_PROFILE_READY'
        else:
            if not args.token_file: parser.error('activate/check require an ADMIN bearer token file (mode 0600)')
            token = args.token_file.read_text().strip()
            budget = profile['parameters'].get('gpuBudgetMiB')
            if type(budget) is not int or budget < 1: raise RuntimeError('MEASURED_PROFILE_REQUIRED')
            state = request(args.core, '/api/v1/inference/state', token=token); report['before'] = state
            if args.mode == 'activate':
                measurement = json.loads(args.output.read_text(encoding='utf-8'))
                if measurement.get('status') != 'MEASURED_PROFILE_READY' or measurement.get('readyProfileSha256') != hashlib.sha256(args.profile.read_bytes()).hexdigest(): raise RuntimeError('MEASURED_PROFILE_REQUIRED')
                if state['selection']['engine'] != 'ollama' or state['status'] != 'READY': raise RuntimeError('OLLAMA_READY_REQUIRED')
                with socket.socket() as connection:
                    if connection.connect_ex(('127.0.0.1', 8082)) == 0: raise RuntimeError('PORT_IN_USE: operator must stop only the manual measurement process first')
                report['measurement'] = measurement
                report['activation'] = request(args.core, '/api/v1/inference/configuration', profile, token, 'PUT')
            current = request(args.core, '/api/v1/inference/state', token=token)
            if current['selection']['engine'] != 'llamacpp' or current['selection']['model'] != profile['model'] or current['status'] != 'READY': raise RuntimeError('MODEL_NOT_READY')
            if current['selection']['parameters'].get('gpuBudgetMiB') != profile['parameters']['gpuBudgetMiB']: raise RuntimeError('PROFILE_NOT_RESTORED')
            report['active'] = current; report['limits'] = limits(args.backend)
            report['backendTests'] = backend_tests(args.backend)
            report['processLogs'] = request(args.core, '/api/v1/inference/logs', token=token)
            owned_pids = [int(line.split(':', 1)[1].strip()) for line in report['processLogs'] if line.startswith('LLAMA_PROCESS_PID:')]
            active_gpu = gpu(); report['activeGpu'] = active_gpu
            if len(owned_pids) != 1 or not any(p['pid'] == owned_pids[0] and p['usedMiB'] > 0 for p in active_gpu['processes']): raise RuntimeError('GPU_EXECUTION_NOT_VERIFIED')
            report['serverInstanceId'] = request(args.core, '/api/v1/companion/state', token=token)['serverInstanceId']
            if args.mode == 'check':
                previous = json.loads(args.output.with_name(args.output.stem + '-activate.json').read_text(encoding='utf-8'))
                if previous['serverInstanceId'] == report['serverInstanceId']: raise RuntimeError('CORE_RESTART_NOT_VERIFIED: serverInstanceId is unchanged')
                if previous['reactivatedSavedProfile']['selection'] != current['selection']: raise RuntimeError('RESTART_CONFIGURATION_MISMATCH')
                report['restart'] = 'PASS'

            chat = request(args.core, '/api/v1/chat', {'message': 'Kim jesteś? Odpowiedz krótko.', 'conversationId': 'llama-activation-' + str(time.time_ns())}, token)
            if 'jarvis' not in ''.join(ch for ch in chat.get('response', '').lower() if ch.isalnum()): raise RuntimeError('PERSONALITY_NOT_VERIFIED')
            report['coreIdentity'] = chat
            if args.mode == 'activate':
                old = state['selection']; request(args.core, '/api/v1/inference/configuration', {'engine': old['engine'], 'model': old['model'], 'parameters': old['parameters']}, token, 'PUT')
                report['returnedToOllama'] = request(args.core, '/api/v1/inference/state', token=token)
                if report['returnedToOllama']['status'] != 'READY' or report['returnedToOllama']['selection']['engine'] != 'ollama': raise RuntimeError('OLLAMA_RETURN_NOT_VERIFIED')
                request(args.core, '/api/v1/inference/configuration', {'engine': 'llamacpp', 'model': profile['model'], 'parameters': {}}, token, 'PUT')
                report['reactivatedSavedProfile'] = request(args.core, '/api/v1/inference/state', token=token)
                if report['reactivatedSavedProfile']['selection']['parameters'] != current['selection']['parameters'] or report['reactivatedSavedProfile']['status'] != 'READY': raise RuntimeError('SAVED_PROFILE_NOT_RESTORED')
            report.update(status='LOCAL_ENDPOINT_CHECKS_PASS', restart=report.get('restart', 'NOT_VERIFIED: run check again after operator restarts Core'), unintendedOllamaCalls='NOT_VERIFIED: correlate Core journal in activation interval', gpuExecution='PASS: owned process allocation observed with nvidia-smi')
        write(args.output if args.mode == 'measure' else args.output.with_name(args.output.stem + '-' + args.mode + '.json'), report)
        print(report['status'])
    except Exception as error:
        report.update(status='FAIL', error=type(error).__name__)
        if isinstance(error, urllib.error.HTTPError):
            report.update(httpStatus=error.code, response=error.read().decode(errors='replace')[:8000])
        elif isinstance(error, RuntimeError): report['detail'] = str(error)
        # Never include bearer token, request headers or private reasoning text.
        write(args.output.with_name(args.output.stem + '-failure.json'), report)
        raise SystemExit('FAILED; see diagnostic evidence (credentials omitted)')

if __name__ == '__main__': main()
