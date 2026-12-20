"""Offline test on synthetic images and simulated detections. No external model files used."""
import json, tempfile, multiprocessing, shutil
from pathlib import Path
from concurrent.futures import ProcessPoolExecutor
from PIL import Image
import auto as a


def check():
    with tempfile.TemporaryDirectory() as tmp:
        top=Path(tmp)
        a.WORK=top/"output"
        src=top/"pilot"
        run=a.WORK/"trial"
        clips={}; keys=[]
        for i in range(190):
            s="train" if i<146 else "val"
            g=s+str(i%12)
            k=g+"/f%05d"%i
            keys.append(k)
            clips.setdefault(g,dict(frames=[],split=s,group=g,scene="day"))["frames"].append(k)
            f=src/"frames"/(k+".jpg")
            f.parent.mkdir(parents=True,exist_ok=True)
            im=Image.new("RGB",(64,40),(40+i%180,i,125))
            im.putpixel((i%64,i%40),(255,0,0))
            im.save(f,quality=100,subsampling=0)
        for s in ("dark","test"):
            clips[s]=dict(frames=["inaccessible_file"],split=s,group=s,scene=s)
        a.save(src/"pilot.json",dict(locked=True,clips=clips))
        human=[0,.15,.3,.2,.5]
        for i,status,boxes in [(0,"reviewed",[human]),(1,"reviewed",[]),(146,"reviewed",[human])]:
            a.save(src/"review"/(keys[i]+".json"),dict(status=status,boxes=boxes))
        before={f:a.sha(f) for f in src.rglob('*') if f.is_file()}
        rows,log=a.inspect_manifest(src)
        assert log["eligible"]=={"train":146,"val":44} and log["review_queue"]==190
        assert len({r["sha"] for r in rows})==190
        assert log["skipped"]=={"test":1,"dark":1}
        assert log["saved_review_files"]==3
        with ProcessPoolExecutor(max_workers=2,mp_context=multiprocessing.get_context("spawn")) as pool:
            assert list(pool.map(a.verify_image,rows,chunksize=6))==[r["sha"] for r in rows]
        print("PASS | 190 synthetic images, two spawned workers, 146 train + 44 validation, sealed groups unread")
        def detect(cls,x):
            return a.consistent([([cls,x,.5,.12,.25],.91)],[([cls,1-x,.5,.12,.25],.89)],.55)
        assert not a.consistent([([80,.1,.5,.1,.1],.9)],[([80,.1,.5,.1,.1],.9)],.5)
        assert not a.consistent([([80,.1,.5,.1,.1],.9)],[([81,.9,.5,.1,.1],.9)],.5)
        for r in rows:
            for tag,boxes in [("coco",detect(60,.40)),("walk",detect(80,.57)+detect(81,.73)+detect(82,.89))]:
                if r["key"]==keys[3]:boxes=[]
                a.save(a.cache(tag,r),dict(input_sha256=r["sha"],version=a.CACHE_VERSION,teacher=tag,
                                             accepted=boxes,rejected=0,proposals=len(boxes)))
        ledger=a.assemble(rows,run)
        by={r["key"]:r for r in ledger}
        assert by[keys[3]]["decision"]=="unconfirmed_empty"
        assert by[keys[0]]["labels"][0]["source"]=="saved_review"
        assert {x["box"][0] for x in by[keys[0]]["labels"]}=={0,60,80,81,82}
        assert {x["box"][0] for x in by[keys[1]]["labels"]}=={80,81,82}
        assert {x["box"][0] for x in by[keys[146]]["labels"]}=={0,80,81,82}
        assert len(a.match_boxes([human,human],[human])[0])==1
        assert len(a.NAMES)==83 and a.NAMES[60]=="table"
        spec=a.prepare(ledger,run)
        assert spec.is_file()
        fitted=a.load(run/"fit.json")
        assert all(fitted["focus_boxes_actually_used"].values())
        assigned=fitted["split_for_monitoring_only"]
        parts={}
        for r in ledger:
            if r["id"] in assigned:
                assert r["split"]=="train" and r["decision"]=="use"
                assert parts.setdefault(r["group"],assigned[r["id"]])==assigned[r["id"]]
        assert len(assigned)==145
        assert before=={f:a.sha(f) for f in src.rglob("*") if f.is_file()}
        print("PASS | flip agreement, manual precedence, machine labels, empty-frame quarantine, group isolation, unchanged inputs")
        a.save(src/"review"/(keys[4]+".json"),dict(status="exclude",boxes=[]))
        assert a.inspect_manifest(src)[1]["skipped"]["user_excluded"]==1
        shutil.copyfile(src/"frames"/(keys[0]+".jpg"),src/"frames"/(keys[-1]+".jpg"))
        try:a.inspect_manifest(src)
        except ValueError as e:assert "Identical image" in str(e)
        else:raise AssertionError("Failed to block duplicated image across splits")
        print("PASS | user exclusions and duplicate leakage guard. No real training or accuracy measured.")


if __name__=="__main__":
    multiprocessing.freeze_support()
    check()
