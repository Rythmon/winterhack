package com.blanketrun.service;

import com.blanketrun.dto.DonationRequest;
import com.blanketrun.dto.DonationResponse;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.CollectionPoint;
import com.blanketrun.model.Donation;
import com.blanketrun.model.DonationStatus;
import com.blanketrun.model.ItemType;
import com.blanketrun.repository.CollectionPointRepository;
import com.blanketrun.repository.DonationRepository;
import com.blanketrun.repository.IdempotencyKeys;
import com.blanketrun.repository.IdempotencyRepository;
import com.blanketrun.repository.ShelterRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockRepository;
import com.blanketrun.model.RequestStatus;
import com.blanketrun.model.Shelter;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.Stock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StockServiceTest {

    private static final String IDEMPOTENCY_KEY = "550e8400-e29b-41d4-a716-446655440000";

    @Mock
    private CollectionPointRepository collectionPointRepository;

    @Mock
    private StockRepository stockRepository;

    @Mock
    private DonationRepository donationRepository;

    @Mock
    private IdempotencyRepository idempotencyRepository;

    @Mock
    private ShelterRepository shelterRepository;

    @Mock
    private ShelterRequestRepository shelterRequestRepository;

    @Mock
    private UrgencyPolicyEngine urgencyPolicyEngine;

    @InjectMocks
    private StockService stockService;

    @Test
    void addDonation_unknownHub_throwsNotFound() {
        when(collectionPointRepository.findById("cp-missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-missing",
                new DonationRequest(ItemType.BLANKET, 10, "winter drop"),
                "donor-1",
                IDEMPOTENCY_KEY
        ))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining("cp-missing");

        verifyNoInteractions(donationRepository, stockRepository, idempotencyRepository);
    }

    @Test
    void addDonation_inactiveHub_throwsCollectionPointInactive() {
        CollectionPoint cp = collectionPoint("cp-3", false);
        when(collectionPointRepository.findById("cp-3")).thenReturn(Optional.of(cp));

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-3",
                new DonationRequest(ItemType.BLANKET, 5, null),
                "donor-1",
                IDEMPOTENCY_KEY
        ))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> {
                    ConflictException ce = (ConflictException) ex;
                    assertThat(ce.getCode()).isEqualTo("COLLECTION_POINT_INACTIVE");
                    assertThat(ce.getDetails())
                            .containsEntry("cpId", "cp-3")
                            .containsEntry("active", false);
                });

        verifyNoInteractions(donationRepository, stockRepository, idempotencyRepository);
    }

    @Test
    void addDonation_nullActiveFlag_failsClosedWithoutNpe() {
        CollectionPoint cp = collectionPoint("cp-3", null);
        when(collectionPointRepository.findById("cp-3")).thenReturn(Optional.of(cp));

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-3",
                new DonationRequest(ItemType.BLANKET, 5, null),
                "donor-1",
                IDEMPOTENCY_KEY
        ))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> {
                    ConflictException ce = (ConflictException) ex;
                    assertThat(ce.getCode()).isEqualTo("COLLECTION_POINT_INACTIVE");
                    assertThat(ce.getDetails()).containsKey("active");
                    assertThat(ce.getDetails().get("active")).isNull();
                });

        verifyNoInteractions(donationRepository, stockRepository, idempotencyRepository);
    }

    @Test
    void addDonation_activeHub_submitsPendingDonationWithoutTouchingStock() {
        CollectionPoint cp = collectionPoint("cp-1", true);
        String expectedScopedKey = IdempotencyKeys.donateScopedKey("donor-1", IDEMPOTENCY_KEY);
        String expectedHash = IdempotencyKeys.donationRequestHash("cp-1", ItemType.BLANKET, 10, "req-42");

        when(collectionPointRepository.findById("cp-1")).thenReturn(Optional.of(cp));

        StockService.DonationResult result = stockService.addDonation(
                "cp-1",
                new DonationRequest(ItemType.BLANKET, 10, "drop-off", " req-42 "),
                "donor-1",
                IDEMPOTENCY_KEY
        );

        ArgumentCaptor<Donation> captor = ArgumentCaptor.forClass(Donation.class);
        verify(donationRepository).submitDonation(
                captor.capture(), eq(expectedScopedKey), eq(expectedHash), any(Instant.class)
        );
        verifyNoInteractions(stockRepository, idempotencyRepository);

        assertThat(result.replayed()).isFalse();
        assertThat(result.donation().status()).isEqualTo(DonationStatus.SUBMITTED.name());
        assertThat(result.donation().cpId()).isEqualTo("cp-1");
        assertThat(result.donation().itemType()).isEqualTo("BLANKET");
        assertThat(result.donation().qty()).isEqualTo(10);
        assertThat(result.donation().donorId()).isEqualTo("donor-1");
        assertThat(result.donation().requestId()).isEqualTo("req-42");
        assertThat(result.donation().donationId()).isEqualTo(captor.getValue().getDonationId());
    }

    @Test
    void addDonation_duplicateKeyWithSamePayload_returnsReplayedResult() {
        CollectionPoint cp = collectionPoint("cp-1", true);
        String scopedKey = IdempotencyKeys.donateScopedKey("donor-1", IDEMPOTENCY_KEY);
        String requestHash = IdempotencyKeys.donationRequestHash("cp-1", ItemType.BLANKET, 10, null);
        Donation existing = donation("don-1", "cp-1", "BLANKET", 10, DonationStatus.SUBMITTED, "donor-1");

        when(collectionPointRepository.findById("cp-1")).thenReturn(Optional.of(cp));
        doThrow(txCanceledAtIndex0()).when(donationRepository).submitDonation(
                any(Donation.class), eq(scopedKey), eq(requestHash), any(Instant.class)
        );
        when(idempotencyRepository.findByScopedKey(scopedKey)).thenReturn(Optional.of(
                new IdempotencyRepository.IdempotencyRecord(
                        scopedKey, requestHash, Instant.now().plusSeconds(3600).getEpochSecond(), Instant.now(), "don-1"
                )
        ));
        when(donationRepository.findById("don-1")).thenReturn(Optional.of(existing));

        StockService.DonationResult result = stockService.addDonation(
                "cp-1",
                new DonationRequest(ItemType.BLANKET, 10, "drop-off"),
                "donor-1",
                IDEMPOTENCY_KEY
        );

        assertThat(result.replayed()).isTrue();
        assertThat(result.donation().donationId()).isEqualTo("don-1");
        assertThat(result.donation().status()).isEqualTo(DonationStatus.SUBMITTED.name());
        verifyNoInteractions(stockRepository);
    }

    @Test
    void addDonation_duplicateKeyWithDifferentPayloadOrRequestId_throwsIdempotencyKeyReusedConflict() {
        CollectionPoint cp = collectionPoint("cp-1", true);
        String scopedKey = IdempotencyKeys.donateScopedKey("donor-1", IDEMPOTENCY_KEY);
        String incomingHash = IdempotencyKeys.donationRequestHash("cp-1", ItemType.BLANKET, 10, "req-2");
        String previousHash = IdempotencyKeys.donationRequestHash("cp-1", ItemType.BLANKET, 10, "req-1");

        when(collectionPointRepository.findById("cp-1")).thenReturn(Optional.of(cp));
        doThrow(txCanceledAtIndex0()).when(donationRepository).submitDonation(
                any(Donation.class), eq(scopedKey), eq(incomingHash), any(Instant.class)
        );
        when(idempotencyRepository.findByScopedKey(scopedKey)).thenReturn(Optional.of(
                new IdempotencyRepository.IdempotencyRecord(
                        scopedKey, previousHash, Instant.now().plusSeconds(3600).getEpochSecond(), Instant.now(), "don-1"
                )
        ));

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-1",
                new DonationRequest(ItemType.BLANKET, 10, null, "req-2"),
                "donor-1",
                IDEMPOTENCY_KEY
        ))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> {
                    ConflictException ce = (ConflictException) ex;
                    assertThat(ce.getCode()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
                    assertThat(ce.getDetails()).containsEntry("idempotencyKey", IDEMPOTENCY_KEY);
                });

        verify(donationRepository, never()).findById(any());
        verifyNoInteractions(stockRepository);
    }

    @Test
    void addDonation_nonIdempotencyTransactionCancellation_rethrowsOriginalException() {
        CollectionPoint cp = collectionPoint("cp-1", true);
        String scopedKey = IdempotencyKeys.donateScopedKey("donor-1", IDEMPOTENCY_KEY);
        String requestHash = IdempotencyKeys.donationRequestHash("cp-1", ItemType.BLANKET, 10, null);

        TransactionCanceledException otherFailure = TransactionCanceledException.builder()
                .cancellationReasons(List.of(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("TransactionConflict").build()
                ))
                .build();

        when(collectionPointRepository.findById("cp-1")).thenReturn(Optional.of(cp));
        doThrow(otherFailure).when(donationRepository).submitDonation(
                any(Donation.class), eq(scopedKey), eq(requestHash), any(Instant.class)
        );

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-1",
                new DonationRequest(ItemType.BLANKET, 10, null),
                "donor-1",
                IDEMPOTENCY_KEY
        )).isSameAs(otherFailure);

        verifyNoInteractions(idempotencyRepository, stockRepository);
    }

    @Test
    void confirmDonation_submitted_transitionsToReceived() {
        Donation pending = donation("don-1", "cp-1", "BLANKET", 10, DonationStatus.SUBMITTED, "donor-1");
        when(donationRepository.findById("don-1")).thenReturn(Optional.of(pending));

        DonationResponse response = stockService.confirmDonation("don-1", "coord-1");

        verify(donationRepository).confirmDonation(eq(pending), eq("coord-1"), any(Instant.class));
        assertThat(response.donationId()).isEqualTo("don-1");
        assertThat(response.status()).isEqualTo(DonationStatus.RECEIVED.name());
        assertThat(response.confirmedBy()).isEqualTo("coord-1");
        assertThat(response.confirmedAt()).isNotBlank();
    }

    @Test
    void confirmDonation_alreadyReceived_isNoOp() {
        Donation received = donation("don-1", "cp-1", "BLANKET", 10, DonationStatus.RECEIVED, "donor-1");
        received.setConfirmedBy("coord-1");
        received.setConfirmedAt("2026-12-19T08:00:00Z");
        when(donationRepository.findById("don-1")).thenReturn(Optional.of(received));

        DonationResponse response = stockService.confirmDonation("don-1", "coord-2");

        verify(donationRepository, never()).confirmDonation(any(), any(), any());
        assertThat(response.status()).isEqualTo(DonationStatus.RECEIVED.name());
        assertThat(response.confirmedBy()).isEqualTo("coord-1");
    }

    @Test
    void confirmDonation_concurrentConfirmRace_returnsReloadedReceived() {
        Donation pending = donation("don-1", "cp-1", "BLANKET", 10, DonationStatus.SUBMITTED, "donor-1");
        Donation received = donation("don-1", "cp-1", "BLANKET", 10, DonationStatus.RECEIVED, "donor-1");
        received.setConfirmedBy("coord-1");
        received.setConfirmedAt("2026-12-19T08:00:00Z");

        when(donationRepository.findById("don-1"))
                .thenReturn(Optional.of(pending))
                .thenReturn(Optional.of(received));
        doThrow(txCanceledAtIndex0()).when(donationRepository)
                .confirmDonation(eq(pending), eq("coord-2"), any(Instant.class));

        DonationResponse response = stockService.confirmDonation("don-1", "coord-2");

        assertThat(response.status()).isEqualTo(DonationStatus.RECEIVED.name());
        assertThat(response.confirmedBy()).isEqualTo("coord-1");
    }

    @Test
    void confirmDonation_autoCaptureHolds_capturesAndRoutesOverflow() {
        Donation pending = donation("don-auto", "cp-1", "BLANKET", 40, DonationStatus.SUBMITTED, "donor-1");
        pending.setAutoCaptureHolds(true);

        Shelter s3 = new Shelter();
        s3.setShelterId("sh-crit");
        s3.setUrgency(3);
        ShelterRequest r3 = new ShelterRequest();
        r3.setShelterId("sh-crit");
        r3.setItemType(ItemType.BLANKET);
        r3.setNeeded(30);
        r3.setInTransit(0);
        r3.setFulfilled(0);
        r3.setRemainingNeed(30);
        r3.setStatus(RequestStatus.OPEN);
        r3.setUpdatedAt("2026-12-19T06:00:00Z");

        UrgencyPolicyEngine realPolicy = UrgencyPolicyEngine.defaultEngine();
        StockService svc = new StockService(
                collectionPointRepository,
                stockRepository,
                donationRepository,
                idempotencyRepository,
                shelterRepository,
                shelterRequestRepository,
                realPolicy);

        when(donationRepository.findById("don-auto")).thenReturn(Optional.of(pending));
        when(stockRepository.findByKey("cp-1", "BLANKET")).thenReturn(Optional.empty());
        when(shelterRepository.findAll()).thenReturn(List.of(s3));
        when(shelterRequestRepository.findByStatus("OPEN")).thenReturn(List.of(r3));

        DonationResponse response = svc.confirmDonation("don-auto", "coord-1");

        // Level 3: Rule 1 = floor(40 * 0.90) = 36, Rule 2 = floor(30 * 0.80) = 24 -> captures 24, overflow 16
        assertThat(response.status()).isEqualTo(DonationStatus.RECEIVED.name());
        assertThat(response.autoCaptureHolds()).isTrue();
        assertThat(response.capturedQty()).isEqualTo(24);
        assertThat(response.routedToAvailable()).isEqualTo(16);
        verify(donationRepository).confirmDonationWithAutoCapture(eq(pending), eq("coord-1"), any(Instant.class), any());
    }

    @Test
    void confirmDonation_missingDonation_throwsNotFound() {
        when(donationRepository.findById("don-missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> stockService.confirmDonation("don-missing", "coord-1"))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining("don-missing");

        verify(donationRepository, never()).confirmDonation(any(), any(), any());
    }

    private static TransactionCanceledException txCanceledAtIndex0() {
        return TransactionCanceledException.builder()
                .cancellationReasons(List.of(
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .build();
    }

    private static CollectionPoint collectionPoint(String id, Boolean active) {
        CollectionPoint cp = new CollectionPoint();
        cp.setCpId(id);
        cp.setName("Hub " + id);
        cp.setActive(active);
        return cp;
    }

    private static Donation donation(
            String id, String cpId, String itemType, int qty, DonationStatus status, String donorId) {
        Donation d = new Donation();
        d.setDonationId(id);
        d.setCpId(cpId);
        d.setItemType(itemType);
        d.setQty(qty);
        d.setStatus(status.name());
        d.setDonorId(donorId);
        d.setCreatedAt("2026-12-19T07:00:00Z");
        return d;
    }
}