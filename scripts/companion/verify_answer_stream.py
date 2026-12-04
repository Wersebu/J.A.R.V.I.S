#!/usr/bin/env python3
"""Verify incremental Polish answer delivery through packaged Core's authenticated WebSocket.
The Ollama server is a local fixture. No live model or existing Core instance is used.
"""
import argparse
import json
import socket
import subprocess
import threading
from pathlib import Path
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from verify_chat_concurrency_web import WS, wait_until
from verify_packaged_core import request

parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--java',required=True)
parser.add_argument('--jar',required=True,type=Path)
parser.add_argument('--out',required=True,type=Path)
args=parser.parse_args()
root=args.out.resolve()
root.mkdir(parents=True,exist_ok=False)
first='Pierwszy fragment odpowiedzi. '
second='Drugi fragment z polskimi znakami: żółć.'
release=threading.Event()
hit=threading.Event()

def item(content='',thinking='',calls=None,done=False):
    message={'role':'assistant','content':content,'thinking':thinking}
    if calls: message['tool_calls']=calls
    return {'message':message,'done':done,**({'done_reason':'stop','eval_count':15,'prompt_eval_count':10} if done else {})}

class Ollama(BaseHTTPRequestHandler):
    def log_message(self,*a): pass
    def send(self,value):
        data=json.dumps(value).encode()
        self.send_response(200); self.send_header('Content-Type','application/json'); self.send_header('Content-Length',str(len(data))); self.end_headers(); self.wfile.write(data)
    def do_GET(self):
        self.send({'models':[{'name':'gpt-oss:20b','model':'gpt-oss:20b','digest':'fixture','size':100,'details':{'family':'gptoss'}}]} if self.path=='/api/tags' else {'models':[]})
    def do_POST(self):
        body=json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        if self.path=='/api/show':
            return self.send({'capabilities':['completion','tools','thinking'],'model_info':{'general.architecture':'gptoss','gptoss.context_length':131072}})
        msgs=body.get('messages',[])
        names=[tool['function']['name'] for tool in body.get('tools',[])]
        props=body.get('format',{}); props=props.get('properties',{}) if isinstance(props,dict) else {}
        decision={'currentIntent':'Odpowiedz po polsku na prostą prośbę.','action':'DIRECT','answer':'','families':[],'operations':[],'deliverables':[]}
        def tool(n,arg):
            return item(calls=[{'id':'test-tool','function':{'name':n,'arguments':arg}}])
        if 'conversation__title' in names:
            frames=[tool('conversation__title',{'title':'Test streamingu'})]
        elif 'orchestration__decide' in names:
            frames=[tool('orchestration__decide',decision)]
        elif 'currentIntent' in props:
            frames=[item(json.dumps(decision,ensure_ascii=False))]
        elif names:
            raise ValueError(f'Unexpected tools: {names}')
        else:
            structured='answer' in props
            start='{"action":"DIRECT","answer":"' if structured else ''
            end='"}' if structured else ''
            frames=[item(thinking='internal marker'), item(start+first),item(second+end)]
            hit.set()
        if not body.get('stream'):
            return self.send(dict(frames[-1],done=True,done_reason='stop'))
        self.send_response(200);self.send_header('Content-Type','application/x-ndjson');self.end_headers()
        for i,element in enumerate(frames+[item(done=True)]):
            if len(frames)==3 and i==2 and not release.wait(25): raise RuntimeError('Test never released stream')
            self.wfile.write((json.dumps(element,ensure_ascii=False)+'\n').encode()); self.wfile.flush()

fake=ThreadingHTTPServer(('127.0.0.1',0),Ollama)
threading.Thread(target=fake.serve_forever,daemon=True).start()
with socket.socket() as sock:
    sock.bind(('127.0.0.1',0)); port=sock.getsockname()[1]
base=f'http://127.0.0.1:{port}'
config={'server.address':'127.0.0.1','server.port':str(port),'jarvis.ollama.base-url':f'http://127.0.0.1:{fake.server_port}',
    'jarvis.memory.database-path':str(root/'memory.db'),'knowledge.root':str(root/'knowledge'),'knowledge.watch':'false',
    'knowledge.vault.index-database':str(root/'index.db'),'jarvis.workspace.root':str(root/'workspace'),
    'jarvis.mcp.enabled':'false','jarvis.memory.autonomous.enabled':'false','jarvis.memory.dreaming.enabled':'false',
    'jarvis.memory.background.enabled':'false','jarvis.diagnostics.conversation-trace.enabled':'false'}
java,jar=args.java,str(args.jar.resolve())
with (root/'startup.log').open('w',encoding='utf-8') as log:
    core=subprocess.Popen([java,'-jar',jar]+[f'--{k}={v}' for k,v in config.items()],cwd=root,stdout=log,stderr=subprocess.STDOUT)
    ws=None
    try:
        def ready():
            if core.poll() is not None: raise RuntimeError('Core exited at startup')
            try: return request(base,'/api/health').get('modelStatus')=='READY'
            except (OSError,ValueError): return False
        wait_until(ready,25)
        token=request(base,'/api/v1/auth/bootstrap',{'email':'stream-fixture@example.test','password':'Isolated-Stream-Fixture-2026!','displayName':'Fixture'})['accessToken']
        ws=WS(base,token)
        sent=ws.submit('stream-fixture','Cześć')
        def visible(events):
            return ''.join(event.get('metadata',{}).get('text',event.get('message','')) for event in events if event.get('event')=='ANSWER_TOKEN')
        early=ws.wait(sent['requestId'],lambda es:first in visible(es),10)
        assert not any(e.get('type') in ('COMPLETED','ERROR','CANCELLED') for e in early)
        assert second not in visible(early)
        release.set()
        events=ws.done(sent)
        assert visible(events)==first+second, visible(events)
        assert hit.is_set()
        print('Packaged Core + authenticated WS: incremental Polish answer before model completion; final text matches exactly.')
    finally:
        release.set()
        if ws: ws.close()
        core.terminate()
        try: core.wait(timeout=8)
        except subprocess.TimeoutExpired: core.kill();core.wait(timeout=5)
        fake.shutdown(); fake.server_close()
