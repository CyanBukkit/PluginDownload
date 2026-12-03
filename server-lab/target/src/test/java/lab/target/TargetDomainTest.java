package lab.target;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Random;
import org.junit.jupiter.api.Test;

class TargetDomainTest {
    @Test void permissionIsFirstAndResetRemovesAllState() {
        var state = new TargetDomain.State(); state.allowed = false;
        assertEquals(TargetDomain.Result.DENIED, TargetDomain.claim(state, TargetDomain.Variant.A, 0, 100));
        assertFalse(state.claimed); assertEquals(0, state.rewards);
        state.allowed = true; assertEquals(TargetDomain.Result.REWARD, TargetDomain.claim(state, TargetDomain.Variant.A, 0, 100));
        state.allowed = false; assertEquals(TargetDomain.Result.DENIED, TargetDomain.claim(state, TargetDomain.Variant.A, 200, 100));
        state.reset(); assertTrue(state.allowed); assertFalse(state.claimed); assertEquals(0, state.rewards); assertEquals(0, state.nextClaimTick);
    }
    @Test void abOnceAndCPermitsRepeatAtExactCooldownBoundary() {
        for (var variant : new TargetDomain.Variant[]{TargetDomain.Variant.A, TargetDomain.Variant.B}) {
            var state = new TargetDomain.State(); assertEquals(TargetDomain.Result.REWARD, TargetDomain.claim(state, variant, 10, 100));
            assertEquals(TargetDomain.Result.ALREADY_CLAIMED, TargetDomain.claim(state, variant, 11, 100));
            assertEquals(TargetDomain.Result.ALREADY_CLAIMED, TargetDomain.claim(state, variant, 110, 100));
        }
        var state = new TargetDomain.State(); assertEquals(TargetDomain.Result.REWARD, TargetDomain.claim(state, TargetDomain.Variant.C, 10, 100));
        assertEquals(TargetDomain.Result.COOLDOWN, TargetDomain.claim(state, TargetDomain.Variant.C, 109, 100));
        assertEquals(TargetDomain.Result.REWARD, TargetDomain.claim(state, TargetDomain.Variant.C, 110, 100)); assertEquals(2, state.rewards);
    }
    @Test void seededWholeDomainTrajectoriesAbEquivalent() {
        Random rng = new Random(20261202);
        for (int session = 0; session < 20; session++) {
            var a = new TargetDomain.State(); var b = new TargetDomain.State(); long now = 0;
            for (int action = 0; action < 80; action++) {
                now += rng.nextInt(151);
                if (rng.nextInt(6) == 0) { a.reset(); b.reset(); }
                if (rng.nextInt(4) == 0) { a.allowed = b.allowed = rng.nextBoolean(); }
                assertEquals(TargetDomain.claim(a, TargetDomain.Variant.A, now, 100), TargetDomain.claim(b, TargetDomain.Variant.B, now, 100));
                assertEquals(a.claimed, b.claimed); assertEquals(a.nextClaimTick, b.nextClaimTick); assertEquals(a.rewards, b.rewards);
            }
        }
    }
    @Test void restartSerializesRemainingTicksRatherThanWallClock() {
        var old = new TargetDomain.State(); TargetDomain.claim(old, TargetDomain.Variant.C, 500, 100);
        long remaining = Math.max(0, old.nextClaimTick - 550);
        var restored = new TargetDomain.State(); restored.claimed = old.claimed; restored.nextClaimTick = remaining;
        assertEquals(TargetDomain.Result.COOLDOWN, TargetDomain.claim(restored, TargetDomain.Variant.C, 49, 100));
        assertEquals(TargetDomain.Result.REWARD, TargetDomain.claim(restored, TargetDomain.Variant.C, 50, 100));
    }
}
