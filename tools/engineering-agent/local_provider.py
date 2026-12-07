"""Opt-in local Ollama planning adapter; no cloud credentials or external egress."""
import json
import re
import urllib.request
from planner import MAX_RESPONSE

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None

class LocalOllama:
    def __init__(self, model, port=11434, timeout=180, transport=None):
        if not isinstance(model,str) or not re.fullmatch(r"[a-zA-Z0-9_.:/-]{1,128}",model):
            raise ValueError("invalid model name")
        if not isinstance(port,int) or not 1<=port<=65535 or not 1<=timeout<=600:
            raise ValueError("invalid connection configuration")
        self.model,self.port,self.timeout=model,port,timeout
        self.transport=transport or urllib.request.build_opener(urllib.request.ProxyHandler({}),NoRedirect()).open

    def propose(self, system, context):
        payload={"model":self.model,"stream":False,"format":"json",
                 "messages":[{"role":"system","content":system},{"role":"user","content":context}],
                 "options":{"temperature":0,"num_predict":2048}}
        req=urllib.request.Request("http://127.0.0.1:"+str(self.port)+"/api/chat",
                                   data=json.dumps(payload).encode(),headers={"Content-Type":"application/json"})
        with self.transport(req,timeout=self.timeout) as response:
            raw=response.read(131073)
        if len(raw)>131072:
            raise ValueError("oversize provider response")
        result=json.loads(raw)
        if result.get("done") is not True or result.get("done_reason") not in (None,"stop"):
            raise ValueError("incomplete provider response")
        text=result["message"]["content"]
        if not isinstance(text,str) or not text.strip() or len(text)>MAX_RESPONSE:
            raise ValueError("invalid model response")
        return text
