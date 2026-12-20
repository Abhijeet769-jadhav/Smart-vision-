import os, time, math, csv, shutil, uuid, sys
from collections import Counter
from pilot_reader import HERE,PILOT,WORK,COCO,inspect_manifest,sha,save,iou,match_boxes,box
old=HERE.parent/'SmartVision_AutoTune'/'local'
bad='72ad86d8bf7cf2d234bedb23147fa5c3782fe788317ef19f72076210eb781ac2'
prompts=['stairs','staircase','door','pole','utility pole','table','desk','person','car','motorcycle','truck','bus','bicycle','chair']
names=COCO+['stairs','door','pole']
mapping=[80,80,81,82,82,60,60,0,2,3,7,5,1,56]
def archive():
    rejected=old/'runs'/'261220_200303_db8e9'/'candidate'/'weights'/'best.pt'
    dst=WORK/'archive'/('rejected-'+bad+'.disabled')
    if rejected.is_file():
        if rejected.is_symlink() or sha(rejected)!=bad or dst.exists():
            return 'Checkpoint differs or archive exists. Skipped move. Excluded from both pipelines.'
        dst.parent.mkdir(parents=True,exist_ok=True)
        rejected.rename(dst)
        return 'Archived '+str(dst)
    return 'Already archived' if dst.exists() and sha(dst)==bad else 'Checkpoint absent at reported path. Excluded from both pipelines.'
def predict(model,im,ids,threshold):
    t=time.perf_counter()
    res=model.predict(im,imgsz=416,device='cpu',conf=threshold,verbose=False,save=False)[0]
    out=[]
    for i,score,xy in zip(res.boxes.cls.tolist(),res.boxes.conf.tolist(),res.boxes.xyxyn.tolist()):
        b=box(ids[int(i)],*xy)
        if b: out.append((b,score))
    return out,round((time.perf_counter()-t)*1000,2)
def combine(base,extra):
    result=base.copy()
    for b,s in sorted(extra,key=lambda p:-p[1]):
        if any(iou(b,c)>=(.4 if b[0]==c[0] else .75) for c,_ in result):continue
        result.append((b,s))
    return result
def main():
    rows,audit=inspect_manifest(PILOT)
    print(audit)
    if not any(r['split']=='val' for r in rows):raise ValueError('No validation images')
    WORK.mkdir(exist_ok=True)
    os.chdir(WORK)
    os.environ['YOLO_CONFIG_DIR']=str(WORK/'settings')
    (WORK/'settings').mkdir(exist_ok=True)
    status=archive()
    print(status)
    out=WORK/(time.strftime('%Y%m%d_%H%M%S')+'_'+uuid.uuid4().hex[:5])
    out.mkdir()
    save(out/'audit.json',dict(audit,checkpoint=status))
    import torch,ultralytics
    from PIL import Image,ImageOps,ImageDraw
    from ultralytics import YOLO,YOLOE,settings
    torch.set_num_threads(min(6,os.cpu_count() or 1))
    settings.update({'sync':False})
    baseline=old/'yolo26n.pt'
    if not baseline.is_file():raise FileNotFoundError('Locate the original AutoTune yolo26n.pt at '+str(baseline))
    digest=sha(baseline)
    if digest==bad:raise ValueError('Rejected weights in baseline location')
    base=YOLO(str(baseline))
    if [base.names[i] for i in range(len(base.names))]!=COCO:raise ValueError('Unexpected baseline class order')
    weight=WORK/'yoloe-26n-seg.pt'
    extra=YOLOE(weight.name)
    extra.set_classes(prompts)
    if [extra.names[i] for i in range(len(extra.names))]!=prompts:raise ValueError('Unexpected prompt order')
    save(out/'config.json',dict(version=ultralytics.__version__,torch=str(torch.__version__),baseline=digest,yoloe=sha(weight),prompts=prompts,ids=mapping,names=names,thresholds=[.25,.35],size=416))
    refs=Counter();hits=[Counter(),Counter()];added=Counter();times=[[],[]]
    (out/'preview').mkdir()
    for n,r in enumerate(rows,1):
        with Image.open(r['image']) as src:im=ImageOps.exif_transpose(src).convert('RGB')
        a,t=predict(base,im,range(80),.25)
        e,u=predict(extra,im,mapping,.35)
        b=combine(a,e)
        new=b[len(a):]
        if n>1:times[0].append(t);times[1].append(t+u)
        if r['split']=='val':
            refs.update(x[0] for x in r['human'])
            for cnt,det in zip(hits,[a,b]):
                matches,_,_=match_boxes(r['human'],[x for x,_ in det])
                cnt.update(x[0] for x in matches)
            added.update(x[0] for x,_ in new)
            draw=ImageDraw.Draw(im)
            for j,((i,x,y,w,h),s) in enumerate(b):
                color='cyan' if j<len(a) else 'orange'
                l=(x-w/2)*im.width;top=(y-h/2)*im.height
                draw.rectangle([l,top,l+w*im.width,top+h*im.height],outline=color,width=2)
                draw.text((l,top),f'{names[i]} {s:.2f}',fill=color,stroke_width=1,stroke_fill='black')
            im.save(out/'preview'/f'{n:03}.jpg',quality=90)
        save(out/'frames'/f'{n:03}.json',dict(key=r['key'],split=r['split'],baseline=a,yoloe=e,combined=b,baseline_ms=t,yoloe_ms=u))
        if n%5==0 or n==len(rows):print(n,'/',len(rows),flush=True)
    if sha(baseline)!=digest or inspect_manifest(PILOT)!=(rows,audit):raise RuntimeError('Inputs changed during comparison')
    def p95(v):return round(sorted(v)[math.ceil(len(v)*.95)-1],1) if v else None
    lines=['# DayPilot comparison','',status,'',f'Validation boxes from saved reviews: {sum(refs.values())}. Baseline matched {sum(hits[0].values())}. Dual matched {sum(hits[1].values())}.',
           f'Desktop CPU p95 milliseconds excluding first pair, disk, drawing and merging: baseline {p95(times[0])}, both sequentially {p95(times[1])}.',
           '', '| Category | Saved boxes | Baseline matches | Dual matches | Added predictions |','|---|---:|---:|---:|---:|']
    for i in sorted(set(refs)|set(added)|{60,80,81,82}):
        lines.append(f'| {names[i]} | {refs[i]} | {hits[0][i] if refs[i] else "unmeasured"} | {hits[1][i] if refs[i] else "unmeasured"} | {added[i]} |')
    lines+=['','Only saved validation annotations are references. Same class and IoU >= 0.50. Preserving all baseline boxes favors coverage. Extra predictions may be wrong. Partial labels cannot establish precision or overall improvement. No physical guidance or Android speed was assessed. Cyan shows baseline, orange shows additions.']
    (out/'RESULTS.md').write_text('\n'.join(lines),encoding='utf8')
    print('\n'.join(lines),out)
if __name__=='__main__':main()
