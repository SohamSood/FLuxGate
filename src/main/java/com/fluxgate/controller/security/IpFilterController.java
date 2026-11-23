package com.fluxgate.controller.security;

import com.fluxgate.service.IpAccessControlService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * Administrative endpoints for the IP access-control firewall.
 * Inspect and dynamically manage the blocked/allowed IP lists.
 */
@RestController
@RequestMapping("/fluxgate/ip-filter")
public class IpFilterController {

    private final IpAccessControlService ipAccessControlService;

    public IpFilterController(IpAccessControlService ipAccessControlService) {
        this.ipAccessControlService = ipAccessControlService;
    }

    /**
     * Retrieves IP Access Control firewall status and blocked/allowed IPs lists.
     */
    @GetMapping
    public ResponseEntity<Map<String, Object>> getIpFilter() {
        return ResponseEntity.ok(Map.of(
                "enabled", ipAccessControlService.isEnabled(),
                "blockedIps", ipAccessControlService.getBlockedIps(),
                "allowedIps", ipAccessControlService.getAllowedIps()
        ));
    }

    /**
     * Dynamically blocks a client IP address.
     */
    @PostMapping("/block")
    public ResponseEntity<Map<String, Object>> blockIp(@RequestParam String ip) {
        boolean added = ipAccessControlService.blockIp(ip);
        return ResponseEntity.ok(Map.of(
                "message", added ? "Client IP blocked successfully" : "IP was already blocked or invalid",
                "ip", ip,
                "blocked", added
        ));
    }

    /**
     * Dynamically unblocks a client IP address.
     */
    @PostMapping("/unblock")
    public ResponseEntity<Map<String, Object>> unblockIp(@RequestParam String ip) {
        boolean removed = ipAccessControlService.unblockIp(ip);
        return ResponseEntity.ok(Map.of(
                "message", removed ? "Client IP unblocked successfully" : "IP was not in blocklist",
                "ip", ip,
                "unblocked", removed
        ));
    }
}
