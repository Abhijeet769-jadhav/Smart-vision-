"""SmartVision automatic annotation and offline fine-tuning. Run from the sibling folder."""
from pathlib import Path
import argparse, json, sys, os, shutil, hashlib, re, multiprocessing as mp
from collections import Counter, defaultdict
from concurrent.futures import ProcessPoolExecutor
import traceback, random, uuid, math, time

HERE = Path(__file__).resolve().parent
WORK = HERE/'local'
PILOT = HERE.parent/'SmartVision_DayPilot'/'local'
COCO = "person|bicycle|car|motorcycle|airplane|bus|train|truck|boat|traffic light|fire hydrant|stop sign|parking meter|bench|bird|cat|dog|horse|sheep|cow|elephant|bear|zebra|giraffe|backpack|umbrella|handbag|tie|suitcase|frisbee|skis|snowboard|sports ball|kite|baseball bat|baseball glove|skateboard|surfboard|tennis racket|bottle|wine glass|cup|fork|knife|spoon|bowl|banana|apple|sandwich|orange|broccoli|carrot|hot dog|pizza|donut|cake|chair|couch|potted plant|bed|dining table|toilet|tv|laptop|mouse|remote|keyboard|cell phone|microwave|oven|toaster|sink|refrigerator|book|clock|vase|scissors|teddy bear|hair drier|toothbrush".split("|")
NAMES = COCO[:]+["stairs","door","pole"]
NAMES[60]="table"
DINO="IDEA-Research/grounding-dino-tiny"
PHRASES={"stairs":80,"staircase":80,"door":81,"table":60,"desk":60,"pole":82}
CACHE_VERSION="v1-512-640"
assert len(COCO)==80 and COCO[60]=="dining table"

def load(p):
    return json.loads(p.read_text(encoding="utf-8-sig"))
def save(p,x):
    p.parent.mkdir(parents=True,exist_ok=True)
    t=p.with_suffix('.'+uuid.uuid4().hex+'.tmp')
    t.write_text(json.dumps(x,ensure_ascii=False,indent=2,allow_nan=False),encoding="utf-8")
    t.replace(p)
def sha(p):
    h=hashlib.sha256()
    with p.open('rb') as f:
        for b in iter(lambda:f.read(2**20),b''):h.update(b)
    return h.hexdigest()
def subpath(base, name):
    p=(base/name).resolve()
    if not p.is_relative_to(base.resolve()):raise ValueError("Invalid path in manifest")
    return p
def box(i,l,t,r,b):
    if not all(math.isfinite(x) for x in (l,t,r,b)):return None
    l,t,r,b=max(0,l),max(0,t),min(1,r),min(1,b)
    if r<=l or b<=t:return None
    return [int(i),(l+r)/2,(t+b)/2,r-l,b-t]
def corners(a):
    _,x,y,w,h=a
    return x-w/2,y-h/2,x+w/2,y+h/2
def iou(a,b):
    l,t,r,u=corners(a);ll,tt,rr,uu=corners(b)
    z=max(0,min(r,rr)-max(l,ll))*max(0,min(u,uu)-max(t,tt))
    return z/max(1e-10,a[3]*a[4]+b[3]*b[4]-z)
def manual_box(b):
    if not isinstance(b,list) or len(b)!=5 or b[0] not in range(80):raise ValueError("Unrecognized reviewed box. Expected [COCO id, cx, cy, w, h].")
    l,t,r,u=corners(b)
    if min(l,t)<-.001 or max(r,u)>1.001 or not box(b[0],l,t,r,u):raise ValueError("Invalid normalized review coordinates.")
    return box(b[0],l,t,r,u)
def find_file(d,key,suffix):
    p=subpath(d,key+suffix)
    if p.is_file():return p
    return subpath(d,key.replace("/","_")+suffix)
def inspect_manifest(root):
    path=root/"pilot.json"
    if not path.is_file():raise ValueError("Cannot find "+str(path)+". Put SmartVision_AutoTune beside your existing SmartVision_DayPilot folder.")
    data=load(path)
    if not data.get("locked",data.get("frozen",False)) or not isinstance(data.get("clips"),dict):
        raise ValueError("Expected a frozen DayPilot manifest. See AGENT.md for adapting a local fork. Do not reshuffle clips.")
    rows=[];seen={};groups={};ignored=Counter();keys=set();found_reviews=set()
    review_dirs=[root/n for n in ["review","reviews"] if (root/n).is_dir()]
    for h,c in data["clips"].items():
        s=c["split"];g=str(c.get("group") or h).strip().casefold()
        if not g or groups.setdefault(g,s)!=s or (str(c.get("scene","")).lower()=="dark" and s!="dark"):
            raise ValueError("Group leakage or dark split conflict for "+g)
        if s not in ("train","val"):
            ignored[s]+=len(c["frames"]);continue
        for raw in c["frames"]:
            k=str(raw).replace("\\","/")
            if k in keys: raise ValueError("Repeated frame key "+k)
            keys.add(k)
            image=find_file(root/"frames",k,".jpg")
            if not image.is_file():raise ValueError("Missing frame "+str(image))
            reviews=[find_file(d,k,".json") for d in review_dirs]
            reviews=[p for p in reviews if p.is_file()]
            if len(reviews)>1:raise ValueError("Ambiguous saved reviews "+k)
            a=load(reviews[0]) if reviews else {}
            if isinstance(a,dict) and a.get("boxes") and a.get("status","pending")=="pending":
                raise ValueError("Found partially saved boxes without a review state. Adapt their status reader in the add-on first.")
            if reviews:found_reviews.add(reviews[0].resolve())
            status=a.get("status","pending")
            if status in ("excluded","exclude"):ignored["user_excluded"]+=1;continue
            if status not in ("pending","reviewed","approved","accepted"):
                raise ValueError("Unknown review status for "+k+": "+str(status))
            if reviews and "boxes" not in a:raise ValueError("Missing boxes field in saved review "+k)
            human=[manual_box(b) for b in a.get("boxes",[])] if status!="pending" else []
            digest=sha(image)
            if seen.setdefault(digest,s)!=s:raise ValueError("Identical image in training and validation.")
            rows.append(dict(key=k,group=g,split=s,image=str(image),sha=digest,status=status,human=human,
                             review_sha=sha(reviews[0]) if reviews else None))
    if not found_reviews and any(list(d.rglob("*.json")) for d in review_dirs):
        raise ValueError("Saved annotations do not match DayPilot keys. Adapt the reader without changing originals.")
    if not found_reviews and not review_dirs:
        raise ValueError("Could not locate the DayPilot review folder. Preserve your existing reviews and adapt the local reader as described in AGENT.md.")
    if not rows or not any(x['split']=='train' for x in rows):raise ValueError("No training frames")
    rows.sort(key=lambda row: row["status"]=="pending")
    return rows,dict(manifest_sha256=sha(path),review_queue=len(keys),skipped=ignored,eligible=Counter(x["split"] for x in rows),
                     saved_review_files=len(found_reviews),review_status=Counter(x["status"] for x in rows))

def match_boxes(ref,pred):
    available=set(range(len(pred))); matched=[];misses=[]
    for b in ref:
        compatible=[(iou(b,pred[j]),j) for j in available if pred[j][0]==b[0]]
        overlap,j=max(compatible,default=(0,None))
        if overlap>=.5:
            available.remove(j);matched.append(b)
        else:misses.append(b)
    return matched,misses,[pred[j] for j in sorted(available)]
