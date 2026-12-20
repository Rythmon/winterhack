package com.blanketrun.controller;

import com.blanketrun.security.CurrentActor;
import com.blanketrun.service.WorkflowExtrasService;
import com.blanketrun.service.WorkflowService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
public class WorkflowController {
    private final WorkflowService service;
    private final WorkflowExtrasService extras;

    public WorkflowController(WorkflowService service, WorkflowExtrasService extras) {
        this.service = service; this.extras = extras;
    }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @PostMapping("/needs")
    public ResponseEntity<Map<String, Object>> createNeed(Authentication actor,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.createNeed(CurrentActor.id(actor), idempotencyKey, body));
    }

    @PreAuthorize("hasAnyRole('VOLUNTEER', 'INVENTORY_MANAGER')")
    @GetMapping("/needs")
    public List<Map<String, Object>> needs(@RequestParam(required = false) String status) { return service.needs(status); }

    @PreAuthorize("hasRole('DONOR')")
    @GetMapping("/shortages")
    public List<Map<String, Object>> shortages() { return service.shortages(); }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @PostMapping("/optimizer/replan")
    public Map<String, Object> replan() { service.replanOpenNeeds(); return Map.of("status", "COMPLETE"); }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @GetMapping("/runs/nearby")
    public List<Map<String, Object>> nearby(Authentication actor, @RequestParam(required = false) Double lat,
            @RequestParam(required = false) Double lng, @RequestParam(required = false) Double radiusKm) {
        return service.nearby(CurrentActor.id(actor), lat, lng, radiusKm);
    }

    @PreAuthorize("hasAnyRole('DONOR', 'VOLUNTEER')")
    @GetMapping("/runs/public")
    public List<Map<String, Object>> publicRuns(@RequestParam(required = false) String status) {
        return service.publicRuns(status);
    }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @GetMapping("/runs/mine")
    public List<Map<String, Object>> myRuns(Authentication actor) { return service.myRuns(CurrentActor.id(actor)); }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @PostMapping("/runs/{runId}/requests")
    public ResponseEntity<Map<String, Object>> requestRun(@PathVariable String runId, Authentication actor) {
        return ResponseEntity.status(HttpStatus.CREATED).body(service.requestRun(runId, CurrentActor.id(actor)));
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @GetMapping("/run-requests")
    public List<Map<String, Object>> runRequests(@RequestParam(required = false, defaultValue = "PENDING") String status) {
        return service.runRequests(status);
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @PostMapping("/run-requests/{requestId}/decision")
    public Map<String, Object> decideRun(@PathVariable String requestId, @RequestBody Map<String, Object> body,
                                          Authentication actor) {
        return service.decideRun(requestId, String.valueOf(body.get("decision")).toUpperCase(), CurrentActor.id(actor));
    }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @PostMapping("/runs/{runId}/pickup")
    public Map<String, Object> pickup(@PathVariable String runId, Authentication actor) {
        return service.pickup(runId, CurrentActor.id(actor));
    }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @PostMapping("/runs/{runId}/backoff")
    public Map<String, Object> backoff(@PathVariable String runId, Authentication actor) {
        return service.backoff(runId, CurrentActor.id(actor));
    }

    @PreAuthorize("hasRole('VOLUNTEER')")
    @PostMapping("/runs/{runId}/delivery-report")
    public Map<String, Object> report(@PathVariable String runId, @RequestBody Map<String, Object> body,
                                       Authentication actor) {
        return extras.report(runId, CurrentActor.id(actor), body);
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @GetMapping("/delivery-reports")
    public List<Map<String, Object>> reports(@RequestParam(required = false, defaultValue = "PENDING") String status) {
        return extras.reportsByStatus(status);
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @PostMapping("/delivery-reports/{reportId}/decision")
    public Map<String, Object> decideReport(@PathVariable String reportId, @RequestBody Map<String, Object> body,
                                             Authentication actor) {
        return extras.decideReport(reportId, String.valueOf(body.get("decision")).toUpperCase(), CurrentActor.id(actor));
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @PostMapping("/delivery-reports/{reportId}/resolve")
    public Map<String, Object> resolveReport(@PathVariable String reportId, @RequestBody Map<String, Object> body,
                                              Authentication actor) {
        return extras.resolveReport(reportId, CurrentActor.id(actor), body);
    }

    @PreAuthorize("hasAnyRole('DONOR', 'VOLUNTEER')")
    @GetMapping("/runs/{runId}/contributions")
    public Map<String, Object> contributions(@PathVariable String runId, Authentication actor) {
        return extras.contributionSummary(runId, CurrentActor.id(actor));
    }

    @PreAuthorize("hasAnyRole('DONOR', 'VOLUNTEER')")
    @PostMapping("/runs/{runId}/contributions")
    public ResponseEntity<Map<String, Object>> promise(@PathVariable String runId, @RequestBody Map<String, Object> body,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey, Authentication actor) {
        Object raw = body.get("amount");
        if (!(raw instanceof Number number) || !Double.isFinite(number.doubleValue()) ||
                number.doubleValue() != Math.rint(number.doubleValue()) ||
                number.doubleValue() < 1 || number.doubleValue() > 10_000_000)
            throw new IllegalArgumentException("amount must be a whole number from 1 to 10000000");
        int amount = number.intValue();
        return ResponseEntity.status(HttpStatus.CREATED).body(extras.promise(runId, CurrentActor.id(actor), amount, idempotencyKey));
    }

    @PreAuthorize("hasAnyRole('DONOR', 'VOLUNTEER')")
    @DeleteMapping("/runs/{runId}/contributions/{promiseId}")
    public ResponseEntity<Void> cancelPromise(@PathVariable String runId, @PathVariable String promiseId, Authentication actor) {
        extras.cancelPromise(runId, promiseId, CurrentActor.id(actor));
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("hasRole('DONOR')")
    @GetMapping("/volunteer-applications/mine")
    public List<Map<String, Object>> myApplications(Authentication actor) {
        return extras.myApplications(CurrentActor.id(actor));
    }

    @PreAuthorize("hasRole('DONOR')")
    @PostMapping("/volunteer-applications")
    public ResponseEntity<Map<String, Object>> apply(Authentication actor) {
        String username = CurrentActor.id(actor), name = CurrentActor.displayName(actor), email = "";
        if (actor.getPrincipal() instanceof Jwt jwt) {
            username = jwt.getClaimAsString("username") == null ? username : jwt.getClaimAsString("username");
            email = jwt.getClaimAsString("email") == null ? "" : jwt.getClaimAsString("email");
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(extras.applyForVolunteer(CurrentActor.id(actor), username, name, email));
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @GetMapping("/volunteer-applications")
    public List<Map<String, Object>> applications() { return extras.pendingApplications(); }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @PostMapping("/volunteer-applications/{applicantId}/decision")
    public Map<String, Object> decideApplication(@PathVariable String applicantId, @RequestBody Map<String, Object> body,
                                                   Authentication actor) {
        return extras.decideApplication(applicantId, String.valueOf(body.get("decision")).toUpperCase(), CurrentActor.id(actor));
    }
}
