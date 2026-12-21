package com.smartvision.fusion;

import java.util.Arrays;
import java.util.Locale;

/**
 * One instance per walking session. Feed serialized HTTP results, with Android
 * elapsedRealtime milliseconds. Inference is an optional, already-finished result.
 * All thresholds, distances, mounting and path membership come from the app.
 */
public final class WalkingFusion {
    public enum Risk { NONE, AWARENESS, WARNING, CRITICAL }
    public enum Side { UNKNOWN, LEFT, CENTRE, RIGHT }
    public enum Motion { UNKNOWN, MOVING, STABLE }
    public enum State { STOPPED, UNAVAILABLE, DUPLICATE, LEGACY_UNVERIFIED, PARTIAL, ACTIVE, WAITING }
    public static final int ZONES = 64;
    public static final class Config {
        public final long rangeMs, imuMs, cameraMs, skewMs;
        public final int clearFrames, criticalMm, warningMm, minMm, maxMm;
        public final double gravityErrorSi, rotationDps;
        /** Use NaN for unvalidated motion limits. Unverified mounting is an empty map. */
        public Config(long rangeMs, long imuMs, long cameraMs, long skewMs,
                      int clearFrames, int minMm, int criticalMm, int warningMm, int maxMm,
                      double gravityErrorSi, double rotationDps) {
            if (rangeMs<=0 || imuMs<=0 || cameraMs<=0 || skewMs<0 || clearFrames<2 ||
                minMm<=0 || minMm>=criticalMm || criticalMm>=warningMm || warningMm>maxMm)
                throw new IllegalArgumentException("Invalid time or range configuration");
            this.rangeMs=rangeMs; this.imuMs=imuMs; this.cameraMs=cameraMs; this.skewMs=skewMs;
            this.clearFrames=clearFrames; this.minMm=minMm; this.criticalMm=criticalMm;
            this.warningMm=warningMm; this.maxMm=maxMm;
            this.gravityErrorSi=gravityErrorSi; this.rotationDps=rotationDps;
        }
    }

    /** Supply verified SI accelerometer and degrees/second gyro values, otherwise null. */
    public static final class Imu {
        public final double acceleration, angularRate;
        public Imu(double ax,double ay,double az,double gx,double gy,double gz) {
            acceleration=Math.sqrt(ax*ax+ay*ay+az*az);
            angularRate=Math.sqrt(gx*gx+gy*gy+gz*gz);
        }
    }
    /** A single verified match from a calibrated projection. Never pass a region-wide guess. */
    public static final class Vision {
        public final long timeMs, zoneMask;
        public final String label;
        public final boolean unique;
        public Vision(long timeMs, long zoneMask, String label, boolean unique) {
            this.timeMs=timeMs; this.zoneMask=zoneMask; this.label=label; this.unique=unique;
        }
    }
    public static final class Scan {
        public final boolean legacy;
        public final long boot, sequence, ageMs, imuSequence, imuAgeMs;
        public final Imu imu;
        private final int[] distances, statuses;
        public Scan(boolean legacy,long boot,long sequence,long ageMs,long imuSequence,long imuAgeMs,
                    int[] mm,int[] status,Imu imu) {
            this.legacy=legacy; this.boot=boot; this.sequence=sequence; this.ageMs=ageMs;
            this.imuSequence=imuSequence; this.imuAgeMs=imuAgeMs; this.imu=imu;
            distances=mm==null ? null : mm.clone();
            statuses=status==null ? null : status.clone();
        }
    }
    /** Hooks into the app's measured calibration and current filter, TTC and hysteresis rules.
     * Process one new scan per update. Zero millimetres denotes an unusable zone.
     * NEVER perform I/O, inference, TTS or asynchronous work inside these callbacks. */
    public interface Policy {
        boolean validLegacy(int zone,int mm);
        void update(int[] filteredInputMm,long earliestReadMs);
        Risk risk(int zone);
        boolean reliableMetres(int zone,int mm);
        Side mountedSide(int zone);
        boolean inPath(int zone);
        void reset();
    }
    public static final class Alert {
        public final Risk risk;
        public final Side side;
        public final String label;
        public final int mm;
        public final long expiresMs, token;
        private Alert(Risk risk,Side side,String label,int mm,long expiresMs,long token) {
            this.risk=risk; this.side=side; this.label=label; this.mm=mm;
            this.expiresMs=expiresMs; this.token=token;
        }
        /** English bench rendering. In production map these fields to localized strings. */
        public String words() {
            String position=side==Side.CENTRE ? " ahead" : side==Side.LEFT ? " on your left" :
                side==Side.RIGHT ? " on your right" : " nearby";
            if (risk==Risk.CRITICAL) return "Stop. Obstacle"+position+".";
            String noun=label==null ? "Obstacle" : label;
            long tenths=Math.round(mm/100.0);
            String distance=tenths>0 ? String.format(Locale.US,", %.1f %s",tenths/10.0,
                    tenths==10 ? "metre" : "metres") : "";
            return noun+position+distance+".";
        }
    }
    public static final class Decision {
        public final State state;
        public final Motion motion;
        public final Risk risk;
        public final int zone, validZones;
        public final Alert alert;
        public final boolean cancelPending;
        private Decision(State state,Motion motion,Risk risk,int zone,int validZones,
                         Alert alert,boolean cancelPending) {
            this.state=state; this.motion=motion; this.risk=risk; this.zone=zone;
            this.validZones=validZones; this.alert=alert; this.cancelPending=cancelPending;
        }
    }
    private final Config cfg;
    private final Policy policy;
    private final boolean enableRawCandidates;
    private long lastRequest=-1, lastSeq=-1, boot=-1, lastImu=-1, imuUntil=-1,
                 imuEarliest=-1, imuLatest=-1, rangeUntil=-1, token=0, lastMotion=-1;
    private boolean stopped, hadRange, priorLegacy;
    private Motion motion=Motion.UNKNOWN;
    private int announcedZone=-1, quiet, eased, lastZone=-1;
    private final int[] nearCount=new int[ZONES];
    private Risk announced=Risk.NONE, current=Risk.NONE;
    private Side spokenSide=Side.UNKNOWN;
    private Alert outstanding;
    public WalkingFusion(Config cfg,Policy policy) { this(cfg,policy,false); }
    /** Enable additional raw overrides in shadow replay or after physical validation only. */
    public WalkingFusion(Config cfg,Policy policy,boolean enableRawCandidates) {
        this.enableRawCandidates=enableRawCandidates;
        if (cfg==null || policy==null) throw new IllegalArgumentException("Missing policy");
        this.cfg=cfg; this.policy=policy;
    }
    private static boolean uint(long x) { return x>=0 && x<=0xffffffffL; }
    private static boolean newer(long value,long prev) {
        long delta=(value-prev)&0xffffffffL;
        return prev<0 || (delta>0 && delta<0x80000000L);
    }
    private static boolean finite(double v) { return !Double.isNaN(v) && !Double.isInfinite(v); }
    private Motion classify(Imu m) {
        if (m==null || !finite(m.acceleration) || !finite(m.angularRate) ||
            !finite(cfg.gravityErrorSi) || !finite(cfg.rotationDps) ||
            cfg.gravityErrorSi<=0 || cfg.rotationDps<=0) return Motion.UNKNOWN;
        return Math.abs(m.acceleration-9.80665)>cfg.gravityErrorSi ||
               m.angularRate>cfg.rotationDps ? Motion.MOVING : Motion.STABLE;
    }
    private void resetEvent() {
        announced=Risk.NONE; announcedZone=-1; spokenSide=Side.UNKNOWN; quiet=0; eased=0;
    }
    private void clearRange() {
        if (hadRange) policy.reset();
        hadRange=false; rangeUntil=-1; lastZone=-1; current=Risk.NONE;
        motion=Motion.UNKNOWN; imuUntil=-1; outstanding=null;
        Arrays.fill(nearCount,0); resetEvent();
    }
    private Decision empty(State state,boolean cancel) {
        return new Decision(state,Motion.UNKNOWN,Risk.NONE,-1,0,null,cancel);
    }
    private Decision lost() {
        boolean cancel=hadRange;
        clearRange();
        return empty(State.UNAVAILABLE,cancel);
    }
    public synchronized Decision stop() {
        stopped=true; clearRange(); return empty(State.STOPPED,true);
    }
    public synchronized Decision tick(long now) {
        if (stopped) return empty(State.STOPPED,false);
        if (now>=rangeUntil) return lost();
        if (!hadRange) return empty(State.UNAVAILABLE,false);
        if (outstanding!=null && now>=outstanding.expiresMs) {
            cancelOutstanding();
            return empty(State.WAITING,true);
        }
        return empty(State.WAITING,false);
    }
    /** Last check inside the audio dispatcher. A cancellation or a superseding event wins. */
    public synchronized boolean canDispatch(Alert a,long now) {
        return !stopped && a!=null && outstanding==a && now<a.expiresMs && now<rangeUntil;
    }
    /** Call when speech starts, or with false if a queued utterance fails or expires.
     * A stale completion callback cannot acknowledge a newer alert. */
    public synchronized void delivery(Alert a,boolean started) {
        if (a==null || a!=outstanding) return;
        outstanding=null;
        if (!started) resetEvent();
    }
    private boolean cancelOutstanding() {
        if (outstanding==null) return false;
        outstanding=null; resetEvent(); return true;
    }
    private static long skew(long time,long first,long last) {
        return Math.max(Math.abs(time-first),Math.abs(time-last));
    }
    public synchronized Decision accept(Scan s,long requestMs,long responseMs,long now,Vision vision) {
        if (stopped) return empty(State.STOPPED,false);
        if (requestMs<0 || responseMs<requestMs || now<responseMs) return lost();
        if (requestMs<=lastRequest) return tick(now);
        lastRequest=requestMs;
        if (s==null || s.distances==null || s.distances.length!=ZONES ||
            (!s.legacy && (!uint(s.boot) || !uint(s.sequence) || !uint(s.ageMs) ||
                          s.statuses==null || s.statuses.length!=ZONES))) return lost();
        boolean restart=priorLegacy!=s.legacy || (!s.legacy && boot!=s.boot);
        boolean cancel=hadRange && (restart || now>=rangeUntil);
        if (restart || now>=rangeUntil) {
            clearRange();
            if (restart) {
                boot=s.boot; priorLegacy=s.legacy; lastSeq=-1; lastImu=-1; lastMotion=-1;
            }
            vision=null;
        }
        if (!s.legacy && uint(s.imuSequence) && uint(s.imuAgeMs) && newer(s.imuSequence,lastImu)) {
            lastImu=s.imuSequence;
            imuEarliest=requestMs-s.imuAgeMs; imuLatest=responseMs-s.imuAgeMs;
            imuUntil=imuEarliest+cfg.imuMs;
            motion=imuEarliest>=0 && now<imuUntil ? classify(s.imu) : Motion.UNKNOWN;
            if (motion!=Motion.STABLE) lastMotion=now;
        } else if (s.legacy && s.imu!=null) {
            // Fixed legacy firmware omits imu_sequence/imu_age_ms; use Android monotonic receive
            // timestamps ONLY when caller supplied physically verified ImuUnits (s.imu != null).
            imuEarliest=requestMs; imuLatest=responseMs;
            imuUntil=imuEarliest+cfg.imuMs;
            motion=imuEarliest>=0 && now<imuUntil ? classify(s.imu) : Motion.UNKNOWN;
            if (motion!=Motion.STABLE) lastMotion=now;
        }
        boolean sameImu=s.legacy
                ? (s.imu!=null && now<imuUntil)
                : (uint(s.imuAgeMs) && uint(s.imuSequence) && s.imuSequence==lastImu && now<imuUntil);
        Motion observed=sameImu ? motion : Motion.UNKNOWN;
        if (!s.legacy && !newer(s.sequence,lastSeq)) {
            if (!hadRange) return empty(State.UNAVAILABLE,cancel);
            boolean withdrawn=observed!=Motion.STABLE && outstanding!=null &&
                              outstanding.side!=Side.UNKNOWN && cancelOutstanding();
            return new Decision(State.DUPLICATE,observed,current,lastZone,0,null,withdrawn);
        }
        if (!s.legacy) lastSeq=s.sequence;
        long age=s.legacy ? 0 : s.ageMs;
        long earliest=requestMs-age, latest=responseMs-age, deadline=earliest+cfg.rangeMs;
        if (earliest<0 || now>=deadline) {
            boolean wasLive=hadRange; clearRange(); return empty(State.UNAVAILABLE,cancel||wasLive);
        }
        int[] grid=new int[ZONES];
        int count=0;
        for (int i=0;i<ZONES;i++) {
            int d=s.distances[i];
            if (d<cfg.minMm || d>cfg.maxMm) continue;
            if (s.legacy ? policy.validLegacy(i,d) : (s.statuses[i]==5 || s.statuses[i]==9)) {
                grid[i]=d; count++;
            }
        }
        if (count==0) {
            // A brief invalid frame invalidates the decision, but does not prove that
            // a previously announced obstacle disappeared. Keep only its speech latch
            // up to the previous deadline. Do not extend freshness on invalid scans.
            boolean wasLive=hadRange;
            if (wasLive) policy.reset();
            cancel |= cancelOutstanding();
            Arrays.fill(nearCount,0); quiet=0; eased=0;
            hadRange=false; lastZone=-1; current=Risk.NONE;
            return empty(State.UNAVAILABLE,cancel||wasLive);
        }
        hadRange=true; rangeUntil=deadline;
        policy.update(grid.clone(),earliest);
        int selected=-1, nearest=Integer.MAX_VALUE;
        Risk peak=Risk.NONE, priorRisk=Risk.NONE;
        for (int i=0;i<ZONES;i++) {
            int d=grid[i];
            if (d==0) { nearCount[i]=0; continue; }
            nearCount[i]=d<cfg.warningMm ? Math.min(cfg.clearFrames,nearCount[i]+1) : 0;
            Risk r=policy.risk(i);
            if (r==null) r=Risk.NONE;
            // Never require a class or a second sensor for a credible critical range.
            if (enableRawCandidates && d<cfg.criticalMm) r=Risk.CRITICAL;
            else if (enableRawCandidates && r.ordinal()<Risk.WARNING.ordinal() && policy.inPath(i) &&
                     nearCount[i]>=cfg.clearFrames) r=Risk.WARNING;
            if (i==announcedZone) priorRisk=r;
            if (r!=Risk.NONE && (r.ordinal()>peak.ordinal() || (r==peak && d<nearest))) {
                selected=i; peak=r; nearest=d;
            }
        }
        boolean stable=observed==Motion.STABLE && earliest>lastMotion &&
            Math.max(Math.abs(imuEarliest-latest),Math.abs(imuLatest-earliest))<=cfg.skewMs;
        Side side=selected<0 || !stable ? Side.UNKNOWN : policy.mountedSide(selected);
        if (side==null) side=Side.UNKNOWN;
        boolean precise=side!=Side.UNKNOWN && !s.legacy && s.statuses[selected]==5 &&
                        policy.reliableMetres(selected,nearest);
        String label=null;
        if (precise && vision!=null && vision.unique && vision.timeMs>lastMotion && vision.timeMs>=0 &&
            vision.timeMs<=now && now-vision.timeMs<cfg.cameraMs &&
            skew(vision.timeMs,earliest,latest)<=cfg.skewMs &&
            (vision.zoneMask & (1L<<selected))!=0 && vision.label!=null &&
            !vision.label.trim().isEmpty()) label=vision.label.trim();
        if (outstanding!=null && (now>=outstanding.expiresMs || peak!=outstanding.risk ||
            (outstanding.side!=Side.UNKNOWN && side!=outstanding.side) ||
            (outstanding.mm>0 && !precise) ||
            (outstanding.label!=null && !outstanding.label.equals(label)))) {
            cancel |= cancelOutstanding();
        }
        boolean actionable=peak.ordinal()>=Risk.WARNING.ordinal();
        boolean priorObserved=announcedZone>=0 && grid[announcedZone]>0;
        boolean previousClear=priorObserved && grid[announcedZone]>=cfg.warningMm &&
                              priorRisk.ordinal()<Risk.WARNING.ordinal();
        boolean distinct=side!=Side.UNKNOWN && spokenSide!=Side.UNKNOWN && side!=spokenSide;
        quiet=previousClear && (!actionable || distinct) ? quiet+1 : 0;
        if (quiet>=cfg.clearFrames) resetEvent();
        // Re-arm escalation only after sustained valid evidence of reduced urgency.
        eased=announced==Risk.CRITICAL && priorObserved && grid[announcedZone]>=cfg.criticalMm &&
              peak!=Risk.CRITICAL ? eased+1 : 0;
        if (eased>=cfg.clearFrames) { announced=Risk.WARNING; eased=0; }
        if (actionable && side==spokenSide && peak==announced) announcedZone=selected;
        Alert alert=null;
        if (actionable && peak.ordinal()>announced.ordinal()) {
            cancel |= outstanding!=null || announced!=Risk.NONE;
            long until=side==Side.UNKNOWN ? deadline : Math.min(deadline,imuUntil);
            if (label!=null) until=Math.min(until,vision.timeMs+cfg.cameraMs);
            alert=new Alert(peak,side,label,precise ? nearest : 0,until,++token);
            outstanding=alert; announced=peak; announcedZone=selected; spokenSide=side; quiet=0;
        }
        current=peak; lastZone=selected;
        State state=s.legacy ? State.LEGACY_UNVERIFIED : (count<ZONES ? State.PARTIAL : State.ACTIVE);
        return new Decision(state,observed,peak,selected,count,alert,cancel);
    }
}
