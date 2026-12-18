package com.blanketrun.service;

import com.blanketrun.dto.DonationRequest;
import com.blanketrun.dto.StockItemResponse;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.CollectionPoint;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.CollectionPointRepository;
import com.blanketrun.repository.IdempotencyKeys;
import com.blanketrun.repository.IdempotencyRepository;
import com.blanketrun.repository.StockRepository;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class StockService {
    public record DonationResult(StockItemResponse stock, boolean replayed) {}

    private final CollectionPointRepository collectionPointRepository;
    private final StockRepository stockRepository;
    private final IdempotencyRepository idempotencyRepository;

    public StockService(CollectionPointRepository collectionPointRepository, StockRepository stockRepository, IdempotencyRepository idempotencyRepository) {
        this.collectionPointRepository = collectionPointRepository;
        this.stockRepository = stockRepository;
        this.idempotencyRepository = idempotencyRepository;
    }

    public List<StockItemResponse> getStockForCollectionPoint(String cpId){
        collectionPointRepository.findById(cpId)
                .orElseThrow(()->new NotFoundException("Collection point not found: " + cpId,
                        Map.of("cpId", cpId)));

        return stockRepository.findByCpId(cpId).stream()
                .map(StockItemResponse::from)
                .toList();
    }
    public DonationResult addDonation(String cpId,
                                      DonationRequest request,
                                      String actorId,
                                      String idempotencyKey) {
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
        String scopedKey = IdempotencyKeys.donateScopedKey(actorId, idempotencyKey);
        String requestHash = IdempotencyKeys.donationRequestHash(
                cpId,
                request.itemType(),
                request.qty()
        );
        String itemType = request.itemType().name();

        boolean replayed = false;
        try {
            stockRepository.recordDonation(
                    cpId,
                    itemType,
                    request.qty(),
                    actorId,
                    request.note(),
                    scopedKey,
                    requestHash
            );
        } catch (TransactionCanceledException ex) {
            if (!isIdempotencyConditionFailure(ex)) {
                throw ex;
            }

            IdempotencyRepository.IdempotencyRecord existing = idempotencyRepository
                    .findByScopedKey(scopedKey)
                    .orElseThrow(() -> ex);

            if (!existing.requestHash().equals(requestHash)) {
                throw new ConflictException(
                        "IDEMPOTENCY_KEY_REUSED",
                        "Idempotency-Key was already used with a different request payload",
                        Map.of("idempotencyKey", idempotencyKey)
                );
            }
            replayed = true;
        }

        Stock updated = stockRepository.findByKey(cpId, itemType)
                .orElseThrow(() -> new NotFoundException(
                        "Stock item not found after donation",
                        Map.of("cpId", cpId, "itemType", itemType)
                ));

        return new DonationResult(StockItemResponse.from(updated), replayed);
    }
    private boolean isIdempotencyConditionFailure(TransactionCanceledException ex) {
        List<CancellationReason> reasons = ex.cancellationReasons();
        return reasons != null
                && !reasons.isEmpty()
                && "ConditionalCheckFailed".equals(reasons.get(0).code());
    }
}

