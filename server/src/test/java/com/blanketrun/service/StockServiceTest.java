package com.blanketrun.service;

import com.blanketrun.dto.DonationRequest;
import com.blanketrun.dto.StockItemResponse;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.CollectionPoint;
import com.blanketrun.model.ItemType;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.CollectionPointRepository;
import com.blanketrun.repository.StockRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StockServiceTest {

    @Mock
    private CollectionPointRepository collectionPointRepository;

    @Mock
    private StockRepository stockRepository;

    @InjectMocks
    private StockService stockService;

    @Test
    void addDonation_unknownHub_throwsNotFound() {
        when(collectionPointRepository.findById("cp-missing")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-missing",
                new DonationRequest(ItemType.BLANKET, 10, "winter drop"),
                "coord-1"
        ))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining("cp-missing");

        verify(stockRepository, never()).recordDonation(any(), any(), anyInt(), any(), any());
    }

    @Test
    void addDonation_inactiveHub_throwsCollectionPointInactive() {
        CollectionPoint cp = collectionPoint("cp-3", false);
        when(collectionPointRepository.findById("cp-3")).thenReturn(Optional.of(cp));

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-3",
                new DonationRequest(ItemType.BLANKET, 5, null),
                "coord-1"
        ))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> {
                    ConflictException ce = (ConflictException) ex;
                    assertThat(ce.getCode()).isEqualTo("COLLECTION_POINT_INACTIVE");
                    assertThat(ce.getDetails())
                            .containsEntry("cpId", "cp-3")
                            .containsEntry("active", false);
                });

        verify(stockRepository, never()).recordDonation(any(), any(), anyInt(), any(), any());
    }

    @Test
    void addDonation_nullActiveFlag_failsClosedWithoutNpe() {
        CollectionPoint cp = collectionPoint("cp-3", null);
        when(collectionPointRepository.findById("cp-3")).thenReturn(Optional.of(cp));

        assertThatThrownBy(() -> stockService.addDonation(
                "cp-3",
                new DonationRequest(ItemType.BLANKET, 5, null),
                "coord-1"
        ))
                .isInstanceOf(ConflictException.class)
                .satisfies(ex -> {
                    ConflictException ce = (ConflictException) ex;
                    assertThat(ce.getCode()).isEqualTo("COLLECTION_POINT_INACTIVE");
                    assertThat(ce.getDetails()).containsKey("active");
                    assertThat(ce.getDetails().get("active")).isNull();
                });

        verify(stockRepository, never()).recordDonation(any(), any(), anyInt(), any(), any());
    }

    @Test
    void addDonation_activeHub_recordsDonationAndReturnsUpdatedStock() {
        CollectionPoint cp = collectionPoint("cp-1", true);
        Stock updated = new Stock();
        updated.setCpId("cp-1");
        updated.setItemType("BLANKET");
        updated.setAvailable(55);
        updated.setReserved(0);
        updated.setDelivered(10);
        updated.setTotalDonated(65);
        updated.setVersion(4);
        updated.setUpdatedAt("2026-12-18T10:00:00Z");

        when(collectionPointRepository.findById("cp-1")).thenReturn(Optional.of(cp));
        when(stockRepository.findByKey("cp-1", "BLANKET")).thenReturn(Optional.of(updated));

        StockItemResponse response = stockService.addDonation(
                "cp-1",
                new DonationRequest(ItemType.BLANKET, 10, "drop-off"),
                "coord-1"
        );

        verify(stockRepository).recordDonation("cp-1", "BLANKET", 10, "coord-1", "drop-off");
        assertThat(response.available()).isEqualTo(55);
        assertThat(response.totalDonated()).isEqualTo(65);
    }

    private static CollectionPoint collectionPoint(String id, Boolean active) {
        CollectionPoint cp = new CollectionPoint();
        cp.setCpId(id);
        cp.setName("Hub " + id);
        cp.setActive(active);
        return cp;
    }
}