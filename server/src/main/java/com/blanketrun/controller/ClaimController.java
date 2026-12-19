package com.blanketrun.controller;

import com.blanketrun.dto.ClaimResponse;
import com.blanketrun.dto.CreateClaimRequest;
import com.blanketrun.repository.ClaimRepository;
import com.blanketrun.service.ClaimService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;


@RestController
@RequestMapping("/claims")
public class ClaimController {
    private static final String DEFAULT_VOLUNTEER = "local-volunteer";


    private final ClaimService claimService;

    public ClaimController(ClaimService claimService) {
        this.claimService = claimService;
    }

    @PostMapping
    public ResponseEntity<ClaimResponse> createClaim(
            @RequestHeader(value = "X-Actor-Id", defaultValue = DEFAULT_VOLUNTEER) String actorId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKeyHeader,
            @RequestBody CreateClaimRequest request) {

        UUID idempotencyKey = parseIdempotencyKey(idempotencyKeyHeader);

        ClaimService.CreateClaimCommand cmd = new ClaimService.CreateClaimCommand(
                request.cpId(),
                request.itemType(),
                request.shelterId(),
                request.quantity(),
                request.requestVersion()
        );

        ClaimService.CreateClaimResult result = claimService.createClaim(actorId, idempotencyKey, cmd);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;

        return ResponseEntity.status(status).body(ClaimResponse.from(result.claim()));
    }

    @GetMapping("/mine")
    public ResponseEntity<List<ClaimResponse>> getMyClaims(
            @RequestHeader(value = "X-Actor-Id", defaultValue = DEFAULT_VOLUNTEER) String actorId) {
        return ResponseEntity.ok(
                claimService.listByVolunteer(actorId).stream()
                        .map(ClaimResponse::from)
                        .toList());
    }

    @PostMapping("/{claimId}/pickup")
    public ResponseEntity<ClaimResponse> pickup(
            @PathVariable String claimId,
            @RequestHeader(value = "X-Actor-Id", defaultValue = DEFAULT_VOLUNTEER) String actorId) {
        return ResponseEntity.ok(ClaimResponse.from(claimService.pickup(claimId, actorId)));
    }

    @PostMapping("/{claimId}/deliver")
    public ResponseEntity<ClaimResponse> deliver(
            @PathVariable String claimId,
            @RequestHeader(value = "X-Actor-Id", defaultValue = DEFAULT_VOLUNTEER) String actorId) {
        return ResponseEntity.ok(ClaimResponse.from(claimService.deliver(claimId, actorId)));
    }

    @PostMapping("/{claimId}/cancel")
    public ResponseEntity<ClaimResponse> cancel(
            @PathVariable String claimId,
            @RequestHeader(value = "X-Actor-Id", defaultValue = DEFAULT_VOLUNTEER) String actorId) {
        return ResponseEntity.ok(ClaimResponse.from(claimService.cancel(claimId, actorId)));
    }

    private static UUID parseIdempotencyKey(String header) {
        if (header == null || header.isBlank()) {
            throw new IllegalArgumentException("Missing required header: Idempotency-Key");
        }
        try {
            return UUID.fromString(header.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid Idempotency-Key: must be a valid UUID");
        }
    }
}
