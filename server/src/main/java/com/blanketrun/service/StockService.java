package com.blanketrun.service;

import com.blanketrun.dto.DonationRequest;
import com.blanketrun.dto.StockItemResponse;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.CollectionPoint;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.CollectionPointRepository;
import com.blanketrun.repository.StockRepository;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class StockService {

    private final CollectionPointRepository collectionPointRepository;
    private final StockRepository stockRepository;
    public StockService(CollectionPointRepository collectionPointRepository, StockRepository stockRepository) {
        this.collectionPointRepository = collectionPointRepository;
        this.stockRepository = stockRepository;
    }

    public List<StockItemResponse> getStockForCollectionPoint(String cpId){
        collectionPointRepository.findById(cpId)
                .orElseThrow(()->new NotFoundException("Collection point not found: " + cpId,
                        Map.of("cpId", cpId)));

        return stockRepository.findByCpId(cpId).stream()
                .map(StockItemResponse::from)
                .toList();
    }
    public StockItemResponse addDonation(String cpId, DonationRequest request, String actorId) {
        CollectionPoint cp =collectionPointRepository.findById(cpId)
                .orElseThrow(() -> new NotFoundException(
                        "Collection point not found: " + cpId,
                        Map.of("cpId", cpId)
                ));
        if (!Boolean.TRUE.equals(cp.getActive())) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("cpId", cpId);
            details.put("active", cp.getActive());
            throw new ConflictException(
                    "COLLECTION_POINT_INACTIVE",
                    "Cannot record donation: collection point is inactive",
                    details
            );
        }

        String itemType = request.itemType().name();
        stockRepository.recordDonation(cpId, itemType, request.qty(), actorId, request.note());

        Stock updated = stockRepository.findByKey(cpId, itemType)
                .orElseThrow(() -> new NotFoundException(
                        "Stock item not found after donation",
                        Map.of("cpId", cpId, "itemType", itemType)
                ));

        return StockItemResponse.from(updated);
    }
}

