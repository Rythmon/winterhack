package com.blanketrun.controller;

import com.blanketrun.dto.ShelterRequestResponse;
import com.blanketrun.dto.ShelterResponse;
import com.blanketrun.dto.UpdateShelterRequest;
import com.blanketrun.service.ShelterService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/shelters")
@Tag(name = "Shelters")
public class ShelterController {

    private final ShelterService shelterService;

    public ShelterController(ShelterService shelterService) {
        this.shelterService = shelterService;
    }

    @Operation(summary = "List all shelters with their open needs")
    @GetMapping
    public List<ShelterResponse> listShelters() {
        return shelterService.getAllWithOpenRequests();
    }

    @Operation(summary = "Get a single shelter with all its requests")
    @GetMapping("/{shelterId}")
    public ShelterResponse getShelter(@PathVariable String shelterId) {
        return shelterService.getById(shelterId);
    }

    @Operation(summary = "Create or update a shelter's need for an item type (SHELTER)")
    @PutMapping("/{shelterId}/requests")
    public ShelterRequestResponse upsertShelterRequest(
            @PathVariable String shelterId,
            @Valid @RequestBody UpdateShelterRequest request) {
        return shelterService.upsertRequest(shelterId, request);
    }
}
