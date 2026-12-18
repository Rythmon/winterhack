package com.blanketrun.service;

import com.blanketrun.dto.ShelterRequestResponse;
import com.blanketrun.dto.UpdateShelterRequest;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.ItemType;
import com.blanketrun.model.RequestStatus;
import com.blanketrun.model.Shelter;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.repository.ShelterRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShelterServiceTest {

    @Mock
    private ShelterRepository shelterRepository;

    @Mock
    private ShelterRequestRepository shelterRequestRepository;

    @InjectMocks
    private ShelterService shelterService;

    @Test
    void upsertRequest_createsNewRequestWhenNoneExists() {
        ShelterRequest created = request("sh-1", ItemType.BLANKET, 40, 0, 0, RequestStatus.OPEN, 1L);

        when(shelterRepository.findById("sh-1")).thenReturn(Optional.of(shelter("sh-1")));
        when(shelterRequestRepository.findByKey("sh-1", "BLANKET"))
                .thenReturn(Optional.empty())
                .thenReturn(Optional.of(created));

        ShelterRequestResponse response = shelterService.upsertRequest(
                "sh-1",
                new UpdateShelterRequest(ItemType.BLANKET, 40, null)
        );

        verify(shelterRequestRepository).createRequest("sh-1", ItemType.BLANKET, 40);
        verify(shelterRequestRepository, never()).updateRequest(any(), any(), anyInt(), anyInt(), any(), anyLong());
        assertThat(response.itemType()).isEqualTo(ItemType.BLANKET);
        assertThat(response.needed()).isEqualTo(40);
        assertThat(response.status()).isEqualTo(RequestStatus.OPEN);
        assertThat(response.version()).isEqualTo(1L);
    }

    @Test
    void upsertRequest_createWithPositiveExpectedVersion_throwsVersionConflict() {
        when(shelterRepository.findById("sh-1")).thenReturn(Optional.of(shelter("sh-1")));
        when(shelterRequestRepository.findByKey("sh-1", "BLANKET")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> shelterService.upsertRequest(
                "sh-1",
                new UpdateShelterRequest(ItemType.BLANKET, 25, 1L)
        ))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> {
                    ConflictException ce = (ConflictException) ex;
                    assertThat(ce.getCode()).isEqualTo("VERSION_CONFLICT");
                    assertThat(ce.getDetails()).containsEntry("shelterId", "sh-1");
                });

        verify(shelterRequestRepository, never()).createRequest(any(), any(), anyInt());
    }

    @Test
    void upsertRequest_staleVersion_throwsVersionConflictWithCurrentVersion() {
        ShelterRequest existing = request("sh-1", ItemType.BLANKET, 30, 5, 0, RequestStatus.OPEN, 3L);

        when(shelterRepository.findById("sh-1")).thenReturn(Optional.of(shelter("sh-1")));
        when(shelterRequestRepository.findByKey("sh-1", "BLANKET")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> shelterService.upsertRequest(
                "sh-1",
                new UpdateShelterRequest(ItemType.BLANKET, 40, 2L)
        ))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> {
                    ConflictException ce = (ConflictException) ex;
                    assertThat(ce.getCode()).isEqualTo("VERSION_CONFLICT");
                    assertThat(ce.getDetails()).containsEntry("currentVersion", 3L);
                });

        verify(shelterRequestRepository, never()).updateRequest(any(), any(), anyInt(), anyInt(), any(), anyLong());
    }

    @Test
    void upsertRequest_nullCurrentVersionOnExistingRow_isNullSafeInConflictDetails() {
        ShelterRequest existing = request("sh-1", ItemType.BLANKET, 30, 5, 0, RequestStatus.OPEN, null);

        when(shelterRepository.findById("sh-1")).thenReturn(Optional.of(shelter("sh-1")));
        when(shelterRequestRepository.findByKey("sh-1", "BLANKET")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> shelterService.upsertRequest(
                "sh-1",
                new UpdateShelterRequest(ItemType.BLANKET, 40, 1L)
        ))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> {
                    ConflictException ce = (ConflictException) ex;
                    assertThat(ce.getCode()).isEqualTo("VERSION_CONFLICT");
                    assertThat(ce.getDetails()).containsKey("currentVersion");
                    assertThat(ce.getDetails().get("currentVersion")).isNull();
                });
    }

    @Test
    void upsertRequest_concurrentUpdateConditionalFailure_throwsVersionConflict() {
        ShelterRequest existing = request("sh-1", ItemType.BLANKET, 30, 5, 0, RequestStatus.OPEN, 2L);

        when(shelterRepository.findById("sh-1")).thenReturn(Optional.of(shelter("sh-1")));
        when(shelterRequestRepository.findByKey("sh-1", "BLANKET")).thenReturn(Optional.of(existing));
        doThrow(ConditionalCheckFailedException.builder().message("stale").build())
                .when(shelterRequestRepository)
                .updateRequest("sh-1", ItemType.BLANKET, 35, 5, RequestStatus.OPEN, 2L);

        assertThatThrownBy(() -> shelterService.upsertRequest(
                "sh-1",
                new UpdateShelterRequest(ItemType.BLANKET, 35, 2L)
        ))
                .isInstanceOf(ConflictException.class)
                .extracting(ex -> ((ConflictException) ex).getCode())
                .isEqualTo("VERSION_CONFLICT");
    }

    @Test
    void upsertRequest_neededBelowFulfilled_throwsNeedBelowFulfilled() {
        ShelterRequest existing = request("sh-1", ItemType.BLANKET, 30, 12, 5, RequestStatus.OPEN, 2L);

        when(shelterRepository.findById("sh-1")).thenReturn(Optional.of(shelter("sh-1")));
        when(shelterRequestRepository.findByKey("sh-1", "BLANKET")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> shelterService.upsertRequest(
                "sh-1",
                new UpdateShelterRequest(ItemType.BLANKET, 10, 2L)
        ))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> {
                    ConflictException ce = (ConflictException) ex;
                    assertThat(ce.getCode()).isEqualTo("NEED_BELOW_FULFILLED");
                    assertThat(ce.getDetails())
                            .containsEntry("fulfilled", 12)
                            .containsEntry("requestedNeeded", 10);
                });

        verify(shelterRequestRepository, never()).updateRequest(any(), any(), anyInt(), anyInt(), any(), anyLong());
    }

    @Test
    void upsertRequest_neededEqualsFulfilled_marksStatusFulfilled() {
        ShelterRequest existing = request("sh-1", ItemType.BLANKET, 30, 12, 0, RequestStatus.OPEN, 2L);
        ShelterRequest updated = request("sh-1", ItemType.BLANKET, 12, 12, 0, RequestStatus.FULFILLED, 3L);

        when(shelterRepository.findById("sh-1")).thenReturn(Optional.of(shelter("sh-1")));
        when(shelterRequestRepository.findByKey("sh-1", "BLANKET"))
                .thenReturn(Optional.of(existing))
                .thenReturn(Optional.of(updated));

        ShelterRequestResponse response = shelterService.upsertRequest(
                "sh-1",
                new UpdateShelterRequest(ItemType.BLANKET, 12, 2L)
        );

        verify(shelterRequestRepository).updateRequest(
                "sh-1", ItemType.BLANKET, 12, -18, RequestStatus.FULFILLED, 2L
        );
        assertThat(response.status()).isEqualTo(RequestStatus.FULFILLED);
    }

    @Test
    void upsertRequest_cutBelowInTransit_isAllowedWhenAtOrAboveFulfilled() {
        ShelterRequest existing = request("sh-1", ItemType.BLANKET, 30, 5, 15, RequestStatus.OPEN, 2L);
        ShelterRequest updated = request("sh-1", ItemType.BLANKET, 10, 5, 15, RequestStatus.OPEN, 3L);

        when(shelterRepository.findById("sh-1")).thenReturn(Optional.of(shelter("sh-1")));
        when(shelterRequestRepository.findByKey("sh-1", "BLANKET"))
                .thenReturn(Optional.of(existing))
                .thenReturn(Optional.of(updated));

        ShelterRequestResponse response = shelterService.upsertRequest(
                "sh-1",
                new UpdateShelterRequest(ItemType.BLANKET, 10, 2L)
        );

        verify(shelterRequestRepository).updateRequest(
                "sh-1", ItemType.BLANKET, 10, -20, RequestStatus.OPEN, 2L
        );
        assertThat(response.needed()).isEqualTo(10);
        assertThat(response.remainingNeed()).isEqualTo(-10);
        assertThat(response.status()).isEqualTo(RequestStatus.OPEN);
    }

    @Test
    void upsertRequest_missingCountersOnExistingRow_throwsClearIllegalState() {
        ShelterRequest corrupted = request("sh-1", ItemType.BLANKET, null, null, 0, RequestStatus.OPEN, 2L);

        when(shelterRepository.findById("sh-1")).thenReturn(Optional.of(shelter("sh-1")));
        when(shelterRequestRepository.findByKey("sh-1", "BLANKET")).thenReturn(Optional.of(corrupted));

        assertThatThrownBy(() -> shelterService.upsertRequest(
                "sh-1",
                new UpdateShelterRequest(ItemType.BLANKET, 20, 2L)
        ))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("needed")
                .hasMessageContaining("fulfilled");
    }

    @Test
    void upsertRequest_unknownShelter_throwsNotFound() {
        when(shelterRepository.findById("sh-missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> shelterService.upsertRequest(
                "sh-missing",
                new UpdateShelterRequest(ItemType.BLANKET, 10, null)
        )).isInstanceOf(NotFoundException.class);
    }

    private static Shelter shelter(String id) {
        Shelter s = new Shelter();
        s.setShelterId(id);
        s.setName("Test Shelter");
        return s;
    }

    private static ShelterRequest request(String shelterId, ItemType itemType,
                                          Integer needed, Integer fulfilled, Integer inTransit,
                                          RequestStatus status, Long version) {
        ShelterRequest r = new ShelterRequest();
        r.setShelterId(shelterId);
        r.setItemType(itemType);
        r.setNeeded(needed);
        r.setFulfilled(fulfilled);
        r.setInTransit(inTransit);
        if (needed != null && fulfilled != null) {
            r.setUnfulfilled(needed - fulfilled);
            if (inTransit != null) {
                r.setRemainingNeed(needed - fulfilled - inTransit);
            }
        }
        r.setStatus(status);
        r.setVersion(version);
        r.setUpdatedAt("2026-12-18T10:00:00Z");
        return r;
    }
}
