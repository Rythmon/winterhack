package com.blanketrun.service;

import com.blanketrun.dto.CollectionPointResponse;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.CollectionPoint;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.CollectionPointRepository;
import com.blanketrun.repository.StockRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
public class CollectionPointService {
    private final CollectionPointRepository collectionPointRepository;
    private final StockRepository stockRepository;

    public CollectionPointService(CollectionPointRepository collectionPointRepository, StockRepository stockRepository) {
        this.collectionPointRepository = collectionPointRepository;
        this.stockRepository = stockRepository;
    }

    public List<CollectionPointResponse> getAll() {
        List<CollectionPoint> points = collectionPointRepository.findAll();

        Map<String, Map<String, Integer>> stockByCp = stockRepository.findAll().stream()
                .collect(Collectors.groupingBy(
                        Stock::getCpId,
                        Collectors.toMap(
                                Stock::getItemType,
                                s -> s.getAvailable() == null ? 0 : s.getAvailable(),
                                Integer::sum
                        )
                ));

        return points.stream()
                .map(cp -> CollectionPointResponse.from(
                        cp,
                        stockByCp.getOrDefault(cp.getCpId(), Map.of())
                ))
                .toList();
    }
    public CollectionPointResponse getById(String cpId) {
        CollectionPoint cp = collectionPointRepository.findById(cpId)
                .orElseThrow(() -> new NotFoundException(
                        "Collection point not found: " + cpId,
                        Map.of("cpId", cpId)
                ));
        return CollectionPointResponse.from(cp, Map.of());
    }
}
