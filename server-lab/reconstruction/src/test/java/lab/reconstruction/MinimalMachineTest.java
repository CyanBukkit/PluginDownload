package lab.reconstruction;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class MinimalMachineTest {
    @Test void hypothesisRequiresPermissionAndAllowsOneReward() {
        MinimalMachine model = new MinimalMachine(); model.permission = false;
        assertEquals("LAB_DENIED", model.selectReward(0, 100)); assertFalse(model.consumed);
        model.permission = true; assertEquals("LAB_REWARD", model.selectReward(0, 100));
        assertEquals("LAB_ALREADY_CLAIMED", model.selectReward(1, 100));
        assertEquals("LAB_ALREADY_CLAIMED", model.selectReward(10000, 100));
    }
    @Test void resetAndRestoredConsumedDoNotClearOnReconnect() {
        MinimalMachine model = new MinimalMachine(); model.selectReward(20, 100);
        MinimalMachine restored = new MinimalMachine(); restored.consumed = model.consumed; restored.waitUntil = 50;
        assertEquals("LAB_ALREADY_CLAIMED", restored.selectReward(0, 100));
        restored.beginNewTrial(); assertEquals("LAB_REWARD", restored.selectReward(0, 100));
    }
    @Test void explicitUnconsumedCooldownBoundaryIsExact() {
        MinimalMachine model = new MinimalMachine(); model.waitUntil = 100;
        assertEquals("LAB_COOLDOWN", model.selectReward(99, 100));
        assertEquals("LAB_REWARD", model.selectReward(100, 100));
    }
}
