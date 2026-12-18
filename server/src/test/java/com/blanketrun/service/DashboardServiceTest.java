package com.blanketrun.service;

import com.blanketrun.dto.DashboardResponse;
import com.blanketrun.model.ItemType;
import com.blanketrun.model.RequestStatus;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DashboardServiceTest {

    @Mock
    private StockRepository stockRepository;

    @Mock
    private ShelterRequestRepository shelterRequestRepository;

    @InjectMocks
    private DashboardService dashboardService;

    @Test
    void getSummary_nullCountersOnStockAndRequests_areTreatedAsZeroWithoutNpe() {
        Stock sparseStock = new Stock();
        sparseStock.setCpId("cp-1");
        sparseStock.setItemType("BLANKET");

        Stock populatedStock = new Stock();
        populatedStock.setCpId("cp-2");
        populatedStock.setItemType("BLANKET");
        populatedStock.setAvailable(15);
        populatedStock.setReserved(5);
        populatedStock.setDelivered(10);
        populatedStock.setTotalDonated(30);

        ShelterRequest sparseRequest = new ShelterRequest();
        sparseRequest.setShelterId("sh-1");
        sparseRequest.setItemType(ItemType.BLANKET);
        sparseRequest.setStatus(RequestStatus.OPEN);

        when(stockRepository.findAll()).thenReturn(List.of(sparseStock, populatedStock));
        when(shelterRequestRepository.findByStatus("OPEN")).thenReturn(List.of(sparseRequest));

        DashboardResponse summary = dashboardService.getSummary();

        assertThat(summary.totalDonated()).isEqualTo(30);
        assertThat(summary.totalAvailable()).isEqualTo(15);
        assertThat(summary.totalInTransit()).isEqualTo(5);
        assertThat(summary.totalDelivered()).isEqualTo(10);
        assertThat(summary.openNeeds()).isEqualTo(0);
    }

    @Test
    void getSummary_negativeRemainingNeed_doesNotOffsetOtherSheltersOpenNeed() {
        // Shelter A cut needed below fulfilled + inTransit -> remainingNeed = -10
        ShelterRequest overClaimed = new ShelterRequest();
        overClaimed.setShelterId("sh-1");
        overClaimed.setItemType(ItemType.BLANKET);
        overClaimed.setStatus(RequestStatus.OPEN);
        overClaimed.setNeeded(10);
        overClaimed.setFulfilled(5);
        overClaimed.setInTransit(15);
        overClaimed.setRemainingNeed(-10);
        overClaimed.setUnfulfilled(5);

        // Shelter B still legitimately needs 25
        ShelterRequest normalOpen = new ShelterRequest();
        normalOpen.setShelterId("sh-2");
        normalOpen.setItemType(ItemType.BLANKET);
        normalOpen.setStatus(RequestStatus.OPEN);
        normalOpen.setNeeded(30);
        normalOpen.setFulfilled(5);
        normalOpen.setInTransit(0);
        normalOpen.setRemainingNeed(25);
        normalOpen.setUnfulfilled(25);

        when(stockRepository.findAll()).thenReturn(List.of());
        when(shelterRequestRepository.findByStatus("OPEN")).thenReturn(List.of(overClaimed, normalOpen));

        DashboardResponse summary = dashboardService.getSummary();

        assertThat(summary.openNeeds()).isEqualTo(25);
    }
}