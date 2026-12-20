package com.blanketrun.controller;

import com.blanketrun.dto.ClaimResponse;
import com.blanketrun.dto.CreateClaimRequest;
import com.blanketrun.exception.ApiError;
import com.blanketrun.repository.IdempotencyKeys;
import com.blanketrun.security.CurrentActor;
import com.blanketrun.service.ClaimService;
import com.blanketrun.exception.ConflictException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import com.blanketrun.security.CurrentActor;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/claims")
@Tag(name = "Claims")
public class ClaimController {

    private final ClaimService claimService;

    @Value("${workflow.canonical-enabled:false}")
    private boolean canonicalWorkflowEnabled;

    private void requireLegacyWorkflow() {
        if (canonicalWorkflowEnabled) throw new ConflictException("LEGACY_FLOW_DISABLED",
                "Use the current runs workflow", Map.of());
    }

    public ClaimController(ClaimService claimService) {
        this.claimService = claimService;
    }

    @Operation(
            summary = "Create a new claim request (VOLUNTEER)",
            description = "Creates a REQUESTED claim after verifying stock and open shelter need without reserving stock. Requires an Idempotency-Key UUID."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "201",
                    description = "Claim request created (REQUESTED)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ClaimResponse.class))
            ),
            @ApiResponse(
                    responseCode = "200",
                    description = "Idempotent replay — existing claim returned",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ClaimResponse.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing/invalid X-Actor-Id or Idempotency-Key, malformed JSON, or validation error",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "OUT_OF_STOCK, NEED_CLOSED, INSUFFICIENT_NEED, or IDEMPOTENCY_KEY_REUSED",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            )
    })
    @PreAuthorize("hasRole('VOLUNTEER')")
    @PostMapping
    public ResponseEntity<ClaimResponse> createClaim(
            Authentication authentication,
            @Parameter(description = "Unique UUID per claim attempt", required = true)
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKeyHeader,
            @Valid @RequestBody CreateClaimRequest request) {

        requireLegacyWorkflow();
        String actor = CurrentActor.id(authentication);
        UUID idempotencyKey = IdempotencyKeys.parseOrThrow(idempotencyKeyHeader);
        long reqVersion = request.requestVersion() != null ? request.requestVersion() : 0L;

        ClaimService.CreateClaimCommand cmd = new ClaimService.CreateClaimCommand(
                request.cpId().trim(),
                request.itemType().name(),
                request.shelterId().trim(),
                request.quantity(),
                reqVersion);

        ClaimService.CreateClaimResult result = claimService.createClaim(actor, idempotencyKey, cmd);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(ClaimResponse.from(result.claim()));
    }

    @Operation(
            summary = "Approve a requested claim (COORDINATOR)",
            description = "Transitions REQUESTED -> CLAIMED, reserves stock and shelter request need, resets expiresAt to now + 24h, sets activeExpiryPk=ACTIVE, and logs CLAIMED to ledger."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Claim approved (CLAIMED)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ClaimResponse.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing or blank X-Actor-Id header",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Claim not found",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "INVALID_TRANSITION, OUT_OF_STOCK, NEED_CLOSED, or INSUFFICIENT_NEED",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            )
    })
    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @PostMapping("/{claimId}/approve")
    public ResponseEntity<ClaimResponse> approve(
            @PathVariable String claimId,
            Authentication authentication) {
        requireLegacyWorkflow();
        return ResponseEntity.ok(ClaimResponse.from(claimService.approve(claimId, CurrentActor.id(authentication))));
    }

    @Operation(
            summary = "Decline a requested claim (COORDINATOR)",
            description = "Transitions REQUESTED -> DECLINED without modifying stock or shelter request counters."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Claim declined (DECLINED)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ClaimResponse.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing or blank X-Actor-Id header",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Claim not found",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "INVALID_TRANSITION",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            )
    })
    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @PostMapping("/{claimId}/decline")
    public ResponseEntity<ClaimResponse> decline(
            @PathVariable String claimId,
            Authentication authentication) {
        return ResponseEntity.ok(ClaimResponse.from(claimService.decline(claimId, CurrentActor.id(authentication))));
    }

    @Operation(summary = "List claims for the current volunteer (VOLUNTEER)")
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Claims owned by the volunteer",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            array = @ArraySchema(schema = @Schema(implementation = ClaimResponse.class)))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing or blank X-Actor-Id header",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            )
    })
    @PreAuthorize("hasRole('VOLUNTEER')")
    @GetMapping("/mine")
    public ResponseEntity<List<ClaimResponse>> getMyClaims(Authentication authentication) {
        return ResponseEntity.ok(
                claimService.listByVolunteer(CurrentActor.id(authentication)).stream()
                        .map(ClaimResponse::from)
                        .toList());
    }

    @Operation(summary = "Get a single claim by ID")
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Claim found",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ClaimResponse.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Claim not found",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            )
    })
    @GetMapping("/{claimId}")
    public ResponseEntity<ClaimResponse> getClaim(@PathVariable String claimId) {
        return ResponseEntity.ok(ClaimResponse.from(claimService.getById(claimId)));
    }

    @Operation(
            summary = "Mark a claim as picked up (VOLUNTEER)",
            description = "Transitions CLAIMED -> PICKED_UP before expiresAt. Idempotent if already PICKED_UP."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Claim marked as PICKED_UP",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ClaimResponse.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing or blank X-Actor-Id header",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "FORBIDDEN — actor is not the claim owner",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Claim not found",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "CLAIM_EXPIRED or INVALID_TRANSITION",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            )
    })
    @PreAuthorize("hasRole('VOLUNTEER')")
    @PostMapping("/{claimId}/pickup")
    public ResponseEntity<ClaimResponse> pickup(
            @PathVariable String claimId,
            Authentication authentication) {
        return ResponseEntity.ok(ClaimResponse.from(claimService.pickup(claimId, CurrentActor.id(authentication))));
    }

    @Operation(
            summary = "Mark a claim as delivered (VOLUNTEER)",
            description = "Transitions PICKED_UP -> DELIVERED, updates stock and shelter fulfillment counters, and flips the shelter request to FULFILLED when unfulfilled reaches 0. Idempotent if already DELIVERED."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Claim marked as DELIVERED",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ClaimResponse.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing or blank X-Actor-Id header",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "FORBIDDEN — actor is not the claim owner",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Claim not found",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "INVALID_TRANSITION or NEED_CHANGED",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            )
    })
    @PreAuthorize("hasRole('VOLUNTEER')")
    @PostMapping("/{claimId}/deliver")
    public ResponseEntity<ClaimResponse> deliver(
            @PathVariable String claimId,
            Authentication authentication) {
        return ResponseEntity.ok(ClaimResponse.from(claimService.deliver(claimId, CurrentActor.id(authentication))));
    }

    @Operation(
            summary = "Cancel a claim (VOLUNTEER)",
            description = "Transitions REQUESTED -> CANCELLED without stock changes, or CLAIMED/PICKED_UP -> CANCELLED while restoring stock and shelter remainingNeed. Idempotent if already CANCELLED."
    )
    @ApiResponses({
            @ApiResponse(
                    responseCode = "200",
                    description = "Claim cancelled",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ClaimResponse.class))
            ),
            @ApiResponse(
                    responseCode = "400",
                    description = "Missing or blank X-Actor-Id header",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "403",
                    description = "FORBIDDEN — actor is not the claim owner",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "404",
                    description = "Claim not found",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            ),
            @ApiResponse(
                    responseCode = "409",
                    description = "INVALID_TRANSITION (e.g., already DELIVERED or DECLINED)",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = ApiError.class))
            )
    })
    @PreAuthorize("hasRole('VOLUNTEER')")
    @PostMapping("/{claimId}/cancel")
    public ResponseEntity<ClaimResponse> cancel(
            @PathVariable String claimId,
            Authentication authentication) {
        return ResponseEntity.ok(ClaimResponse.from(claimService.cancel(claimId, CurrentActor.id(authentication))));
    }

    @PreAuthorize("hasRole('INVENTORY_MANAGER')")
    @Operation(summary = "List claims (optionally filtered by status, e.g. REQUESTED)")
    @GetMapping
    public List<ClaimResponse> listClaims(
            @Parameter(description = "Optional ClaimStatus filter (e.g. REQUESTED, HOLD, CLAIMED, PICKED_UP, DELIVERED)")
            @RequestParam(required = false) String status) {
        return claimService.listClaims(status);
    }
}
