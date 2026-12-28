import com.routeguard.app.core.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPInputStream;

// Local pure JVM harness. No service, network, camera, contacts or Android intent is started.
public final class JourneyReplay {
    static final RouteGeometry GEO = RouteGeometry.INSTANCE;
    static final double DEG = Math.PI * 6371000 / 180;
    static final String[] SCENARIOS = {"clear", "urban", "outage", "bias4", "bias10",
        "departure", "parallel", "reverse"};
    static final int LIMIT = 60 * 60 * 8;

    static final String[] SENSITIVITY = {"independent", "drift3", "urban"};

    record PathData(List<GeoPoint> points, double[] metres) {
        static PathData read(DataInputStream in) throws IOException {
            int count = in.readInt();
            if (count < 2 || count > 50000) throw new IOException("Invalid path size");
            var points = new ArrayList<GeoPoint>(count);
            double[] metres = new double[count];
            for (int i = 0; i < count; i++) {
                GeoPoint p = new GeoPoint(in.readDouble(), in.readDouble());
                if (!(Math.abs(p.getLatitude()) < 85 && Math.abs(p.getLongitude()) <= 180))
                    throw new IOException("Invalid point");
                if (i > 0) metres[i] = metres[i-1] + GEO.haversineMetres(points.get(i-1), p);
                points.add(p);
            }
            if (metres[count-1] < 2000 || metres[count-1] > 105000) throw new IOException("Invalid length");
            return new PathData(points, metres);
        }
        double length() { return metres[metres.length-1]; }
        GeoPoint at(double d) {
            if (d <= 0) return points.get(0);
            if (d >= length()) return points.get(points.size()-1);
            int i = Arrays.binarySearch(metres, d);
            if (i >= 0) return points.get(i);
            i = -i - 1;
            GeoPoint a = points.get(i-1), b = points.get(i);
            double f = (d - metres[i-1]) / (metres[i] - metres[i-1]);
            return new GeoPoint(a.getLatitude() + f*(b.getLatitude()-a.getLatitude()),
                                wrap(a.getLongitude() + f*wrap(b.getLongitude()-a.getLongitude())));
        }
        // Quantize the expected line to encoded-polyline precision, leaving true motion unrounded.
        List<GeoPoint> plan() {
            StringBuilder encoded = new StringBuilder();
            int lat = 0, lon = 0;
            for (GeoPoint p : points) {
                int y = (int)Math.round(p.getLatitude()*1e5), x = (int)Math.round(p.getLongitude()*1e5);
                encode(encoded, y-lat); encode(encoded, x-lon);
                lat = y; lon = x;
            }
            return GEO.decodePolyline(encoded.toString());
        }
        static void encode(StringBuilder s, int n) {
            int v = (n << 1) ^ (n >> 31);
            while (v >= 32) { s.append((char)((v & 31) + 95)); v >>>= 5; }
            s.append((char)(v + 63));
        }
    }

    static double wrap(double longitude) {
        return longitude > 180 ? longitude - 360 : longitude < -180 ? longitude + 360 : longitude;
    }

    static GeoPoint offset(GeoPoint p, double east, double north) {
        return new GeoPoint(p.getLatitude()+north/DEG,
                            wrap(p.getLongitude()+east/(DEG*Math.cos(Math.toRadians(p.getLatitude())))));
    }

    static class Outcome {
        int alarm = -1, warning = -1, emergency = -1, dialer = -1, stopped = -1;
        int losses, suspicious, accepted, rejected, sustained = -1;
        int outsideSince = -1;
        SafetyState previous = SafetyState.ArmedOnRoute;
        void observe(SafetySnapshot s, int ms) {
            if (s.getState() == SafetyState.SuspectedDeviation && previous != s.getState()) suspicious++;
            previous = s.getState();
            for (var e : s.getEffects()) switch (e) {
                case StartAlarm -> { if (alarm < 0) alarm = ms; }
                case SendEarlyWarning -> { if (warning < 0) warning = ms; }
                case SendEmergencyAlert -> { if (emergency < 0) emergency = ms; }
                case OpenEmergencyDialer -> { if (dialer < 0) dialer = ms; }
                case AnnounceVehicleStopped -> { if (stopped < 0) stopped = ms; }
                default -> {}
            }
        }
        void validateStages(String id) {
            // A catch-up tick can emit the warning and emergency together.
            if ((warning >= 0 && (alarm < 0 || warning < alarm)) || emergency != dialer ||
                (emergency >= 0 && (warning < 0 || warning > emergency || emergency-alarm < 25000)))
                throw new IllegalStateException("Stage order "+id);
        }
        void groundTruth(double distance, int now) {
            if (distance <= 80) { outsideSince = -1; return; }
            if (outsideSince < 0) outsideSince = now;
            if (now - outsideSince >= 15000 && sustained < 0) sustained = outsideSince;
        }
    }

    static String simulate(String id, int seed, String scenario, PathData path, List<GeoPoint> plan) {
        var machine = new SafetyStateMachine(plan);
        var gps = new GpsHealthMonitor();
        gps.start(0);
        var out = new Outcome();
        // Adjacent java.util.Random seeds correlate on the first draw. Mix first
        // and split so that GPS errors never change the generated traffic.
        var streams = new SplittableRandom(seed);
        var traffic = new Random(streams.nextLong());
        var noise = new Random(streams.nextLong());
        var radio = new Random(streams.nextLong());
        boolean urban = scenario.equals("urban") || scenario.equals("drift3") || scenario.equals("independent");
        boolean alternative = scenario.equals("alternative");
        boolean branch = scenario.equals("departure");
        boolean reverse = scenario.equals("reverse");
        boolean parallel = scenario.equals("parallel");
        boolean outage = scenario.equals("outage");
        int biasSec = scenario.equals("bias4") ? 4 : scenario.equals("bias10") ? 10 : 0;
        double triggeredAt = path.length() * (0.30 + traffic.nextDouble() * 0.35);
        double cruise = 7 + 10 * traffic.nextDouble();
        double speed = 0, desired = cruise, d = 0;
        int nextTraffic = 12, start = -1, finish = -1, nextFix = 0, t = 0;
        double east = 0, north = 0, accuracy = urban ? 15 + noise.nextDouble()*10 : 6 + noise.nextDouble()*6;
        double sigma = accuracy/Math.sqrt(-2*Math.log(.32));
        double rho = switch (scenario) {
            case "independent" -> 0;
            case "drift3" -> Math.exp(-0.5/3.0);
            default -> Math.exp(-0.5/(urban ? 6.0 : 2.0));
        };
        double innovation = sigma*Math.sqrt(1-rho*rho);
        double lane = 10*radio.nextDouble()-5;
        double nx = 0, ny = 1, startD = 0;
        GeoPoint pivot = null;
        LocationFix latest = null;
        for (; t < LIMIT*1000; t+=500) {
            if (t >= nextTraffic*1000) {
                boolean stop = desired > 0 && traffic.nextDouble()<.33;
                desired = stop ? 0 : cruise*(.42+traffic.nextDouble()*.92);
                nextTraffic = t/1000 + (stop ? 8+traffic.nextInt(54) : 22+traffic.nextInt(46));
            }
            if (start < 0 && d >= triggeredAt) {
                start = t; startD = d; pivot = path.at(d);
                GeoPoint ahead = path.at(d+12);
                double x = wrap(ahead.getLongitude()-pivot.getLongitude())*Math.cos(Math.toRadians(pivot.getLatitude()));
                double y = ahead.getLatitude()-pivot.getLatitude();
                double n = Math.hypot(x,y);
                if (n>0) { nx = -y/n; ny = x/n; }
                if ((seed & 1) == 1) { nx = -nx; ny = -ny; }
            }
            int elapsed = start < 0 ? -1 : t-start;
            if (elapsed >= 0 && (branch || reverse || parallel)) {
                desired = 8;
                if (elapsed >= 75000) break;
            }
            speed = Math.max(0, speed + Math.max(-1.35,Math.min(.85, desired-speed)));
            if (t > 0) d += speed*.5;
            if (d >= path.length()) {
                if (finish < 0) finish = t;
                d = path.length(); speed = 0;
                if (t-finish >= 30000) break;
            }
            east = rho*east + innovation*noise.nextGaussian();
            north = rho*north + innovation*noise.nextGaussian();
            boolean gap = outage && elapsed>=0 && elapsed<20000;
            boolean sample = t>=nextFix && !gap;
            boolean truth = (alternative || (branch && elapsed>=0)) && t%1000==0 && out.sustained<0;
            if (sample || truth) {
                GeoPoint p = path.at(d);
                if (elapsed>=0 && branch) p = offset(pivot, nx*(d-startD), ny*(d-startD));
                if (elapsed>=0 && reverse) p = path.at(2*startD-d);
                if (elapsed>=0 && parallel) {
                    double delta = Math.min(20, elapsed*.002);
                    GeoPoint a = path.at(d-8), b = path.at(d+8);
                    double x = wrap(b.getLongitude()-a.getLongitude())*Math.cos(Math.toRadians(p.getLatitude()));
                    double y = b.getLatitude()-a.getLatitude();
                    double n = Math.hypot(x,y);
                    if (n>0) p = offset(p,-y*delta/n,x*delta/n);
                }
                if (truth) out.groundTruth(GEO.distanceToPolylineMetres(p,plan),t);
                if (sample) {
                    double bias = elapsed>=0 && elapsed<biasSec*1000 ? 55 : 0;
                    double quality = accuracy;
                    GeoPoint measured = offset(p,east+nx*bias+lane,north+ny*bias);
                    int age = 0;
                    double event = radio.nextDouble();
                    if (outage) {
                        if (event<.016) quality=85;
                        else if (event<.032) age=12500;
                        else if (event<.048) measured=offset(measured,1400,0);
                    }
                    Double reportedSpeed = radio.nextDouble() < .08 ? null :
                        Math.max(0, speed + .2*radio.nextGaussian());
                    var fix = new LocationFix(measured,t+100000L-age,quality,reportedSpeed,age,null);
                    var snapshot = machine.accept(fix);
                    out.observe(snapshot,t);
                    if (snapshot.getLatestFix()==fix) {
                        out.accepted++; latest=fix;
                        gps.onAcceptedFix(fix.getElapsedRealtimeMillis()-100000L);
                    } else out.rejected++;
                    int delay = snapshot.getState()==SafetyState.ArmedOnRoute ? 3000+radio.nextInt(3)*500 : 1000;
                    nextFix = t+delay;
                }
            }
            if (t%1000==0) {
                if (gps.check(t)==GpsHealthEvent.SignalLost) out.losses++;
                boolean moving = !gps.getSignalLost() && latest!=null && latest.getSpeedMetresPerSecond()!=null &&
                    latest.getSpeedMetresPerSecond() >= 5.0/3.6;
                out.observe(machine.tick(t+100000L,moving),t);
            }
        }
        if (t >= LIMIT*1000 || start<0 || out.accepted==0) throw new IllegalStateException("Incomplete replay "+id);
        out.validateStages(id);
        return String.join(",",id,scenario,""+seed,""+Math.round(path.length()),""+t,""+out.accepted,""+out.rejected,
            ""+out.losses,""+out.suspicious,""+start,""+out.sustained,""+out.alarm,""+out.warning,
            ""+out.emergency,""+out.stopped,""+accuracy,""+cruise);
    }

    public static void main(String[] args) throws Exception {
        int threads = args.length>2 ? Integer.parseInt(args[2]) : 5;
        boolean sensitivity = args.length > 3 && args[3].equals("sensitivity");
        Path result = Path.of(args[1]).toAbsolutePath();
        Path temp = Files.createTempFile(result.getParent(), ".journey-", ".csv");
        try {
            replay(Path.of(args[0]), temp, threads, sensitivity);
            Files.move(temp, result, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void replay(Path pack, Path output, int threads, boolean sensitivity) throws Exception {
        var workers = Executors.newFixedThreadPool(threads);
        try (var in = new DataInputStream(new BufferedInputStream(new GZIPInputStream(Files.newInputStream(pack))));
             var writer = Files.newBufferedWriter(output)) {
            if (in.readInt()!=0x48534a31) throw new IOException("Bad input");
            int routes=in.readInt();
            if (routes < 0) throw new IOException("Invalid route count");
            writer.write("id,scenario,seed,metres,ms,accepted,rejected,losses,suspicions,injection_ms,sustained80_ms,alarm_ms,warning_ms,emergency_ms,stop_ms,accuracy_m,cruise_mps\n");
            var jobs = new ArrayDeque<Future<String>>();
            for (int i=0;i<routes;i++) {
                String id=in.readUTF();
                if (!id.matches("[PR][0-9]{2,5}")) throw new IOException("Route ID");
                int repeats=in.readInt();
                if (repeats<1 || repeats>1000) throw new IOException("Invalid repeats");
                PathData road=PathData.read(in);
                var plan=road.plan();
                PathData alt=in.readBoolean()?PathData.read(in):null;
                for (int n=0;n<repeats;n++) {
                    int seed=20261225 ^ (id.hashCode()*1009+n);
                    for (String mode : sensitivity ? SENSITIVITY : SCENARIOS) {
                        if (id.startsWith("R") && Set.of("bias4","parallel","reverse").contains(mode)) continue;
                        jobs.add(workers.submit(()->simulate(id,seed,mode,road,plan)));
                    }
                    if (!sensitivity && alt!=null) jobs.add(workers.submit(()->simulate(id,seed,"alternative",alt,plan)));
                    while (jobs.size()>threads*5) { writer.write(jobs.remove().get()); writer.newLine(); }
                }
                if (i%100==0) { writer.flush(); System.err.println("Loaded "+(i+1)+" of "+routes); }
            }
            for (var job:jobs) { writer.write(job.get()); writer.newLine(); }
            if (in.read()!=-1) throw new IOException("Trailing data");
        } finally { workers.shutdownNow(); }
    }
}
