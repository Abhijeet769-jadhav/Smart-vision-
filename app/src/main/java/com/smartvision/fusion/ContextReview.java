package com.smartvision.fusion;

import com.smartvision.fusion.WalkingFusion.Decision;
import com.smartvision.fusion.WalkingFusion.Motion;
import com.smartvision.fusion.WalkingFusion.Risk;
import com.smartvision.fusion.WalkingFusion.Scan;
import com.smartvision.fusion.WalkingFusion.State;
import java.util.*;

/**
 * Silent companion to WalkingFusion. Call downstream of the live decision.
 * No TTS, network, frame processing, steering or changes to the incoming decision.
 * Input lengths are millimetres in a calibrated wearer-relative travel frame.
 */
public final class ContextReview {
    public enum Action { KEEP, CRITICAL_FIRST, WOULD_QUIET_SIDE, WOULD_FLAG_APPROACH, WOULD_FLAG_CROSSING }
    public enum Trend { UNKNOWN, APPROACHING, STEADY, RECEDING }
    public enum Path { UNKNOWN, IN_PATH, ENTERING, OUTSIDE }
    public static final class Limits {
        public final long maxAgeMs, maxSkewMs, maxGapMs, minSpanMs, horizonMs;
        public final int halfPathMm, cautionMm, rangeNoiseMm, lateralNoiseMm;
        public Limits(long maxAgeMs, long maxSkewMs, long maxGapMs, long minSpanMs, long horizonMs,
                      int halfPathMm, int cautionMm, int rangeNoiseMm, int lateralNoiseMm) {
            if(maxAgeMs<=0 || maxSkewMs<0 || maxGapMs<=0 || minSpanMs<=0 ||
                    horizonMs<=0 || halfPathMm<=0 || cautionMm<=0 || rangeNoiseMm<=0 ||
                    lateralNoiseMm<=0 || minSpanMs>4.0*maxGapMs)
                throw new IllegalArgumentException("Missing or inconsistent measured limits");
            this.maxAgeMs=maxAgeMs; this.maxSkewMs=maxSkewMs; this.maxGapMs=maxGapMs;
            this.minSpanMs=minSpanMs; this.horizonMs=horizonMs; this.halfPathMm=halfPathMm;
            this.cautionMm=cautionMm; this.rangeNoiseMm=rangeNoiseMm; this.lateralNoiseMm=lateralNoiseMm;
        }
    }
    /** A verified track at one fresh scan. verified is false if any timing, depth,
     * status, geometry, association or identity check failed. Lateral edges include
     * width/uncertainty. canQuiet is only for an explicitly optional side notice. */
    public static final class Track {
        public final long id;
        public final int zone, forwardMm, leftMm, rightMm;
        public final boolean verified, canQuiet;
        public Track(long id, int zone, int forwardMm, int leftMm, int rightMm,
                     boolean verified, boolean canQuiet) {
            this.id=id; this.zone=zone; this.forwardMm=forwardMm;
            this.leftMm=leftMm; this.rightMm=rightMm;
            this.verified=verified; this.canQuiet=canQuiet;
        }
        double center() { return ((double)leftMm+rightMm)*0.5; }
    }
    /** Times are monotonic Android times. Direction of travel must be independently
     * established. A level head and the middle of the camera are insufficient.
     * Change basisId on re-calibration, heading discontinuity or tracker restart. */
    public static final class Frame {
        public final long boot, seq, cameraMs, basisId;
        public final boolean travelFrameTrusted;
        private final Track[] tracks;
        public Frame(long boot,long seq,long cameraMs,long basisId,boolean travelFrameTrusted,Track... tracks) {
            this.boot=boot; this.seq=seq; this.cameraMs=cameraMs; this.basisId=basisId;
            this.travelFrameTrusted=travelFrameTrusted;
            this.tracks=tracks==null ? new Track[0] : tracks.clone();
        }
    }
    public static final class Finding {
        public final long trackId;
        public final int zone, samples;
        public final Trend trend;
        public final Path path;
        public final Action action;
        public final String reason;
        public final double closingMmPerSecond;
        private Finding(Track t,int samples,Trend trend,Path path,Action action,String reason,double speed) {
            trackId=t.id; zone=t.zone; this.samples=samples; this.trend=trend;
            this.path=path; this.action=action; this.reason=reason; closingMmPerSecond=speed;
        }
    }
    public static final class Review {
        public final Action proposal;
        public final String reason;
        public final List<Finding> findings;
        private Review(Action proposal,String reason,List<Finding> list) {
            this.proposal=proposal; this.reason=reason;
            this.findings=Collections.unmodifiableList(new ArrayList<>(list));
        }
    }
    private static final class Point {
        final long time;
        final Track t;
        Point(long time,Track t) { this.time=time; this.t=t; }
    }
    private final Limits c;
    private final Map<Long,ArrayList<Point>> history=new HashMap<>();
    private long boot=-1, basis=-1, prevCamera=-1, prevScan=-1, prevSeq=-1;
    private boolean stopped;
    public ContextReview(Limits limits) { c=Objects.requireNonNull(limits); }
    public synchronized void reset() {
        history.clear(); boot=basis=prevCamera=prevScan=prevSeq=-1;
    }
    public synchronized void stop() { reset(); stopped=true; }
    private static Review keep(String reason) {
        return new Review(Action.KEEP,reason,Collections.<Finding>emptyList());
    }
    private Review forget(String reason) { reset(); return keep(reason); }

    /** Use a single serial consumer. No repeated detector or ToF observations count.
     * readyMs = HTTP response time. nowMs includes time waiting in the review queue. */
    public synchronized Review observe(Decision d,Scan s,long requestMs,long readyMs,long nowMs,Frame frame) {
        if(stopped) return keep("STOPPED");
        if(d==null) return forget("NO_DECISION");
        if(d.state==State.STOPPED) { stop(); return keep("STOPPED"); }
        if(d.state==State.UNAVAILABLE) return forget("NO_VERIFIED_RANGE");
        if(d.state==State.WAITING) return keep("NO_UPDATE");
        if(d.state==State.DUPLICATE) {
            if(d.motion!=Motion.STABLE) reset();
            return keep("NO_NEW_SCAN");
        }
        if(d.risk==Risk.CRITICAL) {
            reset();
            return new Review(Action.CRITICAL_FIRST,"EXISTING_CRITICAL",Collections.<Finding>emptyList());
        }
        if(d.state==State.LEGACY_UNVERIFIED) return forget("NO_VERIFIED_RANGE");
        if(d.motion!=Motion.STABLE || frame==null || !frame.travelFrameTrusted || frame.basisId<0)
            return forget("MOTION_OR_PATH_UNCERTAIN");
        if(s==null || s.legacy || s.boot!=frame.boot || s.sequence!=frame.seq || s.ageMs<0 ||
            requestMs<0 || readyMs<requestMs || nowMs<readyMs || frame.cameraMs<0 ||
            frame.cameraMs>nowMs || s.ageMs>requestMs) return forget("UNPAIRED_SAMPLE");
        long lo=requestMs-s.ageMs, hi=readyMs-s.ageMs;
        long scan=lo+(hi-lo)/2;
        if(nowMs-lo>=c.maxAgeMs || nowMs-frame.cameraMs>=c.maxAgeMs ||
           Math.max(Math.abs(frame.cameraMs-lo),Math.abs(frame.cameraMs-hi))>c.maxSkewMs)
            return forget("STALE_OR_SKEWED");
        if(boot!=s.boot || basis!=frame.basisId) reset();
        if(prevSeq>=0) {
            long delta=(s.sequence-prevSeq)&0xffffffffL;
            if(delta==0 || delta>=0x80000000L || scan<=prevScan || frame.cameraMs<=prevCamera)
                return keep("NO_NEW_PAIR");
            if(scan-prevScan>c.maxGapMs || frame.cameraMs-prevCamera>c.maxGapMs) reset();
        }
        boot=s.boot; basis=frame.basisId; prevCamera=frame.cameraMs; prevScan=scan; prevSeq=s.sequence;
        if(frame.tracks.length>64) return forget("TOO_MANY_TRACKS");
        Set<Long> ids=new HashSet<>();
        boolean[] used=new boolean[64];
        for(Track t:frame.tracks) {
            if(t==null || t.id<0 || t.zone<0 || t.zone>=64 || !ids.add(t.id) || used[t.zone])
                return forget("AMBIGUOUS_ASSOCIATION");
            used[t.zone]=true;
        }
        history.keySet().retainAll(ids);
        List<Finding> findings=new ArrayList<>();
        boolean uncertain=d.state!=State.ACTIVE;
        for(Track t:frame.tracks) {
            if(!t.verified || t.forwardMm<=0 || t.rightMm<t.leftMm) {
                history.remove(t.id); uncertain=true;
                findings.add(unknown(t,0,"UNTRUSTED_TRACK"));
                continue;
            }
            ArrayList<Point> h=history.get(t.id);
            if(h==null) { h=new ArrayList<>(5); history.put(t.id,h); }
            if(h.size()==5) h.remove(0);
            h.add(new Point(scan,t));
            Finding f=analyse(t,h);
            if(f.trend==Trend.UNKNOWN || f.path==Path.UNKNOWN) uncertain=true;
            findings.add(f);
        }
        Finding flag=null;
        for(Finding f:findings) {
            if(f.action==Action.WOULD_FLAG_CROSSING) { flag=f; break; }
            if(f.action==Action.WOULD_FLAG_APPROACH) flag=f;
        }
        if(flag!=null) return new Review(flag.action,flag.reason,findings);
        // Only propose quiet for a lone, optional low-priority advisory.
        // An obstruction warning, missing coverage or another track vetoes quiet.
        if(!uncertain && findings.size()==1 && d.risk==Risk.AWARENESS && d.alert==null &&
            d.zone==findings.get(0).zone && findings.get(0).action==Action.WOULD_QUIET_SIDE)
            return new Review(Action.WOULD_QUIET_SIDE,"OPTIONAL_SIDE_ONLY",findings);
        return new Review(Action.KEEP,uncertain ? "INSUFFICIENT_EVIDENCE" : "KEEP_BASELINE",findings);
    }
    private static Finding unknown(Track t,int samples,String reason) {
        return new Finding(t,samples,Trend.UNKNOWN,Path.UNKNOWN,Action.KEEP,reason,Double.NaN);
    }

    /**
     * Silent legacy-firmware observation path using Android-side monotonic receive times
     * and Android-side response sequence (frame.seq). Hardware timestamps and ST target_status
     * are NOT fabricated. Outputs carry explicit LEGACY_LOW_CONFIDENCE uncertainty, and
     * WOULD_QUIET_SIDE is strictly vetoed without verified hardware target_status.
     */
    public synchronized Review observeLegacy(Decision d,Scan s,long requestMs,long readyMs,long nowMs,Frame frame) {
        if(stopped) return keep("STOPPED");
        if(d==null) return forget("NO_DECISION");
        if(d.state==State.STOPPED) { stop(); return keep("STOPPED"); }
        if(d.state==State.UNAVAILABLE) return forget("NO_VERIFIED_RANGE");
        if(d.state==State.WAITING) return keep("NO_UPDATE");
        if(d.state==State.DUPLICATE) {
            if(d.motion!=Motion.STABLE) reset();
            return keep("NO_NEW_SCAN");
        }
        if(d.risk==Risk.CRITICAL) {
            reset();
            return new Review(Action.CRITICAL_FIRST,"EXISTING_CRITICAL",Collections.<Finding>emptyList());
        }
        if(s==null || !s.legacy) return observe(d,s,requestMs,readyMs,nowMs,frame);
        if(d.motion==Motion.MOVING || frame==null || !frame.travelFrameTrusted || frame.basisId<0 || frame.seq<0)
            return forget("LEGACY_LOW_CONFIDENCE:MOTION_OR_PATH_UNCERTAIN");
        if(requestMs<0 || readyMs<requestMs || nowMs<readyMs || frame.cameraMs<0 || frame.cameraMs>nowMs)
            return forget("LEGACY_LOW_CONFIDENCE:UNPAIRED_SAMPLE");
        long scan=requestMs+(readyMs-requestMs)/2;
        if(nowMs-requestMs>=c.maxAgeMs || nowMs-frame.cameraMs>=c.maxAgeMs ||
           Math.max(Math.abs(frame.cameraMs-requestMs),Math.abs(frame.cameraMs-readyMs))>c.maxSkewMs)
            return forget("LEGACY_LOW_CONFIDENCE:STALE_OR_SKEWED");
        if(basis!=frame.basisId || boot!=-2L) reset();
        if(prevSeq>=0) {
            if(frame.seq<=prevSeq || scan<=prevScan || frame.cameraMs<=prevCamera)
                return keep("LEGACY_LOW_CONFIDENCE:NO_NEW_PAIR");
            if(scan-prevScan>c.maxGapMs || frame.cameraMs-prevCamera>c.maxGapMs) reset();
        }
        boot=-2L; basis=frame.basisId; prevCamera=frame.cameraMs; prevScan=scan; prevSeq=frame.seq;
        if(frame.tracks.length>64) return forget("LEGACY_LOW_CONFIDENCE:TOO_MANY_TRACKS");
        Set<Long> ids=new HashSet<>();
        boolean[] used=new boolean[64];
        for(Track t:frame.tracks) {
            if(t==null || t.id<0 || t.zone<0 || t.zone>=64 || !ids.add(t.id) || used[t.zone])
                return forget("LEGACY_LOW_CONFIDENCE:AMBIGUOUS_ASSOCIATION");
            used[t.zone]=true;
        }
        history.keySet().retainAll(ids);
        List<Finding> findings=new ArrayList<>();
        for(Track t:frame.tracks) {
            if(!t.verified || t.forwardMm<=0 || t.rightMm<t.leftMm) {
                history.remove(t.id);
                findings.add(unknown(t,0,"LEGACY_LOW_CONFIDENCE:UNTRUSTED_TRACK"));
                continue;
            }
            ArrayList<Point> h=history.get(t.id);
            if(h==null) { h=new ArrayList<>(5); history.put(t.id,h); }
            if(h.size()==5) h.remove(0);
            h.add(new Point(scan,t));
            Finding raw=analyse(t,h);
            // Without ST target_status, never propose quieting an obstacle advisory.
            Action act=raw.action==Action.WOULD_QUIET_SIDE ? Action.KEEP : raw.action;
            String reason=raw.action==Action.WOULD_QUIET_SIDE
                    ? "LEGACY_LOW_CONFIDENCE:NO_QUIET_WITHOUT_STATUS"
                    : "LEGACY_LOW_CONFIDENCE:"+raw.reason;
            findings.add(new Finding(t,raw.samples,raw.trend,raw.path,act,reason,raw.closingMmPerSecond));
        }
        Finding flag=null;
        for(Finding f:findings) {
            if(f.action==Action.WOULD_FLAG_CROSSING) { flag=f; break; }
            if(f.action==Action.WOULD_FLAG_APPROACH) flag=f;
        }
        if(flag!=null) return new Review(flag.action,flag.reason,findings);
        return new Review(Action.KEEP,"LEGACY_LOW_CONFIDENCE:KEEP_BASELINE",findings);
    }

    /** Median pairwise velocity over up to five unique observations. */
    private static double slope(List<Point> h,boolean lateral) {
        int n=h.size(), k=0;
        double[] slopes=new double[n*(n-1)/2];
        for(int i=0;i<n;i++) for(int j=i+1;j<n;j++) {
            Point a=h.get(i), b=h.get(j);
            double diff=lateral ? b.t.center()-a.t.center() : (double)b.t.forwardMm-a.t.forwardMm;
            slopes[k++]=1000.0*diff/(b.time-a.time);
        }
        Arrays.sort(slopes);
        return (slopes[(k-1)/2]+slopes[k/2])*0.5;
    }
    private Finding analyse(Track t,List<Point> h) {
        int n=h.size();
        long span=h.get(n-1).time-h.get(0).time;
        if(n<3 || span<c.minSpanMs) return unknown(t,n,"COLLECTING_HISTORY");
        double vx=slope(h,true), vz=slope(h,false);
        double close=-vz;
        // Reject jumps and direction reversals instead of extrapolating through them.
        for(Point p:h) {
            double dt=(h.get(n-1).time-p.time)*0.001;
            if(Math.abs(p.t.forwardMm-(t.forwardMm-vz*dt))>c.rangeNoiseMm ||
                Math.abs(p.t.center()-(t.center()-vx*dt))>c.lateralNoiseMm)
                return unknown(t,n,"INCONSISTENT_TRACK");
        }
        double change=close*span*0.001;
        Trend trend=change>c.rangeNoiseMm ? Trend.APPROACHING :
            change< -c.rangeNoiseMm ? Trend.RECEDING : Trend.STEADY;
        double margin=(double)c.halfPathMm+c.lateralNoiseMm;
        double time=c.horizonMs*0.001;
        boolean inside=t.leftMm<=margin && t.rightMm>=-margin;
        double entry=0, exit=time;
        if(vx==0) {
            if(!inside) entry=Double.POSITIVE_INFINITY;
        } else {
            double first=(-margin-t.rightMm)/vx, last=(margin-t.leftMm)/vx;
            entry=Math.max(0,Math.min(first,last)); exit=Math.min(time,Math.max(first,last));
        }
        boolean intersects=entry<=exit;
        Path path=inside ? Path.IN_PATH : intersects ? Path.ENTERING : Path.OUTSIDE;
        boolean nearDuringOverlap=intersects &&
            Math.min(t.forwardMm+vz*entry,t.forwardMm+vz*exit)<=(double)c.cautionMm+c.rangeNoiseMm &&
            Math.max(t.forwardMm+vz*entry,t.forwardMm+vz*exit)>0;
        Action act=Action.KEEP; String reason="NO_ADDITIONAL_CUE";
        if(path==Path.ENTERING && Math.abs(vx*span*0.001)<=c.lateralNoiseMm)
            return unknown(t,n,"LATERAL_CHANGE_WITHIN_NOISE");
        if(path==Path.ENTERING && nearDuringOverlap) {
            act=Action.WOULD_FLAG_CROSSING; reason="PREDICTED_PATH_OVERLAP";
        } else if(inside && trend==Trend.APPROACHING && nearDuringOverlap) {
            act=Action.WOULD_FLAG_APPROACH; reason="CLOSING_IN_PATH";
        } else if(t.canQuiet && path==Path.OUTSIDE && trend!=Trend.APPROACHING &&
                  Math.abs(vx*span*0.001)<=c.lateralNoiseMm) {
            act=Action.WOULD_QUIET_SIDE; reason="STEADY_SIDE_OR_RECEDING";
        }
        return new Finding(t,n,trend,path,act,reason,close);
    }
}
