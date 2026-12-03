package com.cyanbukkit.observer.config;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApiEndpointTest {
    @Test void normalizesBaseAndFullEndpointWithoutDuplicatingPath() {
        assertEquals("https://api.example/v1/chat/completions", ApiEndpoint.normalize("https://api.example/v1/", false).toString());
        assertEquals("https://api.example/v1/chat/completions", ApiEndpoint.normalize("https://api.example/v1/chat/completions/", false).toString());
        assertEquals("https://api.example/v1/chat/completions", ApiEndpoint.normalize("https://api.example", false).toString());
        assertEquals("https://api.example/proxy/v1/chat/completions", ApiEndpoint.normalize("https://api.example/proxy/v1", false).toString());
    }
    @Test void onlyExplicitLiteralLoopbackAllowsInsecureHttp() {
        assertThrows(IllegalArgumentException.class, () -> ApiEndpoint.normalize("http://localhost:9876/v1", false));
        assertEquals("http://127.0.0.1:9876/v1/chat/completions", ApiEndpoint.normalize("http://127.0.0.1:9876/v1", true).toString());
        assertEquals("http://[::1]:9876/v1/chat/completions", ApiEndpoint.normalize("http://[::1]:9876/v1", true).toString());
        for (String address : new String[]{"http://example.com/v1", "http://localhost.example/v1", "http://127.1/v1", "file:///tmp/key"})
            assertThrows(IllegalArgumentException.class, () -> ApiEndpoint.normalize(address, true));
    }
    @Test void credentialQueryFragmentAndAmbiguousPathsAreRejectedWithoutEcho() {
        for (String address : new String[]{"https://secret-key@api.example/v1", "https://api.example/v1?key=secret-key",
                "https://api.example/v1#secret-key", "https://api.example/%2e%2e/v1", "https://api.example/a/../v1",
                "https://api.example//v1", "https://api.example:0/v1", "not a secret-key URL"}) {
            var failure = assertThrows(IllegalArgumentException.class, () -> ApiEndpoint.normalize(address, false));
            assertFalse(failure.getMessage().contains("secret-key"));
            assertNull(failure.getCause());
        }
    }
}
