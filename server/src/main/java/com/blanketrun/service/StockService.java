package com.blanketrun.service;

import com.blanketrun.dto.DonationRequest;
import com.blanketrun.dto.DonationResponse;
import com.blanketrun.dto.StockItemResponse;
import com.blanketrun.exception.ConflictException;
import com.blanketrun.exception.NotFoundException;
import com.blanketrun.model.CollectionPoint;
import com.blanketrun.model.Donation;
import com.blanketrun.model.DonationStatus;
import com.blanketrun.model.Shelter;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.model.Stock;
import com.blanketrun.repository.CollectionPointRepository;
import com.blanketrun.repository.DonationRepository;
import com.blanketrun.repository.IdempotencyKeys;
import com.blanketrun.repository.IdempotencyRepository;
import com.blanketrun.repository.ShelterRepository;
import com.blanketrun.repository.ShelterRequestRepository;
import com.blanketrun.repository.StockRepository;
import com.blanketrun.util.Timestamps;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.model.CancellationReason;
import software.amazon.awssdk.services.dynamodb.model.TransactionCanceledException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class StockService {

    public record DonationResult(DonationResponse donation, boolean replayed) {}

    private final CollectionPointRepository collectionPointRepository;
    private final StockRepository stockRepository;
    private final DonationRepository donationRepository;
    private final IdempotencyRepository idempotencyRepository;
    private final ShelterRepository shelterRepository;
    private final ShelterRequestRepository shelterRequestRepository;
    private final UrgencyPolicyEngine urgencyPolicyEngine;
    private final VolunteerDonationRequestService donationRequestService;

    public StockService(
            CollectionPointRepository collectionPointRepository,
            StockRepository stockRepository,
            DonationRepository donationRepository,
            IdempotencyRepository idempotencyRepository,
            ShelterRepository shelterRepository,
            ShelterRequestRepository shelterRequestRepository,
            UrgencyPolicyEngine urgencyPolicyEngine) {
        this(
                collectionPointRepository,
                stockRepository,
                donationRepository,
                idempotencyRepository,
                shelterRepository,
                shelterRequestRepository,
                urgencyPolicyEngine,
                null);
    }

    @Autowired
    public StockService(
            CollectionPointRepository collectionPointRepository,
            StockRepository stockRepository,
            DonationRepository donationRepository,
            IdempotencyRepository idempotencyRepository,
            ShelterRepository shelterRepository,
            ShelterRequestRepository shelterRequestRepository,
            UrgencyPolicyEngine urgencyPolicyEngine,
            VolunteerDonationRequestService donationRequestService) {
        this.collectionPointRepository = collectionPointRepository;
        this.stockRepository = stockRepository;
        this.donationRepository = donationRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.shelterRepository = shelterRepository;
        this.shelterRequestRepository = shelterRequestRepository;
        this.urgencyPolicyEngine = urgencyPolicyEngine;
        this.donationRequestService = donationRequestService;
    }

    public List<StockItemResponse> getStockForCollectionPoint(String cpId) {
        collectionPointRepository.findById(cpId)
                .orElseThrow(() -> new NotFoundException(
                        "Collection point not found: " + cpId,
                        Map.of("cpId", cpId)));

        return stockRepository.findByCpId(cpId).stream()
                .map(StockItemResponse::from)
                .toList();
    }
    public List<DonationResponse> listDonations(String statusParam, String cpId) {
        DonationStatus status = parseDonationStatusOrNull(statusParam);

        List<Donation> donations;
        if (cpId != null && !cpId.isBlank()) {
            donations = donationRepository.findByCpId(cpId.trim());
            if (status != null) {
                String expected = status.name();
                donations = donations.stream()
                        .filter(d -> expected.equals(d.getStatus()))
                        .toList();
            }
        } else if (status != null) {
            donations = donationRepository.findByStatus(status.name());
        } else {
            donations = donationRepository.findAll();
        }

        return donations.stream().map(DonationResponse::from).toList();
    }

    public List<DonationResponse> getMyDonations(String actorId) {
        return donationRepository.findByDonorId(actorId).stream()
                .map(DonationResponse::from)
                .toList();
    }

    private DonationStatus parseDonationStatusOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return DonationStatus.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    "Invalid donation status: " + raw + ". Allowed: SUBMITTED, RECEIVED");
        }
    }

    public DonationResult addDonation(
            String cpId,
            DonationRequest request,
            String actorId,
            String idempotencyKey) {

        CollectionPoint cp = collectionPointRepository.findById(cpId)
                .orElseThrow(() -> new NotFoundException(
                        "Collection point not found: " + cpId,
                        Map.of("cpId", cpId)));

        if (!Boolean.TRUE.equals(cp.getActive())) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("cpId", cpId);
            details.put("active", cp.getActive());
            throw new ConflictException(
                    "COLLECTION_POINT_INACTIVE",
                    "Cannot record donation: collection point is inactive",
                    details);
        }

        String normalizedRequestId = request.normalizedRequestId();
        String scopedKey = IdempotencyKeys.donateScopedKey(actorId, idempotencyKey);
        String requestHash = IdempotencyKeys.donationRequestHash(
                cpId,
                request.itemType(),
                request.qty(),
                normalizedRequestId,
                request.shortageId());

        Instant now = Instant.now();
        Donation donation = new Donation();
        donation.setDonationId(UUID.randomUUID().toString());
        donation.setCpId(cpId);
        donation.setItemType(request.itemType().name());
        donation.setQty(request.qty());
        donation.setStatus(DonationStatus.SUBMITTED.name());
        donation.setDonorId(actorId);
        donation.setRequestId(normalizedRequestId);
        donation.setShortageId(request.shortageId() == null || request.shortageId().isBlank()
                ? null : request.shortageId().trim());
        donation.setNote(request.note());
        donation.setLatitude(request.latitude());
        donation.setLongitude(request.longitude());
        donation.setAutoCaptureHolds(request.shouldAutoCaptureHolds());
        donation.setCreatedAt(Timestamps.format(now));

        try {
            donationRepository.submitDonation(donation, scopedKey, requestHash, now);
            return new DonationResult(DonationResponse.from(donation), false);
        } catch (TransactionCanceledException ex) {
            if (!isConditionFailureAt(ex, DonationRepository.IDX_IDEMPOTENCY)) {
                throw ex;
            }

            IdempotencyRepository.IdempotencyRecord existing = idempotencyRepository
                    .findByScopedKey(scopedKey)
                    .orElseThrow(() -> ex);

            if (!existing.requestHash().equals(requestHash)) {
                throw new ConflictException(
                        "IDEMPOTENCY_KEY_REUSED",
                        "Idempotency-Key was already used with a different request payload",
                        Map.of("idempotencyKey", idempotencyKey));
            }

            Donation existingDonation = donationRepository.findById(existing.donationId())
                    .orElseThrow(() -> new NotFoundException(
                            "Donation not found for idempotency key",
                            Map.of("donationId", String.valueOf(existing.donationId()))));

            return new DonationResult(DonationResponse.from(existingDonation), true);
        }
    }

    public DonationResponse confirmDonation(String donationId, String actorId) {
        Donation donation = donationRepository.findById(donationId)
                .orElseThrow(() -> new NotFoundException(
                        "Donation not found: " + donationId,
                        Map.of("donationId", donationId)));

        if (DonationStatus.RECEIVED.name().equals(donation.getStatus())) {
            return DonationResponse.from(donation);
        }

        Instant now = Instant.now();
        boolean autoCapture = Boolean.TRUE.equals(donation.getAutoCaptureHolds());
        try {
            if (autoCapture) {
                UrgencyPolicyEngine.AutoCapturePlan plan = buildAutoCapturePlan(donation, now.getEpochSecond());
                donationRepository.confirmDonationWithAutoCapture(donation, actorId, now, plan);
                donation.setCapturedQty(plan.capturedTotal());
                donation.setRoutedToAvailable(plan.routedToAvailable());
            } else {
                donationRepository.confirmDonation(donation, actorId, now);
                donation.setCapturedQty(0);
                donation.setRoutedToAvailable(donation.getQty());
            }
            donation.setStatus(DonationStatus.RECEIVED.name());
            donation.setConfirmedAt(Timestamps.format(now));
            donation.setConfirmedBy(actorId);
            if (donationRequestService != null && donation.getRequestId() != null && !donation.getRequestId().isBlank()) {
                donationRequestService.recordDonation(donation.getRequestId(), donation.getQty());
            }
            return DonationResponse.from(donation);
        } catch (TransactionCanceledException ex) {
            if (isConditionFailureAt(ex, DonationRepository.IDX_CONFIRM_DONATION)) {
                Donation reloaded = donationRepository.findById(donationId).orElse(null);
                if (reloaded != null && DonationStatus.RECEIVED.name().equals(reloaded.getStatus())) {
                    return DonationResponse.from(reloaded);
                }
            }
            throw ex;
        }
    }

    private UrgencyPolicyEngine.AutoCapturePlan buildAutoCapturePlan(Donation donation, long nowEpoch) {
        int existingAvailable = stockRepository.findByKey(donation.getCpId(), donation.getItemType())
                .map(Stock::getAvailable)
                .orElse(0);
        Map<String, Integer> urgencyByShelter = shelterRepository.findAll().stream()
                .collect(java.util.stream.Collectors.toMap(
                        Shelter::getShelterId,
                        s -> UrgencyPolicyEngine.normalizeUrgency(s.getUrgency()),
                        (a, b) -> a));
        List<UrgencyPolicyEngine.AutoCaptureCandidate> candidates = shelterRequestRepository.findByStatus("OPEN").stream()
                .filter(req -> req.getItemType() != null && donation.getItemType().equals(req.getItemType().name()))
                .map(req -> new UrgencyPolicyEngine.AutoCaptureCandidate(
                        req,
                        urgencyByShelter.getOrDefault(req.getShelterId(), 2)))
                .toList();
        return urgencyPolicyEngine.planDonationAutoCapture(
                donation.getQty(),
                donation.getItemType(),
                candidates,
                nowEpoch,
                true,
                existingAvailable);
    }

    private boolean isConditionFailureAt(TransactionCanceledException ex, int index) {
        List<CancellationReason> reasons = ex.cancellationReasons();
        return reasons != null
                && reasons.size() > index
                && "ConditionalCheckFailed".equals(reasons.get(index).code());
    }
}
