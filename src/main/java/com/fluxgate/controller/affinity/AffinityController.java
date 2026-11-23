package com.fluxgate.controller.affinity;

import com.fluxgate.service.SessionAffinityService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Administrative endpoints for Session Affinity (Sticky Sessions) control.
 * Inspect status and dynamically toggle session affinity on or off.
 */
@RestController
@RequestMapping("/fluxgate/affinity")
public class AffinityController {

    private final SessionAffinityService sessionAffinityService;

    public AffinityController(SessionAffinityService sessionAffinityService) {
        this.sessionAffinityService = sessionAffinityService;
    }

    /**
     * Retrieves current session affinity configuration and status.
     */
    @GetMapping
    public ResponseEntity<Map<String, Object>> getAffinityStatus() {
        return ResponseEntity.ok(Map.of(
                "enabled", sessionAffinityService.isEnabled(),
                "cookieName", sessionAffinityService.getCookieName(),
                "maxAgeSeconds", sessionAffinityService.getMaxAgeSeconds()
        ));
    }

    /**
     * Dynamically enables or disables session affinity.
     */
    @PostMapping
    public ResponseEntity<Map<String, Object>> updateAffinity(@RequestParam boolean enabled) {
        sessionAffinityService.setEnabled(enabled);
        return ResponseEntity.ok(Map.of(
                "message", "Session affinity updated successfully",
                "enabled", sessionAffinityService.isEnabled()
        ));
    }
}
