"""SmartVision local pilot. Python 3.10+. Run beside a videos folder."""
import argparse, os, hashlib, json, math, secrets, shutil, subprocess, sys, time
import random, re, uuid, webbrowser
from collections import Counter, defaultdict
from pathlib import Path
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse

BASE = Path(__file__).resolve().parent
ROOT = BASE.parent
SOURCE = ROOT / "videos"
WORK = BASE / "local"
STATE = WORK / "pilot.json"
FRAMES = WORK / "frames"
REVIEW = WORK / "review"
DRAFT = WORK / "suggestions"
NAMES = "person|bicycle|car|motorcycle|airplane|bus|train|truck|boat|traffic light|fire hydrant|stop sign|parking meter|bench|bird|cat|dog|horse|sheep|cow|elephant|bear|zebra|giraffe|backpack|umbrella|handbag|tie|suitcase|frisbee|skis|snowboard|sports ball|kite|baseball bat|baseball glove|skateboard|surfboard|tennis racket|bottle|wine glass|cup|fork|knife|spoon|bowl|banana|apple|sandwich|orange|broccoli|carrot|hot dog|pizza|donut|cake|chair|couch|potted plant|bed|dining table|toilet|tv|laptop|mouse|remote|keyboard|cell phone|microwave|oven|toaster|sink|refrigerator|book|clock|vase|scissors|teddy bear|hair drier|toothbrush".split("|")
FORMATS = set("mp4 mov mkv avi m4v webm 3gp mts m2ts mpg mpeg ts 3g2 flv wmv hevc".split())
def save(path, value):
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name+'.'+uuid.uuid4().hex+'.tmp')
    tmp.write_text(json.dumps(value,indent=2,ensure_ascii=False,allow_nan=False),encoding="utf-8")
    tmp.replace(path)
def read(path, default=None):
    return json.loads(path.read_text(encoding='utf-8')) if path.exists() else default
def digest(path):
    h=hashlib.sha256()
    with path.open('rb') as f:
        for b in iter(lambda:f.read(2**20),b''): h.update(b)
    return h.hexdigest()
def decoder():
    exe=shutil.which("ffmpeg")
    if exe: return exe
    import imageio_ffmpeg
    return imageio_ffmpeg.get_ffmpeg_exe()

def scan():
    old=read(STATE,{})
    if old.get("locked"):
        print("Reopening the frozen pilot. Later videos do not change its split.")
        return old
    if not SOURCE.is_dir():
        raise SystemExit("Folder missing: "+str(SOURCE)+"\nExtract SmartVision_DayPilot directly beside videos.")
    exe=decoder()
    FRAMES.mkdir(parents=True,exist_ok=True)
    files=sorted(p for p in SOURCE.rglob("*") if p.is_file() and p.suffix.lower()[1:] in FORMATS and not p.name.startswith("._"))
    print("Found",len(files),"video files under",SOURCE,flush=True)
    clips={}; errors=[]; duplicates=[]
    for n,p in enumerate(files,1):
        rel=p.relative_to(SOURCE).as_posix()
        print(f"{n}/{len(files)}  {rel}",flush=True)
        try:
            h=digest(p)
            if h in clips:
                duplicates.append([rel,clips[h]["name"]]);continue
            folder=FRAMES/h
            rec=read(folder/"index.json")
            if not rec or not rec["frames"] or not all((FRAMES/(i+".jpg")).is_file() for i in rec["frames"]):
                folder.mkdir(exist_ok=True)
                for f in folder.glob("f*.jpg"): f.unlink()
                # Sample by media time, preserve aspect ratio, use FFmpeg autorotation.
                vf=r"setpts=PTS-STARTPTS,select=isnan(prev_selected_t)+gte(t-prev_selected_t\,3),scale=w=min(1280\,iw):h=min(1280\,ih):force_original_aspect_ratio=decrease:force_divisible_by=2,showinfo"
                cmd=[exe,"-nostdin","-hide_banner","-nostats","-y","-i",str(p),"-map","0:v:0","-an","-sn","-vf",vf,"-vsync","vfr","-q:v","2",str(folder/"f%05d.jpg")]
                run=subprocess.run(cmd,stdout=subprocess.DEVNULL,stderr=subprocess.PIPE,encoding="utf-8",errors="replace")
                log=run.stderr
                frames=[h+"/"+f.stem for f in sorted(folder.glob("f*.jpg"))]
                pts=[float(v) for v in re.findall(r'pts_time:\s*([0-9.eE+-]+)',log)]
                if run.returncode or not frames or len(frames)!=len(pts):
                    raise ValueError("Decode or timestamp mismatch. "+log[-500:])
                stream=next((v.strip() for v in log.splitlines() if "Video:" in v),"unknown")
                dm=re.search(r"Duration:\s*(\d+):(\d+):([\d.]+)",log)
                duration=round(int(dm[1])*3600+int(dm[2])*60+float(dm[3]),3) if dm else None
                rec=dict(frames=frames,seconds=pts,source_stream=stream,duration_s=duration)
                save(folder/"index.json",rec)
            prev=old.get("clips",{}).get(h,{})
            clips[h]=dict(**rec,name=rel,group=prev.get("group",h[:8]),scene=prev.get("scene","outdoor"))
        except (ValueError,OSError) as exc:
            errors.append([rel,str(exc)])
    data=dict(clips=clips,errors=errors,duplicates=duplicates,locked=False)
    save(STATE,data)
    print(len(clips),"usable clips,",len(errors),"errors,",len(duplicates),"exact duplicates.")
    if not clips: raise SystemExit("No usable videos. See "+str(STATE))
    return data
def group_split(clips):
    groups=defaultdict(list)
    for h,c in clips.items(): groups[c["group"].strip().casefold()].append(h)
    sets={}
    for g,ids in groups.items():
        if any(clips[i]["scene"]=="dark" for i in ids): sets[g]="dark"
    active=[g for g in groups if g not in sets]
    if len(active)<3: raise ValueError("Need 3 independent non-dark groups to separate training, validation and test.")
    sizes={g:len(groups[g]) for g in active}
    indoor={g:sum(clips[i]["scene"]=="indoor" for i in groups[g]) for g in active}
    total=sum(sizes.values()); ni=sum(indoor.values())
    rnd=random.Random(42);best=None
    for _ in range(2500):
        rnd.shuffle(active)
        a=rnd.randint(1,len(active)-2); b=rnd.randint(a+1,len(active)-1)
        choices=[active[:a],active[a:b],active[b:]]
        score=0
        for sub,ratio in zip(choices,[.6,.2,.2]):
            n=sum(sizes[g] for g in sub); di=sum(indoor[g] for g in sub)
            score+=abs(n-ratio*total)+.7*abs(di-ratio*ni)
            if sum(x>0 for x in indoor.values())>=3 and not di: score+=2
        if best is None or score<best[0]: best=(score,choices)
    for split,sub in zip(["train","val","test"],best[1]):
        for g in sub: sets[g]=split
    return {h:sets[c["group"].strip().casefold()] for h,c in clips.items()}
def frame_set(data):
    return {key:c['split'] for c in data["clips"].values() if c.get('split') in ('train','val') for key in c['frames']}
def checked_boxes(boxes):
    if not isinstance(boxes,list): raise ValueError("Missing box list.")
    for b in boxes:
        if not isinstance(b,list) or len(b)!=5 or type(b[0])!=int or b[0] not in range(len(NAMES)):
            raise ValueError("Invalid class.")
        _,x,y,w,h=b
        if not all(isinstance(f,(float,int)) and math.isfinite(f) for f in b[1:]) or min(w,h)<=0 or min(x-w/2,y-h/2)<-1e-6 or max(x+w/2,y+h/2)>1.000001:
            raise ValueError("Invalid box position.")
    return boxes
def locked():
    data=read(STATE,{})
    if not data.get("locked"): raise SystemExit("Open 01 and confirm recording groups first.")
    seen={}
    for h,c in data["clips"].items():
        g=c['group'].strip().casefold()
        if c["split"]!=seen.setdefault(g,c["split"]) or (c["scene"]=="dark" and c["split"]!="dark"):
            raise SystemExit("Split conflict. Investigate the manifest.")
    return data

def serve():
    data=scan()
    token=secrets.token_hex(20)
    class Handler(BaseHTTPRequestHandler):
        def log_message(self,*args): pass
        def send_content(self,obj,typ="application/json",status=200):
            if typ=="application/json": obj=json.dumps(obj).encode()
            self.send_response(status)
            self.send_header("Content-Type",typ)
            self.send_header("Cache-Control","no-store")
            self.send_header("Referrer-Policy","no-referrer")
            self.send_header("Content-Length",str(len(obj)))
            self.end_headers();self.wfile.write(obj)
        def api(self,method):
            prefix="/"+token+"/"
            if self.headers.get("Host")!=host or not self.path.startswith(prefix): self.send_error(404);return
            q=urlparse(self.path).path[len(prefix):]
            try:
                if method=="GET":
                    if not q: return self.send_content((BASE/"desk.html").read_bytes(),"text/html; charset=utf-8")
                    if q=="state":
                        visible=[dict(id=h,**c) for h,c in data["clips"].items()]
                        todo=frame_set(data)
                        done=[i for i in todo if (REVIEW/(i+".json")).exists()]
                        return self.send_content(dict(locked=data["locked"],clips=visible,names=NAMES,done=done,errors=data["errors"],duplicates=data["duplicates"]))
                    k=q.split("/",1)[-1]
                    if data["locked"]: allowed=frame_set(data)
                    else: allowed={c["frames"][len(c["frames"])//2] for c in data["clips"].values()}
                    if k not in allowed: raise ValueError("Frame unavailable.")
                    if q.startswith("image/"): return self.send_content((FRAMES/(k+".jpg")).read_bytes(),"image/jpeg")
                    if q.startswith("label/") and data["locked"]:
                        value=read(REVIEW/(k+".json"))
                        if not value:
                            value=dict(boxes=read(DRAFT/(k+".json"),[]) if allowed[k]=="train" else [],status="pending")
                        return self.send_content(value)
                elif method=="POST":
                    if self.headers.get("Origin")!="http://"+host: raise ValueError("Only local desk writes allowed.")
                    size=int(self.headers["Content-Length"])
                    if not 0<size<2000000: raise ValueError("Invalid request size.")
                    obj=json.loads(self.rfile.read(size))
                    if q in ("preview","freeze") and not data["locked"]:
                        clips={h:dict(c) for h,c in data["clips"].items()}
                        for h,c in clips.items():
                            row=obj[h]
                            if not row["group"].strip() or row["scene"] not in ("outdoor","indoor","dark"):
                                raise ValueError("Check the group names and lighting tags.")
                            c.update(group=row["group"].strip(),scene=row["scene"])
                        plan=group_split(clips)
                        data["clips"]=clips
                        if q=="freeze":
                            for h,c in clips.items(): c["split"]=plan[h]
                            data["locked"]=True
                        save(STATE,data)
                        return self.send_content(plan)
                    if q=="review" and data["locked"]:
                        k=obj["key"]
                        if k not in frame_set(data) or obj['status'] not in ('reviewed','exclude'): raise ValueError("Invalid review.")
                        checked_boxes(obj["boxes"])
                        save(REVIEW/(k+".json"),dict(status=obj['status'],boxes=obj["boxes"],note=str(obj.get("note",""))[:500]))
                        return self.send_content(dict(ok=True))
                raise ValueError("Unknown request.")
            except (ValueError,TypeError,KeyError,OSError) as exc:
                self.send_content(dict(error=str(exc)),status=400)
        def do_GET(self): self.api("GET")
        def do_POST(self): self.api("POST")
    with ThreadingHTTPServer(("127.0.0.1",0), Handler) as http:
        host="127.0.0.1:"+str(http.server_port)
        url="http://"+host+"/"+token+"/"
        print("Open",url,"\nKeep this window open. Ctrl+C to stop.",flush=True)
        webbrowser.open(url)
        try:http.serve_forever()
        except KeyboardInterrupt: pass

def model():
    (WORK/"settings").mkdir(exist_ok=True)
    os.environ["YOLO_CONFIG_DIR"]=str(WORK/"settings")
    os.environ["YOLO_AUTOINSTALL"]="false"
    os.chdir(WORK)
    from ultralytics import YOLO,settings
    keys=("sync","hub","wandb","comet","clearml","mlflow","dvc","raytune")
    settings.update({k:False for k in keys if k in settings})
    m=YOLO("yolo26n.pt")
    if [m.names[i] for i in range(len(m.names))]!=NAMES:
        raise SystemExit("Unexpected class mapping. Check yolo26n.pt.")
    return m
def suggest():
    data=locked()
    net=model()
    for k,split in frame_set(data).items():
        if split!="train" or (REVIEW/(k+".json")).exists() or (DRAFT/(k+".json")).exists(): continue
        r=net.predict(str(FRAMES/(k+".jpg")),imgsz=640,conf=.25,verbose=False,save=False)[0]
        boxes=[[int(c),*b] for c,b in zip(r.boxes.cls.tolist(),r.boxes.xywhn.tolist())]
        save(DRAFT/(k+".json"),checked_boxes(boxes))
        print(k[:8],k[-6:],len(boxes),"proposals",flush=True)
    print("Refresh the desk. Review every proposal and add omissions. Validation is manual.")
def prepare(data):
    valid={}; ignored=[]; todo=frame_set(data)
    for k,split in todo.items():
        a=read(REVIEW/(k+".json"))
        if a and a.get("status")=="reviewed":valid[k]=(split,checked_boxes(a["boxes"]))
        elif a and a.get("status")=="exclude": ignored.append(k)
    if len(valid)+len(ignored)!=len(todo):
        raise SystemExit(f"{len(todo)-len(valid)-len(ignored)} pending frames. Finish review in 01. Unreviewed frames cannot train.")
    for part in ["train","val"]:
        if not any(boxes for sp,boxes in valid.values() if sp==part):
            raise SystemExit(f"Need positive labels in {part}.")
    run=WORK/"runs"/(time.strftime("%Y%m%d_%H%M%S")+"_"+uuid.uuid4().hex[:6])
    run.mkdir(parents=True)
    root=run/"dataset"
    checks={};counts=defaultdict(Counter); packed=Counter()
    for k,(split,boxes) in valid.items():
        src=FRAMES/(k+".jpg"); imagehash=digest(src)
        if checks.setdefault(imagehash,split)!=split: raise SystemExit("Identical frame across train and validation. Recheck groups.")
        name=k.replace("/","_")
        dest=root/"images"/split/(name+".jpg"); label=root/"labels"/split/(name+".txt")
        dest.parent.mkdir(parents=True,exist_ok=True);label.parent.mkdir(parents=True,exist_ok=True)
        shutil.copyfile(src,dest)
        label.write_text("".join(" ".join(map(str,b))+"\n" for b in boxes),encoding="utf-8")
        counts[split].update(NAMES[b[0]] for b in boxes);packed[split]+=1
    spec=root/"day.yaml"
    spec.write_text("path: "+json.dumps(root.as_posix())+"\ntrain: images/train\nval: images/val\nnames: "+json.dumps(NAMES)+"\n",encoding="utf-8")
    save(run/"counts.json",dict(images=packed,instances=counts,excluded=ignored,manifest_sha256=digest(STATE)))
    return run,spec
def train(args):
    if args.epochs<1 or args.batch<1 or args.size<32 or args.size%32:raise SystemExit("Use positive epochs and batch, and a size divisible by 32.")
    run,spec=prepare(locked())
    print("Dataset prepared at",spec,flush=True)
    if args.prepare_only: return
    base=model()
    import ultralytics,torch
    from ultralytics import YOLO
    version=dict(ultralytics=ultralytics.__version__,torch=str(torch.__version__),python=sys.version,weights=digest(WORK/"yolo26n.pt"))
    save(run/"environment.json",version)
    opts=dict(data=str(spec),imgsz=args.size,batch=args.batch,workers=0,project=str(run),device=0 if torch.cuda.is_available() else "cpu",plots=True)
    def score(net,name):
        out=net.val(**opts,split="val",name=name)
        values={str(k):float(v) if math.isfinite(float(v)) else None for k,v in out.results_dict.items()}
        save(run/(name+".json"),values)
        return values
    original=score(base,"baseline")
    net=YOLO("yolo26n.pt")
    net.train(**opts,epochs=args.epochs,patience=5,seed=42,freeze=10,lr0=.001,optimizer="AdamW",mosaic=0.0,fliplr=0.0,cache=False,amp=False,name="day_candidate")
    best=Path(net.trainer.best)
    if not best.is_file(): raise SystemExit("No best checkpoint produced.")
    tuned=score(YOLO(str(best)),"candidate")
    summary=dict(scope="Phone validation frames only. No sealed test or live glasses evaluation.",baseline=original,candidate=tuned,best_path=str(best),best_sha256=digest(best))
    save(run/"comparison.json",summary)
    print(json.dumps(summary,indent=2),"\nSaved to",run)
if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("command",choices=["desk","suggest","train"])
    p.add_argument("--size",type=int,default=416)
    p.add_argument("--epochs",type=int,default=20)
    p.add_argument("--batch",type=int,default=4)
    p.add_argument("--prepare-only",action="store_true")
    a=p.parse_args()
    if a.command=="desk": serve()
    elif a.command=="suggest": suggest()
    else: train(a)

