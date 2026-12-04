"""Protocol fixtures for the operator script. These are NOT production GPU acceptance."""
import importlib.util, pathlib, unittest, threading, json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('activation', pathlib.Path(__file__).with_name('llamacpp-production-activation.py'))
activation = importlib.util.module_from_spec(spec); spec.loader.exec_module(activation)

class ProtocolTests(unittest.TestCase):
    def test_unavailable_gpu_accounting_never_becomes_a_guessed_budget(self):
        with patch.object(activation.subprocess, 'check_output', side_effect=['gpu-id, 16384, 14000, 2384\n', 'gpu-id, 123, [N/A], unavailable\n']):
            with self.assertRaisesRegex(RuntimeError, 'GPU_ACCOUNTING_UNAVAILABLE'): activation.gpu()

    def test_exact_profile_requires_typed_values_and_no_random_tuning(self):
        profile = json.loads((pathlib.Path(__file__).parents[1] / 'config/llamacpp-production-selection.json').read_text(encoding='utf-8'))
        activation.validate_profile(profile)
        profile['parameters']['jinja'] = 'true'
        with self.assertRaisesRegex(RuntimeError, 'INVALID_PARAMETER: jinja'): activation.validate_profile(profile)
        profile['parameters']['jinja'] = True; profile['parameters']['batchSize'] = 512
        with self.assertRaisesRegex(RuntimeError, 'UNMEASURED_BACKEND_OVERRIDE'): activation.validate_profile(profile)

    def test_runtime_limits_never_infer_three_slots_from_http_success(self):
        with patch.object(activation, 'request', side_effect=[{'total_slots': 3}, [{'n_ctx': 4096}] * 3]):
            with self.assertRaisesRegex(RuntimeError, 'RUNTIME_LIMITS_NOT_VERIFIED'): activation.limits('unused')
        with patch.object(activation, 'request', side_effect=[{}, [{'n_ctx': 8192}] * 3]):
            self.assertEqual(8192, activation.limits('unused')['verifiedContextPerSlot'])

    def test_structured_probe_requires_valid_schema_content(self):
        with patch.object(activation, 'request', return_value={'content': '{"code":"probe-ok"}'}) as request:
            self.assertEqual('PASS', activation.structured_probe('unused', 'fixture'))
            body = request.call_args.args[2]
            self.assertTrue(body['stream'])
            self.assertTrue(body['response_format']['json_schema']['strict'])
        with patch.object(activation, 'request', return_value={'content': 'probe-ok'}):
            with self.assertRaisesRegex(RuntimeError, 'STRUCTURED_OUTPUT_NOT_VERIFIED'):
                activation.structured_probe('unused', 'fixture')

    def test_backend_checks_parse_real_sse_and_preserve_tool_call_ids(self):
        bodies = []
        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_): pass
            def send(self, data, mime='application/json'):
                data = data.encode(); self.send_response(200); self.send_header('Content-Type', mime); self.send_header('Content-Length', str(len(data))); self.end_headers(); self.wfile.write(data)
            def do_GET(self): self.send('{"status":"ok"}' if self.path=='/health' else '{"data":[{"id":"fixture-only"}]}')
            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers['Content-Length']))); bodies.append(body)
                messages = body['messages']
                if body.get('stream'):
                    self.send('data: {"choices":[{"delta":{"reasoning_content":"fixture private reasoning"}}]}\n\ndata: {"choices":[{"delta":{"content":"437"}}]}\n\ndata: [DONE]\n\n', 'text/event-stream'); return
                if 'tools' in body:
                    if messages[-1]['role'] == 'tool':
                        assert messages[-1]['tool_call_id'] == 'actual-call-id'
                        msg = {'content': '99937'}
                    else: msg = {'content': None, 'tool_calls': [{'id': 'actual-call-id', 'type': 'function', 'function': {'name': 'read_probe', 'arguments': '{"city":"Warsaw"}'}}]}
                elif isinstance(messages[-1]['content'], list):
                    assert [part['type'] for part in messages[-1]['content']] == ['image_url', 'text']
                    msg = {'content': 'Left red, right blue'}
                else: msg = {'content': 'OK'}
                self.send(json.dumps({'choices': [{'message': msg}]}))
        server = ThreadingHTTPServer(('127.0.0.1', 0), Handler); worker = threading.Thread(target=server.serve_forever); worker.start()
        try:
            report = activation.backend_tests('http://127.0.0.1:' + str(server.server_port))
            self.assertEqual('PASS', report['streaming']); self.assertEqual('PASS', report['toolResultRoundtrip']); self.assertEqual(3, len(report['parallel']))
            self.assertEqual('NOT_VERIFIED', report['structuredOutput']); self.assertEqual('NOT_VERIFIED', report['ocr'])
            self.assertNotIn('fixture private reasoning', json.dumps(report))
            self.assertEqual(3, sum(b['messages'][-1]['content'] == 'Reply with OK.' for b in bodies))
        finally: server.shutdown(); worker.join(); server.server_close()

if __name__ == '__main__': unittest.main()
