package com.cyanbukkit.observer.recording;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LocalCapturePolicyTest {
    @Test void ordinaryMenuTitleNameAndLoreArePreserved() {
        var safe = LocalCapturePolicy.text("商城 / 购买钻石 §b价格: 30 金币", 2048);
        assertEquals("商城 / 购买钻石 §b价格: 30 金币", safe.text());
        assertFalse(safe.truncated()); assertFalse(safe.redacted());
    }
    @Test void uuidAndExplicitProfileNamesAreRedacted() {
        var safe = LocalCapturePolicy.text("owner_uuid=123e4567-e89b-12d3-a456-426614174000 profile_name=PrivateName", 2048);
        assertTrue(safe.redacted());
        assertFalse(safe.text().contains("PrivateName")); assertFalse(safe.text().contains("123e4567"));
    }
    @Test void compactUuidAndSecretsAreRedacted() {
        var safe = LocalCapturePolicy.text("123e4567e89b12d3a456426614174000 access_token=secret bearer token123", 2048);
        assertTrue(safe.redacted()); assertFalse(safe.text().contains("access_token=secret"));
        assertFalse(safe.text().contains("token123")); assertFalse(safe.text().contains("123e4567"));
    }
    @Test void textHasBoundAndExplicitTruncation() {
        var safe = LocalCapturePolicy.text("长".repeat(3000), 2048);
        assertEquals(2048, safe.text().length()); assertTrue(safe.truncated());
    }
    @Test void identifierCrossingDisplayBoundaryIsNotPartiallyExposed() {
        var safe = LocalCapturePolicy.text("x".repeat(20) + "123e4567-e89b-12d3-a456-426614174000", 30);
        assertTrue(safe.redacted()); assertTrue(safe.truncated());
        assertFalse(safe.text().contains("123e4567"));
    }
    @Test void identityComponentsAreRecognizedWithoutValues() {
        assertTrue(LocalCapturePolicy.identityComponent("minecraft:profile"));
        assertTrue(LocalCapturePolicy.identityComponent("custom:skull_owner"));
        assertFalse(LocalCapturePolicy.identityComponent("minecraft:custom_name"));
        assertFalse(LocalCapturePolicy.identityComponent("minecraft:custom_model_data"));
    }
}
