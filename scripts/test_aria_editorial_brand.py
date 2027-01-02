"""Regression for the one approved signature across editorial render paths."""
import unittest
from pathlib import Path
from xml.etree import ElementTree as ET
from PIL import Image, ImageChops
import aria_editorial_cover_v2 as v2
import aria_editorial_cover_v3 as v3
import aria_editorial_cover_v5 as v5
import aria_editorial_diversity_pilot as diversity
import aria_editorial_style_expansion as expansion

SVG="{http://www.w3.org/2000/svg}"

class EditorialBrandTest(unittest.TestCase):
    def test_canonical_source_and_ink(self):
        mark=ET.parse(v2.BRAND/"aria-mark.svg").getroot().find(SVG+"path").get("d")
        for filename,(source,old,new) in v2.BRAND_SOURCES.items():
            with self.subTest(filename=filename):
                raw=v2.brand_bytes(filename)
                node=ET.fromstring(raw)
                paths=node.findall(SVG+"path")
                self.assertEqual(len(paths),4)
                self.assertEqual(paths[0].get("d"),mark)
                self.assertEqual(node.get("fill"),new.decode().split('"')[1])
                self.assertEqual(v2.hash256((v2.BRAND/source).read_bytes()),v2.BRAND_SOURCE_SHA256[source])
                self.assertEqual(v2.brand_proof(filename,raw)["brand_revision"],"grafite-1.0")

    def assert_stamp(self,render,background,width):
        base=Image.new("RGB",(1024,1024),background)
        canvas=base.copy()
        a=render(canvas)
        name=Path(a["svg"]).name
        self.assertEqual(name,"aria-lockup-light.svg" if background=="#080808" else "aria-lockup-black.svg")
        self.assertEqual(a["sha256"],v2.hash256(v2.brand_bytes(name)))
        self.assertEqual(a["brand_revision"],v2.BRAND_REVISION)
        self.assertGreaterEqual(a["contrast"],4.5)
        x,y,r,b=a["bounds"]
        self.assertEqual(r-x,round(1024*width))
        self.assertTrue(0<=x<r<=1024 and 0<=y<b<=1024)
        delta=ImageChops.difference(base,canvas).getbbox()
        self.assertIsNotNone(delta)
        u,v,w,z=delta
        self.assertTrue(x<=u<w<=r and y<=v<z<=b)
        again=base.copy()
        self.assertEqual(render(again),a)
        self.assertIsNone(ImageChops.difference(canvas,again).getbbox())

    def test_all_render_paths(self):
        for render,width in [(v2.logo,.21),(v3.mark,.15),(v5.mark,.15),(diversity.mark,.15),(expansion.mark,.15)]:
            for bg in ("#080808","#FAFAFA"):
                with self.subTest(render=render.__module__,bg=bg):
                    self.assert_stamp(render,bg,width)

    def test_soca_deliberate_bottom_left(self):
        im=Image.new("RGB",(1024,1024),"#FAFAFA")
        a=expansion.mark(im,"soca")
        self.assertEqual(a["placement"],"bottom_left_deliberate")
        self.assertEqual(a["svg"],"aria-lockup-black.svg")
        self.assertEqual(a["brand_revision"],v2.BRAND_REVISION)
        self.assertGreaterEqual(a["contrast"],4.5)
        self.assertGreater(a["bounds"][1],800)

if __name__=="__main__": unittest.main()
