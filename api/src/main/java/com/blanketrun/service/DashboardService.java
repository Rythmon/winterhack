package com.blanketrun.service;

import com.blanketrun.dto.DashboardResponse;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class DashboardService {

    private final StockRepository stockRepository;
    private final ShelterRequestRepository shelterRequestRepository;

    public DashboardService(StockRepository stockRepository,
                            ShelterRequestRepository shelterRequestRepository) {
        this.stockRepository = stockRepository;
        this.shelterRequestRepository = shelterRequestRepository;
    }

    public DashboardResponse getSummary() {
        List<Stock> allStock = stockRepository.findAll();
        List<ShelterRequest> openRequests = shelterRequestRepository.findByStatus("OPEN");

        int totalDonated = 0;
        int totalAvailable = 0;
        int totalInTransit = 0;
        int totalDelivered = 0;

        for (Stock s : allStock) {
            totalDonated += safeInt(s.getTotalDonated());
            totalAvailable += safeInt(s.getAvailable());
            totalInTransit += safeInt(s.getReserved());
            totalDelivered += safeInt(s.getDelivered());
        }

        int openNeeds = openRequests.stream()
                .mapToInt(req -> Math.max(0, safeInt(req.getRemainingNeed())))
                .sum();

        return new DashboardResponse(
                totalDonated,
                totalAvailable,
                totalInTransit,
                totalDelivered,
                openNeeds
        );
    }

    private int safeInt(Integer value) {
        return value == null ? 0 : value;
    }
}
