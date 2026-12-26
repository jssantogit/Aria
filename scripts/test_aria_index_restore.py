import json,shutil,sqlite3,tempfile,unittest,zipfile
from pathlib import Path
from aria_source_index import digest
from aria_index_query_bank import start,ALL_COMPONENTS
from aria_index_restore import extract_exact,verify_sums,restore

def zipfiles(path,folder,names):
    with zipfile.ZipFile(path,"w",zipfile.ZIP_DEFLATED) as z:
        for n in names:z.write(folder/n,n)
def sumfiles(folder,names):
    (folder/"SHA256SUMS").write_text("".join(digest(folder/n)+"  "+n+"\n" for n in names))
class RestoreTest(unittest.TestCase):
    def setUp(self):
        self.t=tempfile.TemporaryDirectory();self.root=Path(self.t.name)
    def tearDown(self):self.t.cleanup()
    def test_unsafe_zip_and_wrong_sums(self):
        z=self.root/"bad.zip"
        with zipfile.ZipFile(z,"w") as f:f.writestr("../escape","bad")
        with self.assertRaises(ValueError):extract_exact(z,self.root/"out",{"manifest.json"})
        self.assertFalse((self.root/"escape").exists())
        folder=self.root/"sums";folder.mkdir();(folder/"a").write_text("hello")
        sumfiles(folder,["a"]);verify_sums(folder,{"a"})
        (folder/"a").write_text("changed")
        with self.assertRaises(ValueError):verify_sums(folder,{"a"})
    def build_fixture(self):
        root=self.root/"source";root.mkdir();manifests={};snap="20261216-002810";mb="1"*64
        for k,(filename,scope) in ALL_COMPONENTS.items():
            f=root/k;f.mkdir()
            with sqlite3.connect(f/filename) as db:db.execute("CREATE TABLE fixture(id INTEGER)")
            manifests[k]=dict(scope=scope,database_sha256=digest(f/filename))
        manifests["base"].update(scope="unified_musicbrainz_discogs_metadata_candidate_not_production",musicbrainz_source_sha256=mb,musicbrainz_snapshot=snap)
        manifests["bank"].update(base_sha256=mb,snapshot=snap,inference_sha256=manifests["inf"]["database_sha256"])
        manifests["mbctx"].update(base_sha256=mb,snapshot=snap,bank_sha256=manifests["bank"]["database_sha256"])
        manifests["graph"].update(base_sha256=manifests["base"]["database_sha256"])
        manifests["dcctx"].update(base_sha256=manifests["base"]["database_sha256"],graph_sha256=manifests["graph"]["database_sha256"],bank_sha256=manifests["bank"]["database_sha256"],snapshot=snap)
        manifests["inf"].update(base_sha256=mb,snapshot=snap)
        for k in ("aliases","plan"):manifests[k].update(source_database_sha256=mb,snapshot=snap)
        manifests["acoustic"].update(source_snapshot="20220623",license="CC0")
        manifests["editions"].update(source_database_sha256=mb,snapshot=snap,edition_snapshot="20261226-002605",core_sha256="f"*64)
        paths={};pins={}
        def pack(k,folder,names):
            sumfiles(folder,names);z=self.root/(k+".zip");zipfiles(z,folder,[*names,"SHA256SUMS"])
            i=len(paths)+1;paths[i]=z
            return dict(run=i,head="a"*40,artifact_id=i,zip_sha256=digest(z))
        for k,m in manifests.items():
            folder=root/k;(folder/"manifest.json").write_text(json.dumps(m));pins[k]=pack(k,folder,[ALL_COMPONENTS[k][0],"manifest.json"])
        db,m=start(root,complete=True);db.close()
        f=root/"full";f.mkdir();full=dict(m,scope="ten_component_logical_source_package_proof_not_deployed",artifact_pins=pins)
        (f/"full-proof.json").write_text(json.dumps(full));(f/"receipt-pins.json").write_text("{}")
        proofpins={"full":pack("full",f,["full-proof.json","receipt-pins.json"])}
        g=root/"global";g.mkdir()
        checks={k:dict(deep_tail_exhausted=True,first_rows=200,source_rows=10) for k in ("recordings","videos","artists","release_groups","discogs_artists","discogs_releases","discogs_titles","official_editions")}
        glob=dict(scope="global_native_catalog_access_proof_not_deployed",generation=m["generation"],components={k:m["components"][k] for k in ("base","editions")},
          full_package_proof_sha256=digest(f/"full-proof.json"),checks=checks)
        (g/"global-catalog-proof.json").write_text(json.dumps(glob));proofpins["global"]=pack("global",g,["global-catalog-proof.json"])
        l=root/"lookup";l.mkdir()
        with sqlite3.connect(l/"title-lookup.sqlite") as db:db.execute("CREATE TABLE fixture(id INTEGER)")
        lm=dict(scope="exact_title_credit_candidate_lookup_not_identity_grant",generation=m["generation"],full_package_proof_sha256=digest(f/"full-proof.json"),
          database_sha256=digest(l/"title-lookup.sqlite"),counts={"recording_search":20,"artist_search":10,"credit_search":5})
        (l/"manifest.json").write_text(json.dumps(lm))
        lp=dict(scope="title_lookup_real_source_candidate_proof_not_identity_grant",generation=m["generation"],lookup_manifest_sha256=digest(l/"manifest.json"),counts=lm["counts"])
        (l/"proof.json").write_text(json.dumps(lp));proofpins["lookup"]=pack("lookup",l,["title-lookup.sqlite","manifest.json","proof.json"])
        return pins,proofpins,paths,m["generation"]
    def test_atomic_restore_and_no_overwrite(self):
        pins,pp,paths,generation=self.build_fixture()
        def down(pin,dest):shutil.copyfile(paths[pin["artifact_id"]],dest)
        root=self.root/"restore";r=restore(root,pins,pp,down)
        self.assertEqual(r["generation"],generation);self.assertFalse(r["activated"])
        target=root/generation;self.assertTrue((target/"restore-receipt.json").is_file())
        self.assertFalse((root/"active").exists());self.assertTrue((target/"title-lookup"/"title-lookup.sqlite").is_file())
        with self.assertRaises(ValueError):restore(root,pins,pp,down)
        self.assertEqual(list(root.iterdir()),[target])
    def test_failed_restore_never_creates_generation(self):
        pins,pp,paths,_=self.build_fixture()
        def down(pin,dest):
            shutil.copyfile(paths[pin["artifact_id"]],dest)
            if pin["artifact_id"]==pins["base"]["artifact_id"]:
                with dest.open("ab") as f:f.write(b"corrupt")
        root=self.root/"restore"
        with self.assertRaises(ValueError):restore(root,pins,pp,down)
        self.assertEqual(list(root.iterdir()),[])
    def test_lookup_wrong_generation_rejected(self):
        pins,pp,paths,_=self.build_fixture()
        folder=self.root/"source"/"lookup";m=json.loads((folder/"manifest.json").read_text());m["generation"]="0"*64
        (folder/"manifest.json").write_text(json.dumps(m))
        sumfiles(folder,["title-lookup.sqlite","manifest.json","proof.json"])
        archive=paths[pp["lookup"]["artifact_id"]]
        zipfiles(archive,folder,["title-lookup.sqlite","manifest.json","proof.json","SHA256SUMS"])
        pp["lookup"]["zip_sha256"]=digest(archive)
        def down(pin,dest):shutil.copyfile(paths[pin["artifact_id"]],dest)
        root=self.root/"restore"
        with self.assertRaises(ValueError):restore(root,pins,pp,down)
        self.assertEqual(list(root.iterdir()),[])
if __name__=="__main__":unittest.main()
