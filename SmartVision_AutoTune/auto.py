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

def env(threads):
    WORK.mkdir(exist_ok=True,parents=True)
    os.chdir(WORK)
    for key in ("OMP_NUM_THREADS","MKL_NUM_THREADS","OPENBLAS_NUM_THREADS","NUMEXPR_NUM_THREADS"):
        os.environ[key]=str(threads)
    os.environ.update(TOKENIZERS_PARALLELISM="false",HF_HUB_DISABLE_TELEMETRY="1",YOLO_AUTOINSTALL="false",YOLO_CONFIG_DIR=str(WORK/"settings"))
    (WORK/"settings").mkdir(exist_ok=True)
def torch_setup(threads):
    env(threads)
    import torch
    torch.set_num_threads(threads)
    return torch
def yolo(weight):
    from ultralytics import YOLO,settings
    settings.update({k:False for k in ["sync","hub","wandb","comet","clearml","mlflow","dvc","raytune"] if k in settings})
    return YOLO(str(weight))
def ordinary_model():
    m=yolo("yolo26s.pt")
    if [m.names[i] for i in range(len(m.names))]!=COCO:raise ValueError("Unexpected YOLO26s mapping")
    return m
def ordinary(m,im,device,size=640,threshold=.28):
    r=m.predict(source=im,conf=threshold,imgsz=size,device=device,save=False,verbose=False)[0]
    out=[]
    for i,sc,coord in zip(r.boxes.cls.tolist(),r.boxes.conf.tolist(),r.boxes.xyxyn.tolist()):
        b=box(int(i),*coord)
        if b:out.append([b,float(sc)])
    return out
def special_model(device):
    from transformers import AutoProcessor,AutoModelForZeroShotObjectDetection
    p=AutoProcessor.from_pretrained(DINO,trust_remote_code=False,use_fast=False)
    p.image_processor.size={"shortest_edge":512,"longest_edge":896}
    m=AutoModelForZeroShotObjectDetection.from_pretrained(DINO,use_safetensors=True,trust_remote_code=False).to(device).eval()
    return p,m
def special(net,im,device):
    import torch, inspect
    p,m=net
    prompt=". ".join(PHRASES)+"."
    inp=p(images=im,text=prompt,return_tensors="pt").to(device)
    with torch.inference_mode():
        pred=m(**inp)
    f=p.post_process_grounded_object_detection
    key="threshold" if "threshold" in inspect.signature(f).parameters else "box_threshold"
    result=f(pred,input_ids=inp.input_ids,target_sizes=[(im.height,im.width)],text_threshold=.23,**{key:.28})[0]
    labels=result.get("text_labels",result.get("labels",[]))
    out=[]
    for coords,sc,phrase in zip(result["boxes"].tolist(),result["scores"].tolist(),labels):
        if not isinstance(phrase,str):raise ValueError("No DINO text labels returned. Check transformers version.")
        names={PHRASES[t] for t in re.findall("[a-z]+",phrase.lower()) if t in PHRASES}
        if len(names)!=1:continue
        l,t,r,b=coords
        a=box(names.pop(),l/im.width,t/im.height,r/im.width,b/im.height)
        if a:out.append([a,float(sc)])
    return out
def consistent(one,two,minscore):
    other=[([b[0],1-b[1],*b[2:]],s) for b,s in two]
    kept=[]
    for a,sa in sorted(one,key=lambda z:-z[1]):
        matches=[(iou(a,b),j) for j,(b,sb) in enumerate(other) if b[0]==a[0]]
        if not matches:continue
        v,j=max(matches)
        if v<.50: continue
        b,sb=other.pop(j)
        if (sa+sb)/2<minscore:continue
        merged=[a[0]]+[(x+y)/2 for x,y in zip(a[1:],b[1:])]
        if any(iou(merged,e["box"])>.55 and merged[0]==e["box"][0] for e in kept):continue
        kept.append(dict(box=merged,score=round((sa+sb)/2,5),flip_iou=round(v,5)))
    return kept


def cache(tag,r):
    return WORK/"cache"/CACHE_VERSION/tag/(r["sha"]+".json")
def run_teacher(tag,rows,threads,device):
    torch_setup(threads)
    from PIL import Image,ImageOps
    missing=[r for r in rows if not cache(tag,r).exists()]
    print(f"{tag} | {len(missing)} remaining of {len(rows)} | {device} | {threads} CPU threads",flush=True)
    if not missing:return
    load_net,predict,minimum=(ordinary_model,ordinary,.55) if tag=="coco" else (lambda:special_model(device),special,.38)
    net=load_net()
    for count,r in enumerate(missing,1):
        with Image.open(r["image"]) as raw:
            im=ImageOps.exif_transpose(raw).convert("RGB")
        first=predict(net,im,device)
        flipped=predict(net,ImageOps.mirror(im),device)
        kept=consistent(first,flipped,minimum)
        save(cache(tag,r),dict(teacher=tag,input_sha256=r["sha"],accepted=kept,
                               proposals=max(len(first),len(flipped)),rejected=max(len(first),len(flipped))-len(kept),version=CACHE_VERSION))
        if count%5==0 or count==len(missing):print(f"{tag} | {count}/{len(missing)}",flush=True)
    del net
    import gc
    gc.collect()
def verify_image(r):
    from PIL import Image
    with Image.open(r["image"]) as im:
        im.verify()
    return r["sha"]
def run_all(rows,threads,device,workers):
    ctx=mp.get_context("spawn")
    with ProcessPoolExecutor(max_workers=workers,mp_context=ctx) as pool:
        list(pool.map(verify_image,rows,chunksize=6))
    concurrent=workers>=2 and device=="cpu"
    if concurrent:
        n1=max(1,threads//3)
        with ProcessPoolExecutor(max_workers=2,mp_context=ctx) as pool:
            one=pool.submit(run_teacher,"coco",rows,n1,device)
            two=pool.submit(run_teacher,"walk",rows,max(1,threads-n1),device)
            one.result();two.result()
    else:
        for tag in ("coco","walk"):
            with ProcessPoolExecutor(max_workers=1,mp_context=ctx) as pool:
                pool.submit(run_teacher,tag,rows,threads,device).result()

def merge(r,base,walk):
    known=[dict(box=b,source="saved_review") for b in r["human"]]
    labels=known.copy()
    skipped=[]
    for source,candidates in (("coco",base),("walk",walk)):
        for tick in candidates["accepted"]:
            b=tick["box"]; predicted=dict(**tick,source="ai_"+source)
            if r["status"]!="pending" and b[0]<80 and not (
                    r["split"]=="train" and r["human"] and tick["score"]>=.75 and tick["flip_iou"]>=.65
                    and all(iou(x["box"],b)<.15 for x in known)):
                # Keep explicit old-category negatives. Fill only strong, spatially separate gaps in partial positives.
                skipped.append(dict(**predicted,reason="saved_review_has_priority"));continue
            if any((x["box"][0]==b[0] and iou(x['box'],b)>.4) or
                   (x["box"][0]!=b[0] and iou(x['box'],b)>.70) for x in labels):
                skipped.append(dict(**predicted,reason="overlap_or_conflict"));continue
            labels.append(predicted)
    why="use"
    if not labels:
        if r["status"]=="pending":why="unconfirmed_empty"
        elif walk["proposals"]>0:why="uncertain_new_category"
        else:why="saved_empty_original_classes_only"
    return labels,skipped,why

def assemble(rows,run):
    ledger=[];counts=defaultdict(Counter);reason=Counter()
    groups=defaultdict(set); duplicates=set()
    for num,r in enumerate(rows):
        a,b=[load(cache(n,r)) for n in ("coco","walk")]
        if any(z["input_sha256"]!=r["sha"] or z["version"]!=CACHE_VERSION for z in (a,b)):
            raise ValueError("Inconsistent teacher cache")
        labels,skipped,why=merge(r,a,b)
        if r["sha"] in duplicates:why="duplicate_pixels"
        duplicates.add(r["sha"])
        reason[why]+=1
        if why=="use":
            for z in labels:
                name=NAMES[z["box"][0]];counts[r["split"]+"_"+z["source"]][name]+=1
                if r["split"]=="train":groups[name].add(r["group"])
        ledger.append(dict(**r,id=f"f{num:04d}",labels=labels,skipped=skipped,decision=why,
                           flip_or_score_rejections=a["rejected"]+b["rejected"]))
    save(run/"labels.json",ledger)
    details={name:{"training_groups":len(groups[name]),"outcome":("no training examples" if not groups[name] else "AI labels only" if name in ("stairs","door","pole") else "check label source counts")} for name in ("stairs","door","table","pole")}
    save(run/"counts.json",dict(frame_decisions=reason,by_split_and_source=counts,focus=details))
    print("Training examples by independent group:",details,flush=True)
    return ledger
def prepare(ledger,run):
    # Select an internal subset of training groups for checkpoint monitoring.
    # DayPilot validation is scored only after fitting. Test and dark never enter.
    active=[r for r in ledger if r["split"]=="train" and r["decision"]=="use"]
    eligible=sorted(set(r["group"] for r in active))
    if len(eligible)<2:raise ValueError("Fewer than two training groups with usable labels. No fit attempted. See counts.json.")
    group_counts=defaultdict(Counter)
    for r in active:
        for z in r["labels"]:group_counts[r["group"]][z["box"][0]]+=1
    total=sum(group_counts.values(),Counter())
    rnd=random.Random(42);n=max(1,round(.15*len(eligible)))
    pool=[]
    for _ in range(400):
        dev=set(rnd.sample(eligible,n));held=sum((group_counts[g] for g in dev),Counter())
        penalty=sum(1 for k in total if held[k]==total[k])+10*sum(1 for k in (60,80,81,82) if total[k] and held[k]==total[k])
        pool.append((penalty+abs(sum(held.values())/sum(total.values())-.15),dev))
    dev=min(pool,key=lambda x:x[0])[1]
    root=run/"data"
    subset=Counter(); splits={};fit=Counter()
    for r in active:
        part="val" if r["group"] in dev else "train"
        subset[part]+=1;splits[r["id"]]=part
        image=root/"images"/part/(r["id"]+".jpg")
        label=root/"labels"/part/(r["id"]+".txt")
        image.parent.mkdir(exist_ok=True,parents=True);label.parent.mkdir(exist_ok=True,parents=True)
        shutil.copyfile(r['image'],image)
        boxes=[z["box"] for z in r['labels']]
        label.write_text("".join(" ".join(map(str,b))+"\n" for b in boxes),encoding="ascii")
        if part=="train":fit.update(NAMES[b[0]] for b in boxes)
    spec=root/"pilot.yaml"
    spec.write_text("path: "+json.dumps(root.as_posix())+"\ntrain: images/train\nval: images/val\nnames: "+json.dumps(NAMES)+"\n",encoding="utf-8")
    coverage={k:fit[k] for k in ["stairs","door","table","pole"]}
    save(run/"fit.json",dict(split_for_monitoring_only=splits,images=subset,fit_instances=fit,focus_boxes_actually_used=coverage,
                             no_evidence=[k for k,v in coverage.items() if not v]))
    print("Included in actual fit:",coverage," | images:",dict(subset),flush=True)
    return spec
def match_boxes(ref,pred):
    available=set(range(len(pred))); matched=[];misses=[]
    for b in ref:
        compatible=[(iou(b,pred[j]),j) for j in available if pred[j][0]==b[0]]
        overlap,j=max(compatible,default=(0,None))
        if overlap>=.5:
            available.remove(j);matched.append(b)
        else:misses.append(b)
    return matched,misses,[pred[j] for j in sorted(available)]
def evaluate(run,ledger,net,kind,size,device):
    from PIL import Image,ImageOps
    validation=[r for r in ledger if r["split"]=="val" and r["decision"]!="duplicate_pixels"]
    totals=defaultdict(Counter); errors=[];details=[]; byclass=defaultdict(Counter)
    for r in validation:
        with Image.open(r["image"]) as raw:im=ImageOps.exif_transpose(raw).convert("RGB")
        preds=ordinary(net,im,device,size,.25)
        boxes=[x[0] for x in preds]
        details.append({"id":r["id"],"predictions":preds})
        # Separate partial reviewed-reference coverage from agreement with AI boxes.
        for source in ("saved_review","ai_only"):
            refs=[x["box"] for x in r["labels"] if (x["source"]=="saved_review")== (source=="saved_review")]
            if not refs:continue
            hits,missing,_=match_boxes(refs,boxes)
            totals[source].update(dict(matched=len(hits),reference_boxes=len(refs)))
            for b in refs:byclass[source][NAMES[b[0]]+"_references"]+=1
            for b in hits:byclass[source][NAMES[b[0]]+"_matches"]+=1
            for b in missing:errors.append(dict(id=r["id"],reason="reference_box_unmatched",category=NAMES[b[0]],source=source))
    result=dict(scanned_val_frames=len(validation),coverage_counts=totals,per_class=byclass,
                note="Saved labels may be partial. AI agreement is not ground truth. No verified new-class accuracy, false-positive rate or hardware result.")
    save(run/(kind+"_predictions.json"),details)
    save(run/(kind+"_unmatched.json"),errors)
    save(run/(kind+"_coverage.json"),result)
    return result


def fit(ledger,run,spec,opt,device,threads,workers):
    torch=torch_setup(threads)
    import ultralytics,transformers
    net=yolo("yolo26n.pt")
    if [net.names[i] for i in range(len(net.names))]!=COCO:raise ValueError("Original model class mismatch.")
    save(run/"environment.json",dict(torch=str(torch.__version__),ultralytics=ultralytics.__version__,transformers=transformers.__version__,
          base_sha256=sha(WORK/"yolo26n.pt"),device=device,threads=threads,workers_requested=workers,options=vars(opt)))
    print("Fine-tuning separate YOLO26n candidate. Training charts use internal, partly machine-labeled monitoring groups only.",flush=True)
    net.train(data=str(spec),imgsz=opt.size,epochs=opt.epochs,patience=4,freeze=10,batch=opt.batch,
              device=device,workers=min(2,workers),project=str(run),name="candidate",cache=False,
              optimizer="AdamW",lr0=.001,seed=42,amp=device=="cuda",mosaic=0.0,mixup=0.0,
              fliplr=.5,plots=True,save=True,save_period=-1)
    best=Path(net.trainer.best)
    if not best.is_file():raise RuntimeError("Training did not produce best.pt")
    print("Saved candidate:",best,flush=True)
    trained=yolo(best)
    if [trained.names[i] for i in range(len(trained.names))]!=NAMES:
        raise ValueError("Candidate label map differs from the recorded taxonomy.")
    comp={"model":str(best),"sha256":sha(best),"classes":NAMES,
          "warning":"83 outputs require a compatible decoder and labels. This is a local research checkpoint only.",
          "fit":load(run/"fit.json"),"confidence":.25,"match_iou":.50}
    save(run/"checkpoint.json",comp)
    comp['baseline']=evaluate(run,ledger,yolo("yolo26n.pt"),"baseline",opt.size,device)
    comp['candidate']=evaluate(run,ledger,trained,"candidate",opt.size,device)
    save(run/"comparison.json",comp)
    focus=comp['fit']['focus_boxes_actually_used']
    table=["# SmartVision automatic pilot","","Candidate weights are experimental. The original app assets were not edited.",
           "", "## Training boxes", "", "| Class | Used in fit |","|---|---:|"]
    for k,v in focus.items():table.append(f"| {k} | {v} |")
    table+=["","## Matched validation boxes", "", "| Detector | Saved review boxes | AI agreement only |","|---|---:|---:|"]
    for label in ("baseline","candidate"):
        def fmt(source):
            x=comp[label]["coverage_counts"].get(source,{})
            return f"{x['matched']}/{x['reference_boxes']}" if x.get("reference_boxes") else "Unmeasured"
        table.append(f"| {label} | {fmt('saved_review')} | {fmt('ai_only')} |")
    table+=["","Saved boxes can be incomplete. These counts do not establish precision or accuracy. The original model has no stairs, door or pole class. The table category now also includes desks. Consecutive frames may show the same object. No hardware, distance or speech was evaluated.","","See fit.json for training counts and the two unmatched JSON files for disagreements."]
    (run/"RESULTS.md").write_text("\n".join(table)+"\n",encoding="utf-8")
    print("\n".join(table),flush=True)

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--audit",action="store_true")
    p.add_argument("--labels-only",action="store_true")
    p.add_argument("--pilot",default=str(PILOT))
    p.add_argument("--threads",type=int,default=min(6,os.cpu_count() or 2))
    p.add_argument("--workers",type=int,choices=[1,2],default=2)
    p.add_argument("--epochs",type=int,default=12)
    p.add_argument("--size",type=int,default=416)
    p.add_argument("--batch",type=int,default=4)
    p.add_argument("--cpu",action="store_true")
    opt=p.parse_args()
    if min(opt.epochs,opt.threads,opt.batch,opt.size)<1 or opt.size%32:raise ValueError("Choose positive parameters and an image size divisible by 32")
    root=Path(opt.pilot).resolve()
    run=WORK/"runs"/(time.strftime("%y%m%d_%H%M%S")+"_"+uuid.uuid4().hex[:5])
    run.mkdir(parents=True)
    print("Run directory:",run,flush=True)
    save(WORK/"latest_run.json",{"folder":str(run)})
    rows,audit=inspect_manifest(root)
    save(run/"audit.json",audit)
    print(json.dumps(audit,indent=2),flush=True)
    if audit["review_queue"]!=190:print("Count differs from 190. See split and excluded counts. Only eligible files are used.")
    if opt.audit:return
    threads=min(opt.threads,os.cpu_count() or 2)
    torch=torch_setup(threads)
    import psutil
    device="cuda" if not opt.cpu and torch.cuda.is_available() else "cpu"
    workers=opt.workers
    if threads<3 or psutil.virtual_memory().available<5.5*(1024**3):workers=1
    print("Detector processes:",workers if device=="cpu" else 1,"| device:",device,"| training thread budget:",threads,flush=True)
    print("Existing boxes have priority. New boxes are machine proposals.",flush=True)
    run_all(rows,threads,device,workers)
    if inspect_manifest(root)!=(rows,audit):
        raise RuntimeError("Source data changed during annotation. Run again. The image cache can be reused.")
    ledger=assemble(rows,run)
    if opt.labels_only:return
    spec=prepare(ledger,run)
    fit(ledger,run,spec,opt,device,threads,workers)
    print("Complete:",run/"RESULTS.md",flush=True)
if __name__=="__main__":
    mp.freeze_support()
    try:main()
    except Exception:
        text=traceback.format_exc()
        print(text,flush=True)
        WORK.mkdir(exist_ok=True)
        (WORK/"last_error.txt").write_text(text,encoding="utf-8")
        print("Stopped. See local/last_error.txt. Re-run with --workers 1 --batch 2 if short on memory.")
        sys.exit(1)

