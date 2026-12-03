package lab.reconstruction;

/** Independently declared minimal hypothesis. No target code or truth data dependency. */
public final class MinimalMachine {
    public boolean permission = true;
    public boolean consumed;
    public long waitUntil;
    public String selectReward(long now, long interval) {
        if (!permission) return "LAB_DENIED";
        if (consumed) return "LAB_ALREADY_CLAIMED";
        if (now < waitUntil) return "LAB_COOLDOWN";
        consumed = true;
        waitUntil = now + Math.max(1, interval);
        return "LAB_REWARD";
    }
    public void beginNewTrial() { permission = true; consumed = false; waitUntil = 0; }
}
