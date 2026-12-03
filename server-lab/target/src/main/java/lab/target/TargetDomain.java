package lab.target;

/** Target source is an explicitly constructed fixture, not a recovered commercial plugin. */
public final class TargetDomain {
    public enum Variant { A, B, C }
    public enum Result { DENIED, ALREADY_CLAIMED, COOLDOWN, REWARD }
    public static final class State {
        public boolean allowed = true;
        public boolean claimed;
        public long nextClaimTick;
        public long rewards;
        public void reset() { allowed = true; claimed = false; nextClaimTick = 0; rewards = 0; }
    }
    private TargetDomain() {}
    public static Result claim(State state, Variant variant, long tick, long cooldown) {
        if (!state.allowed) return Result.DENIED;
        if (variant != Variant.C && state.claimed) return Result.ALREADY_CLAIMED;
        if (tick < state.nextClaimTick) return Result.COOLDOWN;
        state.claimed = true;
        state.nextClaimTick = tick + Math.max(1, cooldown);
        state.rewards++;
        return Result.REWARD;
    }
}
