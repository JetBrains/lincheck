// Hunt fake of the gomobile binding of the sing-box core (libcore.aar, Go): the two methods TrafficLooper and
// TrafficUpdater call. No traffic flows, so every counter query returns 0.
package libcore;

public class BoxInstance {
    public void setV2rayStats(String tags) {
    }

    public long queryStats(String tag, String direct) {
        return 0L;
    }
}
