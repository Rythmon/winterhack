package com.blanketrun.service;

import com.blanketrun.dto.DonationRequest;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.CollectionPoint;
import com.blanketrun.model.ItemType;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.CollectionPointRepository;
import com.blanketrun.repository.IdempotencyKeys;
import com.blanketrun.repository.IdempotencyRepository;
import com.blanketrun.repository.StockRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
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
import static org.mockito.ArgumentMatchers.anyInt;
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
    private IdempotencyRepository idempotencyRepository;

    @InjectMocks
    private StockService stockService;

    @Test
    void addDonation_unknownHub_throwsNotFound() {
        when(collectionPointRepository.findById("cp-missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-missing",
                new DonationRequest(ItemType.BLANKET, 10, "winter drop"),
                "coord-1",
                IDEMPOTENCY_KEY
        ))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining("cp-missing");

        verify(stockRepository, never()).recordDonation(any(), any(), anyInt(), any(), any(), any(), any());
        verifyNoInteractions(idempotencyRepository);
    }

    @Test
    void addDonation_inactiveHub_throwsCollectionPointInactive() {
        CollectionPoint cp = collectionPoint("cp-3", false);
        when(collectionPointRepository.findById("cp-3")).thenReturn(Optional.of(cp));

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-3",
                new DonationRequest(ItemType.BLANKET, 5, null),
                "coord-1",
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

        verify(stockRepository, never()).recordDonation(any(), any(), anyInt(), any(), any(), any(), any());
        verifyNoInteractions(idempotencyRepository);
    }

    @Test
    void addDonation_nullActiveFlag_failsClosedWithoutNpe() {
        CollectionPoint cp = collectionPoint("cp-3", null);
        when(collectionPointRepository.findById("cp-3")).thenReturn(Optional.of(cp));

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-3",
                new DonationRequest(ItemType.BLANKET, 5, null),
                "coord-1",
                IDEMPOTENCY_KEY
        ))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> {
                    ConflictException ce = (ConflictException) ex;
                    assertThat(ce.getCode()).isEqualTo("COLLECTION_POINT_INACTIVE");
                    assertThat(ce.getDetails()).containsKey("active");
                    assertThat(ce.getDetails().get("active")).isNull();
                });

        verify(stockRepository, never()).recordDonation(any(), any(), anyInt(), any(), any(), any(), any());
        verifyNoInteractions(idempotencyRepository);
    }

    @Test
    void addDonation_activeHub_recordsDonationAndReturnsCreatedResult() {
        CollectionPoint cp = collectionPoint("cp-1", true);
        Stock updated = stock("cp-1", "BLANKET", 55, 65);
        String expectedScopedKey = IdempotencyKeys.donateScopedKey("coord-1", IDEMPOTENCY_KEY);
        String expectedHash = IdempotencyKeys.donationRequestHash("cp-1", ItemType.BLANKET, 10);

        when(collectionPointRepository.findById("cp-1")).thenReturn(Optional.of(cp));
        when(stockRepository.findByKey("cp-1", "BLANKET")).thenReturn(Optional.of(updated));

        StockService.DonationResult result = stockService.addDonation(
                "cp-1",
                new DonationRequest(ItemType.BLANKET, 10, "drop-off"),
                "coord-1",
                IDEMPOTENCY_KEY
        );

        verify(stockRepository).recordDonation(
                "cp-1", "BLANKET", 10, "coord-1", "drop-off", expectedScopedKey, expectedHash
        );
        verifyNoInteractions(idempotencyRepository);
        assertThat(result.replayed()).isFalse();
        assertThat(result.stock().available()).isEqualTo(55);
        assertThat(result.stock().totalDonated()).isEqualTo(65);
    }

    @Test
    void addDonation_duplicateKeyWithSamePayload_returnsReplayedResult() {
        CollectionPoint cp = collectionPoint("cp-1", true);
        Stock current = stock("cp-1", "BLANKET", 55, 65);
        String scopedKey = IdempotencyKeys.donateScopedKey("coord-1", IDEMPOTENCY_KEY);
        String requestHash = IdempotencyKeys.donationRequestHash("cp-1", ItemType.BLANKET, 10);

        TransactionCanceledException canceled = txCanceledAtIndex0();
        when(collectionPointRepository.findById("cp-1")).thenReturn(Optional.of(cp));
        doThrow(canceled).when(stockRepository).recordDonation(
                "cp-1", "BLANKET", 10, "coord-1", "drop-off", scopedKey, requestHash
        );
        when(idempotencyRepository.findByScopedKey(scopedKey)).thenReturn(Optional.of(
                new IdempotencyRepository.IdempotencyRecord(
                        scopedKey, requestHash, Instant.now().plusSeconds(3600).getEpochSecond(), Instant.now()
                )
        ));
        when(stockRepository.findByKey("cp-1", "BLANKET")).thenReturn(Optional.of(current));

        StockService.DonationResult result = stockService.addDonation(
                "cp-1",
                new DonationRequest(ItemType.BLANKET, 10, "drop-off"),
                "coord-1",
                IDEMPOTENCY_KEY
        );

        assertThat(result.replayed()).isTrue();
        assertThat(result.stock().available()).isEqualTo(55);
        assertThat(result.stock().totalDonated()).isEqualTo(65);
    }

    @Test
    void addDonation_duplicateKeyWithDifferentPayload_throwsIdempotencyKeyReusedConflict() {
        CollectionPoint cp = collectionPoint("cp-1", true);
        String scopedKey = IdempotencyKeys.donateScopedKey("coord-1", IDEMPOTENCY_KEY);
        String incomingHash = IdempotencyKeys.donationRequestHash("cp-1", ItemType.BLANKET, 20);
        String previousHash = IdempotencyKeys.donationRequestHash("cp-1", ItemType.BLANKET, 10);

        TransactionCanceledException canceled = txCanceledAtIndex0();
        when(collectionPointRepository.findById("cp-1")).thenReturn(Optional.of(cp));
        doThrow(canceled).when(stockRepository).recordDonation(
                "cp-1", "BLANKET", 20, "coord-1", null, scopedKey, incomingHash
        );
        when(idempotencyRepository.findByScopedKey(scopedKey)).thenReturn(Optional.of(
                new IdempotencyRepository.IdempotencyRecord(
                        scopedKey, previousHash, Instant.now().plusSeconds(3600).getEpochSecond(), Instant.now()
                )
        ));

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-1",
                new DonationRequest(ItemType.BLANKET, 20, null),
                "coord-1",
                IDEMPOTENCY_KEY
        ))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> {
                    ConflictException ce = (ConflictException) ex;
                    assertThat(ce.getCode()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
                    assertThat(ce.getDetails()).containsEntry("idempotencyKey", IDEMPOTENCY_KEY);
                });

        verify(stockRepository, never()).findByKey(any(), any());
    }

    @Test
    void addDonation_nonIdempotencyTransactionCancellation_rethrowsOriginalException() {
        CollectionPoint cp = collectionPoint("cp-1", true);
        String scopedKey = IdempotencyKeys.donateScopedKey("coord-1", IDEMPOTENCY_KEY);
        String requestHash = IdempotencyKeys.donationRequestHash("cp-1", ItemType.BLANKET, 10);

        TransactionCanceledException otherFailure = TransactionCanceledException.builder()
                .cancellationReasons(List.of(
                        CancellationReason.builder().code("None").build(),
                        CancellationReason.builder().code("TransactionConflict").build(),
                        CancellationReason.builder().code("None").build()
                ))
                .build();

        when(collectionPointRepository.findById("cp-1")).thenReturn(Optional.of(cp));
        doThrow(otherFailure).when(stockRepository).recordDonation(
                "cp-1", "BLANKET", 10, "coord-1", null, scopedKey, requestHash
        );

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-1",
                new DonationRequest(ItemType.BLANKET, 10, null),
                "coord-1",
                IDEMPOTENCY_KEY
        )).isSameAs(otherFailure);

        verifyNoInteractions(idempotencyRepository);
        verify(stockRepository, never()).findByKey(any(), any());
    }

    private static TransactionCanceledException txCanceledAtIndex0() {
        return TransactionCanceledException.builder()
                .cancellationReasons(List.of(
                        CancellationReason.builder().code("ConditionalCheckFailed").build(),
                        CancellationReason.builder().code("None").build(),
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

    private static Stock stock(String cpId, String itemType, int available, int totalDonated) {
        Stock s = new Stock();
        s.setCpId(cpId);
        s.setItemType(itemType);
        s.setAvailable(available);
        s.setReserved(0);
        s.setDelivered(10);
        s.setTotalDonated(totalDonated);
        s.setVersion(4);
        s.setUpdatedAt("2026-12-18T10:00:00Z");
        return s;
    }
}