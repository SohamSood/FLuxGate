package com.fluxgate.controller.affinity;

import com.fluxgate.service.SessionAffinityService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AffinityControllerTest {

    @Mock
    private SessionAffinityService sessionAffinityService;

    private AffinityController controller;

    @BeforeEach
    void setUp() {
        controller = new AffinityController(sessionAffinityService);
    }

    @Test
    @DisplayName("GET /fluxgate/affinity should return affinity status")
    void testGetAffinityStatus() {
        when(sessionAffinityService.isEnabled()).thenReturn(true);
        when(sessionAffinityService.getCookieName()).thenReturn("FLUXGATE_AFFINITY");
        when(sessionAffinityService.getMaxAgeSeconds()).thenReturn(86400);

        ResponseEntity<Map<String, Object>> response = controller.getAffinityStatus();
        assertEquals(200, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals(true, response.getBody().get("enabled"));
        assertEquals("FLUXGATE_AFFINITY", response.getBody().get("cookieName"));
        assertEquals(86400, response.getBody().get("maxAgeSeconds"));
    }

    @Test
    @DisplayName("POST /fluxgate/affinity should dynamically toggle affinity")
    void testUpdateAffinity() {
        when(sessionAffinityService.isEnabled()).thenReturn(true);

        ResponseEntity<Map<String, Object>> response = controller.updateAffinity(true);
        assertEquals(200, response.getStatusCode().value());
        verify(sessionAffinityService).setEnabled(true);
        assertEquals(true, response.getBody().get("enabled"));
    }
}
