package com.cyanbukkit.observer.recording;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Null before-values mean unknown, not zero. Called only on the client thread. */
public final class StateDiffer {
    private Map<String, Object> previous = new HashMap<>();

    public Map<String, Object> update(Map<String, Object> current) {
        Map<String, Object> changes = new LinkedHashMap<>();
        current.forEach((key, value) -> {
            if (!previous.containsKey(key) || !Objects.equals(previous.get(key), value)) {
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("before", previous.get(key));
                change.put("after", value);
                changes.put(key, change);
            }
        });
        previous = new HashMap<>(current);
        return changes;
    }

    public void reset() { previous.clear(); }
}
