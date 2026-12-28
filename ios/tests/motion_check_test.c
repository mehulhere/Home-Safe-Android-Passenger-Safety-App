#include "../HomeSafe/HSMotionCheck.h"
#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>

static HSPoint position(double x, double y) {
    return (HSPoint){y / 111194.926645, x / 111194.926645};
}

enum Mode { Normal, Tilted, Passenger, Gap, SharedDrift, Stale, BadCourse, Jolt, Ambiguous, NoMotion, NoTurn, Sparse, SingleBump, QuickSpin };
static HSMotionReading run(HSMotionModel *model, enum Mode mode, double turn, double speed) {
    HSPoint route[] = {position(0,0),position(3000,0)};
    HSRouteDetector *gps = HSDetectorCreate(route,2);
    HSMotionCheck *check = HSCheckCreate(model);
    assert(check && gps);
    double x=100, y=0, last=0;
    HSMotionReading reading = {0};
    for (int i=0; i<=20; i++) {
        double angle = i<5 || i>12 ? 0 : turn*fmin(1,fmin((i-4)/3.,(13-i)/3.));
        if (i) {
            x += .5*speed*(cos(last)+cos(angle));
            y += .5*speed*(sin(last)+sin(angle));
        }
        double t = 100+i;
        double yaw = angle-last;
        for (int j=0; j<25; j++) {
            double at = t-1+(j+.5)/25.;
            if (mode==NoMotion || (mode==Gap && i==17 && j>=10)) continue;
            HSVector rate = {0,0,mode==NoTurn ? 0 : yaw}, g = {0,0,-1}, a = {0,0,0};
            if (mode==Passenger && i==10) rate.x=2;
            if (mode==Jolt && i==10) a.y=1;
            if (mode==SingleBump && i==10 && j==12) a.y=1;
            if (mode==QuickSpin && i==10 && j==12) rate.z=2;
            if (mode==Tilted) { g=(HSVector){-1,0,0}; rate=(HSVector){yaw,0,0}; }
            HSCheckMotion(check,at,g,rate,a);
        }
        HSPoint p = position(x,y);
        double received = mode==Stale && i==20 ? t+4 : t;
        double course = mode==SharedDrift ? 90 : 90-angle*57.295779513;
        HSObservation status=HSDetectorUpdateReceived(gps,p,5,speed,course,t,received);
        assert(status.accepted && fabs(status.lateral-y)<.01);
        if (mode==Ambiguous && i==20) status.ambiguous=true;
        last=angle;
        if (mode==Sparse && i%2) continue;
        reading=HSCheckLocation(check,status,p,t,received,5,speed,.5,course,mode==BadCourse ? -1 : 3);
        if (i==10 && (mode==Passenger || mode==Jolt || mode==QuickSpin)) assert(reading.handling);
        if ((mode==Normal || mode==Tilted) && i) assert(fabs(reading.yaw-yaw)<.00001);
        if (i<20) assert(!reading.confirmed);
        // This short parallel exit stays inside the ordinary corridor.
        if (fabs(y)<34 && i==20) assert(!HSDetectorTick(gps,received).alarm);
    }
    HSCheckDestroy(check);
    HSDetectorDestroy(gps);
    return reading;
}

int main(int argc, char **argv) {
    assert(argc==2);
    FILE *file=fopen(argv[1],"rb");
    assert(file);
    assert(fseek(file,0,SEEK_END)==0);
    long length=ftell(file);
    assert(length>0);
    rewind(file);
    void *data=malloc((size_t)length);
    assert(data && fread(data,1,(size_t)length,file)==(size_t)length);
    fclose(file);
    HSMotionModel *model=HSModelCreate(data,(size_t)length);
    free(data);
    assert(model && !HSCheckCreate(NULL));
    for (int i=Normal; i<=Sparse; i++) {
        HSMotionReading r=run(model,(enum Mode)i,.3,12);
        printf("%d supported=%d consistent=%d valid=%d match=%.4f margin=%.3f confirmed=%d\n",
               i,r.supported,r.consistent,r.model.valid,r.model.match,r.model.margin,r.confirmed);
        assert(r.confirmed == (i==Normal || i==Tilted));
    }
    assert(run(model,Normal,-.3,12).confirmed);
    assert(run(model,SingleBump,.3,12).confirmed);
    assert(!run(model,QuickSpin,.3,12).confirmed);
    assert(!run(model,Normal,0,12).confirmed);
    // Sweep two orientations, both turn directions and multiple speeds.
    // Count agreement across orientations, without assuming a fixed ML recall.
    int positives=0, trials=0;
    for (int k=-10; k<=10; k++) {
        for (int v=6; v<=24; v+=2) {
            double angle=k*.045;
            HSMotionReading flat=run(model,Normal,angle,v);
            HSMotionReading tilted=run(model,Tilted,angle,v);
            assert(flat.confirmed==tilted.confirmed);
            assert(!run(model,NoTurn,angle,v).confirmed);
            assert(!run(model,Passenger,angle,v).confirmed);
            assert(!run(model,Gap,angle,v).confirmed);
            positives+=flat.confirmed;
            trials++;
        }
    }
    printf("%d cases per scenario, %d supported turns, both orientations agree.\n",trials,positives);
    assert(positives>0);
    HSModelDestroy(model);
    return 0;
}
