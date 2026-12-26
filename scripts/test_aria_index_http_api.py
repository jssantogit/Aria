import json,threading,unittest
from urllib.request import Request,urlopen
from urllib.error import HTTPError
from uuid import UUID
from aria_index_http_api import QueryEngine,Worker,Server,Cursor
from test_aria_index_global_catalog_query import GlobalCatalogTest
from test_aria_index_title_lookup import TitleLookupTest
TOKEN="x"*43
KEY=b"k"*32
def engine():
    g=GlobalCatalogTest();g.setUp();t=TitleLookupTest();t.setUp()
    return QueryEngine(dict(bank=g.db,lookup=t.db),g.m,KEY)
class HTTPTest(unittest.TestCase):
    def setUp(self):
        self.w=Worker(engine);self.s=Server(0,self.w,TOKEN);self.t=threading.Thread(target=self.s.serve_forever);self.t.start()
    def tearDown(self):
        self.s.shutdown();self.t.join();self.s.server_close();self.w.close()
    def request(self,d,token=TOKEN,path="/v1/query"):
        body=json.dumps(d).encode()
        q=Request("http://127.0.0.1:"+str(self.s.server_port)+path,data=body,headers={"Authorization":"Bearer "+token,"Content-Type":"application/json"})
        try:
            with urlopen(q,timeout=10) as r:return r.status,json.load(r)
        except HTTPError as e:return e.code,json.load(e)
    def test_catalog_grid_exhausts_without_duplicates(self):
        req=dict(op="catalog",section="recordings",limit=4)
        res=[]
        while True:
            status,p=self.request(req);self.assertEqual(status,200,p);res+=p["rows"]
            if p["next"] is None:break
            req["cursor"]=p["next"]
        self.assertEqual(len(res),22);self.assertEqual(len({r["identity"]["id"] for r in res}),22)
    def test_cursor_scope_and_stale(self):
        _,p=self.request(dict(op="catalog",section="recordings",limit=1))
        cursor=p["next"]
        self.assertEqual(self.request(dict(op="catalog",section="videos",cursor=cursor))[0],400)
        self.assertEqual(self.request(dict(op="catalog",section="recordings",cursor=cursor+"A"))[0],400)
        stale=Cursor(KEY).encode(dict(generation="old",scope={},cursor={}))
        self.assertEqual(self.request(dict(op="catalog",section="recordings",cursor=stale)),(409,{"error":"stale_generation"}))
    def test_title_prefix_and_native_identity(self):
        a=str(UUID(int=101));ids=[]
        for title in ("Get Up","NewJeans NewJeans Get Up"):
            s,p=self.request(dict(op="artist_title",artist_mbid=a,title=title));self.assertEqual(s,200,p)
            ids.append({x["identity"]["id"] for x in p["rows"]})
        self.assertEqual(ids[0],ids[1]);self.assertEqual(len(ids[0]),2)
        s,p=self.request(dict(op="catalog",section="discogs_titles",limit=2));self.assertEqual(s,200,p)
        s,q=self.request(dict(op="entity",identity=p["rows"][0]["identity"]));self.assertEqual(s,200,q);self.assertEqual(q["item"],p["rows"][0])
    def test_auth_and_input_validation(self):
        self.assertEqual(self.request(dict(op="health"),"wrong")[0],401)
        self.assertEqual(self.request(dict(op="health"),path="/other")[0],404)
        self.assertEqual(self.request(dict(op="catalog",section="recordings",limit=101))[0],400)
        self.assertEqual(self.request(dict(op="sql",query="SELECT 1"))[0],404)
        self.assertEqual(self.request(dict(op="catalog",section="recordings",query="DROP TABLE"))[0],400)
        self.assertEqual(self.request(dict(op="catalog",section="x"*17000))[0],413)
if __name__=="__main__":unittest.main()
