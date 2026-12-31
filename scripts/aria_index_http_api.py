#!/usr/bin/env python3
"""Private localhost metadata API, v1. Front with authenticated TLS proxy for remote use.
No provider queries, audio, playback grants, arbitrary SQL or public bind.
"""
import argparse,base64,hashlib,hmac,json,os,queue,re,secrets,sqlite3,stat,threading,time
from concurrent.futures import ThreadPoolExecutor,TimeoutError
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from pathlib import Path
from aria_source_index import digest,read,require
from aria_index_query_bank import start,routes,page,stable_json
from aria_index_global_catalog_query import page_catalog,get_catalog_entity
from aria_index_entity_query import page_entity,representative_edition,acoustic_evidence
from aria_index_title_lookup import open_lookup,artists_by_name,recordings_by_artist_title
from aria_index_source_evidence_query import source_inventory,page_source_evidence,page_native_source_genre
from aria_index_taxonomy_facets import native_inventory,native_parent_claims,page_facet_recordings
from aria_index_restore import validate_proofs,validate_lookup

MAX_BODY=16*1024
MAX_RESPONSE=4*1024*1024
QUERY_SECONDS=8
class APIError(Exception):
    def __init__(self,status,code):self.status=status;self.code=code

def b64(x):return base64.urlsafe_b64encode(x).rstrip(b"=").decode("ascii")
def unb64(x):
    require(type(x)==str and re.fullmatch(r"[A-Za-z0-9_-]+",x) is not None,"cursor encoding")
    return base64.urlsafe_b64decode(x+"="*((-len(x))%4))

class Cursor:
    def __init__(self,key):
        require(isinstance(key,bytes) and len(key)>=32,"cursor secret too short");self.key=key
    def encode(self,data):
        raw=stable_json(data)
        return b64(raw)+"."+b64(hmac.digest(self.key,raw,"sha256"))
    def decode(self,token,generation,scope):
        try:
            require(type(token)==str and 0<len(token)<=8192,"cursor length")
            a,b=token.split(".");raw=unb64(a);sig=unb64(b)
            require(hmac.compare_digest(sig,hmac.digest(self.key,raw,"sha256")),"cursor signature")
            v=json.loads(raw);require(type(v)==dict,"cursor payload")
            if v.get("generation")!=generation:raise APIError(409,"stale_generation")
            require(v.get("scope")==scope and type(v.get("cursor"))==dict,"cursor scope")
            return v["cursor"]
        except APIError:raise
        except (ValueError,TypeError,KeyError):raise APIError(400,"invalid_cursor") from None

def text(v):
    require(type(v)==str and 0<len(v)<=1024,"invalid text");return v
def obj(v):
    require(type(v)==dict,"invalid object")
    require(all(type(k)==str and type(x)==str and len(x)<=1024 for k,x in v.items()),"invalid identity")
    return v

# operation: required typed arguments, optional typed arguments, connection, fixed evaluator
OPS={
 "routes":({},{"parent":text},"bank",lambda d,m,parent=None:{"rows":routes(d,parent)}),
 "genre":({"route":text,"section":text},{},"bank",page),
 "catalog":({"section":text},{},"bank",page_catalog),
 "entity_page":({"subject":obj,"section":text},{},"bank",page_entity),
 "entity":({"identity":obj},{},"bank",lambda d,m,identity:{"item":get_catalog_entity(d,m,identity)}),
 "representative_edition":({"group_mbid":text},{},"bank",lambda d,m,group_mbid:{"item":representative_edition(d,m,group_mbid)}),
 "acoustics":({"recording_mbid":text},{},"bank",lambda d,m,recording_mbid:{"item":acoustic_evidence(d,m,recording_mbid)}),
 "artist_name":({"name":text},{},"lookup",artists_by_name),
 "artist_title":({"artist_mbid":text,"title":text},{},"lookup",recordings_by_artist_title),
 "sources":({},{},"bank",lambda d,m:{"rows":source_inventory(d)}),
 "source_evidence":({"subject":obj,"section":text},{},"bank",page_source_evidence),
 "native_genre":({"source":text,"tag":text},{},"bank",page_native_source_genre),
 "taxonomy":({},{},"bank",lambda d,m:{"rows":native_inventory(d)}),
 "native_parents":({"genre_mbid":text},{},"bank",lambda d,m,genre_mbid:{"rows":native_parent_claims(d,genre_mbid)}),
 "facet":({"facet":text},{"route":text},"bank",page_facet_recordings),
}
PAGED={"genre","catalog","entity_page","artist_name","artist_title","source_evidence","native_genre","facet"}

class QueryEngine:
    def __init__(self,connections,manifest,key):
        self.connections=connections;self.manifest=manifest;self.signer=Cursor(key);self.gen=manifest["generation"]
    def close(self):
        for d in self.connections.values():d.close()
    def execute(self,request):
        require(type(request)==dict and type(request.get("op"))==str,"invalid request")
        op=request["op"]
        if op=="health":
            require(set(request)=={"op"},"invalid health arguments")
            return {"version":1,"generation":self.gen,"scope":"private_read_only_metadata","operations":sorted(OPS),"page_max":100}
        if op not in OPS:raise APIError(404,"unknown_operation")
        req,opt,pool,fn=OPS[op]
        allowed={"op",*req,*opt}|({"limit","cursor"} if op in PAGED else set())
        require(set(req)<=set(request)<=allowed,"invalid arguments")
        args={k:typ(request[k]) for k,typ in dict(req,**opt).items() if k in request}
        scope={"op":op,"arguments":args}
        if op in PAGED:
            limit=request.get("limit",50);require(type(limit)==int and 1<=limit<=100,"invalid limit")
            args=dict(args,limit=limit,cursor=self.signer.decode(request["cursor"],self.gen,scope) if request.get("cursor") is not None else None)
        db=self.connections[pool];deadline=time.monotonic()+QUERY_SECONDS
        db.set_progress_handler(lambda:int(time.monotonic()>deadline),10000)
        try:r=fn(db,self.manifest,**args)
        except sqlite3.OperationalError as e:
            if "interrupted" in str(e):raise APIError(503,"query_deadline") from None
            raise
        finally:db.set_progress_handler(None,0)
        if r.get("next") is not None:r["next"]=self.signer.encode(dict(generation=self.gen,scope=scope,cursor=r["next"]))
        return dict(r,generation=self.gen,version=1)

def load_engine(root,key):
    root=Path(root);receipt=read(root/"restore-receipt.json")
    fullpath=root/"full-receipt"/"full-proof.json";catpath=root/"global-receipt"/"global-catalog-proof.json"
    full=read(fullpath);glob=read(catpath)
    require(receipt["scope"]=="verified_local_restore_not_activated" and digest(fullpath)==receipt["full_proof_sha256"] and digest(catpath)==receipt["global_proof_sha256"],"restore receipt")
    gen=validate_proofs(full,glob,receipt["artifact_pins"])
    require(gen==root.name==receipt["generation"] and glob["full_package_proof_sha256"]==digest(fullpath),"generation receipt mismatch")
    db,m=start(root,complete=True)
    try:
        require(m["generation"]==gen and m["components"]==full["components"],"verified component mismatch")
        l=root/"title-lookup";validate_lookup(l,fullpath,full,glob)
        search,_=open_lookup(root,fullpath,l/"title-lookup.sqlite",l/"manifest.json")
        return QueryEngine(dict(bank=db,lookup=search),m,key)
    except Exception:db.close();raise

class Worker:
    """One DB owner thread, bounded HTTP callers. No SQLite cross-thread access."""
    def __init__(self,factory):
        self.executor=ThreadPoolExecutor(max_workers=1)
        try:self.engine=self.executor.submit(factory).result()
        except Exception:self.executor.shutdown();raise
    def query(self,request):return self.executor.submit(self.engine.execute,request).result(timeout=40)
    def close(self):
        self.executor.submit(self.engine.close).result();self.executor.shutdown()

class Server(ThreadingHTTPServer):
    daemon_threads=False
    request_queue_size=8
    def __init__(self,port,worker,bearer,slots=4):
        require(type(bearer)==str and re.fullmatch(r"[A-Za-z0-9_-]{43,128}",bearer) is not None,"invalid bearer secret")
        self.worker=worker;self.bearer=bearer.encode();self.slots=threading.BoundedSemaphore(slots)
        super().__init__(("127.0.0.1",port),Handler)
    def process_request(self,request,address):
        if not self.slots.acquire(blocking=False):
            try:request.settimeout(1);request.sendall(b"HTTP/1.0 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
            except OSError:pass
            self.shutdown_request(request);return
        try:super().process_request(request,address)
        except Exception:self.slots.release();raise
    def process_request_thread(self,request,address):
        try:super().process_request_thread(request,address)
        finally:self.slots.release()

class Handler(BaseHTTPRequestHandler):
    protocol_version="HTTP/1.0"
    def setup(self):
        self.request.settimeout(10);super().setup()
    def log_message(self,*args):pass # Never log authentication, query text or cursor.
    def reply(self,status,value):
        body=stable_json(value)
        if len(body)>MAX_RESPONSE:status=413;body=b'{"error":"response_too_large"}'
        self.send_response(status);self.send_header("Content-Type","application/json")
        self.send_header("Content-Length",str(len(body)));self.send_header("Cache-Control","no-store")
        self.send_header("Connection","close");self.end_headers();self.wfile.write(body)
    def authorized(self):
        auth=self.headers.get_all("Authorization") or []
        return len(auth)==1 and hmac.compare_digest(auth[0].encode(),"Bearer ".encode()+self.server.bearer)
    def do_POST(self):
        try:
            if not self.authorized():raise APIError(401,"unauthorized")
            if self.path!="/v1/query":raise APIError(404,"unknown_path")
            if self.headers.get("Transfer-Encoding"):raise APIError(400,"unsupported_transfer_encoding")
            lengths=self.headers.get_all("Content-Length") or []
            if len(lengths)!=1 or re.fullmatch(r"[0-9]{1,5}",lengths[0]) is None:raise APIError(400,"invalid_content_length")
            n=int(lengths[0])
            if n>MAX_BODY:raise APIError(413,"request_too_large")
            if self.headers.get_content_type()!="application/json":raise APIError(415,"unsupported_content_type")
            raw=self.rfile.read(n)
            if len(raw)!=n:raise APIError(400,"incomplete_request")
            def unique(pairs):
                d={}
                for k,v in pairs:
                    require(k not in d,"duplicate JSON key");d[k]=v
                return d
            request=json.loads(raw,object_pairs_hook=unique)
            self.reply(200,self.server.worker.query(request))
        except APIError as e:self.reply(e.status,{"error":e.code})
        except (ValueError,TypeError,KeyError,RecursionError):self.reply(400,{"error":"invalid_request"})
        except TimeoutError:self.reply(503,{"error":"busy"})
        except (BrokenPipeError,ConnectionResetError,TimeoutError):pass
        except Exception:self.reply(500,{"error":"internal_error"})
    def do_GET(self):self.reply(405,{"error":"method_not_allowed"})

def secret_file(p):
    require(p.is_file() and not p.is_symlink() and stat.S_IMODE(p.stat().st_mode)&0o077==0,"credential file must be owner-private")
    value=read(p);b=value["bearer"];k=bytes.fromhex(value["cursor_key"])
    require(len(k)==32 and b!=value["cursor_key"],"separate cursor key required")
    return b,k

def main():
    p=argparse.ArgumentParser();p.add_argument("--generation",type=Path,required=True);p.add_argument("--credentials",type=Path,required=True);p.add_argument("--port",type=int,default=8765);a=p.parse_args()
    bearer,key=secret_file(a.credentials);w=Worker(lambda:load_engine(a.generation,key))
    try:
        with Server(a.port,w,bearer) as server:
            print("ARIA_API_READY "+str(server.server_address[1]),flush=True);server.serve_forever()
    finally:w.close()
if __name__=="__main__":main()
