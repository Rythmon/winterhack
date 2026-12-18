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

        Map<String, List<Stock>> stockByCp = stockRepository.findAll().stream()
                .collect(Collectors.groupingBy(Stock::getCpId));

        return points.stream()
                .map(cp -> CollectionPointResponse.from(
                        cp,
                        toStockSummary(stockByCp.getOrDefault(cp.getCpId(), List.of()))
                ))
                .toList();
    }

    public CollectionPointResponse getById(String cpId) {
        CollectionPoint cp = collectionPointRepository.findById(cpId)
                .orElseThrow(() -> new NotFoundException(
                        "Collection point not found: " + cpId,
                        Map.of("cpId", cpId)
                ));

        List<Stock> stock = stockRepository.findByCpId(cpId);
        return CollectionPointResponse.from(cp, toStockSummary(stock));
    }

    private Map<String, Integer> toStockSummary(List<Stock> stocks) {
        return stocks.stream()
                .collect(Collectors.toMap(
                        Stock::getItemType,
                        s -> s.getAvailable() == null ? 0 : s.getAvailable(),
                        Integer::sum
                ));
    }
}