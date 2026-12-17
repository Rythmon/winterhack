package com.blanketrun.service;

import com.blanketrun.model.Claim;
import com.blanketrun.model.ShelterRequest;
import com.blanketrun.repository.ShelterRequestRepository;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Processes {@code BlanketRun_ShelterRequests} DynamoDB Streams records ({@code NEW_AND_OLD_IMAGES}),
 * re-reads the authoritative {@link ShelterRequest} from DynamoDB, and delegates excess/closed
 * claim detection to {@link ClaimReviewService}.
 */
@Service
public class ShelterRequestStreamProcessor {

    public static final String EVENT_INSERT = "INSERT";
    public static final String EVENT_MODIFY = "MODIFY";
    public static final String EVENT_REMOVE = "REMOVE";

    private static final Logger log = LoggerFactory.getLogger(ShelterRequestStreamProcessor.class);

    private final ClaimReviewService claimReviewService;
    private final ShelterRequestRepository shelterRequestRepository;

    public ShelterRequestStreamProcessor(
            ClaimReviewService claimReviewService,
            ShelterRequestRepository shelterRequestRepository) {
        this.claimReviewService = claimReviewService;
        this.shelterRequestRepository = shelterRequestRepository;
    }

    /**
     * Processes a batch of stream records, returning failed DynamoDB {@code sequenceNumber}s
     * so AWS Lambda {@code StreamsEventResponse} can report accurate {@code batchItemFailures}.
     */
    public StreamProcessingResult processRecords(List<ShelterRequestStreamRecord> records) {
        if (records == null || records.isEmpty()) {
            return new StreamProcessingResult(0, 0, 0, Collections.emptyList());
        }

        int processedCount = 0;
        int triggeredCount = 0;
        int flaggedClaimsCount = 0;
        List<String> failedSequenceNumbers = new ArrayList<>();

        for (ShelterRequestStreamRecord record : records) {
            if (record == null) {
                continue;
            }
            processedCount++;
            try {
                int flagged = processSingleRecord(record);
                if (flagged >= 0) {
                    triggeredCount++;
                    flaggedClaimsCount += flagged;
                }
            } catch (Exception ex) {
                log.error("Failed processing stream eventId={} seq={}: {}",
                        record.getEventId(), record.getSequenceNumber(), ex.getMessage(), ex);
                String failureIdentifier = record.getSequenceNumber() != null
                        ? record.getSequenceNumber()
                        : record.getEventId();
                if (failureIdentifier != null) {
                    failedSequenceNumbers.add(failureIdentifier);
                }
            }
        }

        return new StreamProcessingResult(
                processedCount, triggeredCount, flaggedClaimsCount, failedSequenceNumbers
        );
    }

    /**
     * Returns {@code -1} if ignored, or {@code >= 0} (number of flagged claims) if triggered.
     */
    private int processSingleRecord(ShelterRequestStreamRecord record) {
        String eventName = record.getEventName();
        if (EVENT_REMOVE.equals(eventName)) {
            log.debug("Ignoring REMOVE stream eventId={}", record.getEventId());
            return -1;
        }
        if (!EVENT_INSERT.equals(eventName) && !EVENT_MODIFY.equals(eventName)) {
            log.debug("Ignoring unsupported stream eventName={} eventId={}",
                    eventName, record.getEventId());
            return -1;
        }

        Map<String, AttributeValue> newImage = record.getNewImage();
        Map<String, AttributeValue> oldImage = record.getOldImage();

        String shelterId = getString(newImage, "shelterId");
        String itemType = getString(newImage, "itemType");
        if (shelterId == null || itemType == null) {
            log.warn("Skipping stream eventId={}: missing shelterId or itemType in NewImage",
                    record.getEventId());
            return -1;
        }

        String newStatus = getString(newImage, "status");
        Integer newRemainingNeed = getInteger(newImage, "remainingNeed");
        Long newVersion = getLong(newImage, "version");
        if (newStatus == null || newRemainingNeed == null || newVersion == null) {
            log.warn("Skipping stream eventId={}: missing status/remainingNeed/version for {}#{}",
                    record.getEventId(), shelterId, itemType);
            return -1;
        }

        String oldStatus = getString(oldImage, "status");
        Long oldVersion = getLong(oldImage, "version");

        boolean newerVersion = (oldVersion == null || newVersion > oldVersion);
        if (!newerVersion) {
            log.debug("Skipping stream eventId={}: version {} is not newer than {}",
                    record.getEventId(), newVersion, oldVersion);
            return -1;
        }

        boolean transitionedToClosed = ShelterRequest.STATUS_CLOSED.equals(newStatus)
                && !ShelterRequest.STATUS_CLOSED.equals(oldStatus);
        boolean negativeRemainingNeed = newRemainingNeed < 0;

        if (!transitionedToClosed && !negativeRemainingNeed) {
            return -1;
        }

        // Re-read authoritative ShelterRequest from DynamoDB instead of trusting stale stream image
        Optional<ShelterRequest> latestOpt = shelterRequestRepository.findById(shelterId, itemType);
        if (!latestOpt.isPresent()) {
            log.warn("Skipping stream eventId={}: ShelterRequest {}#{} no longer exists",
                    record.getEventId(), shelterId, itemType);
            return -1;
        }

        ShelterRequest latest = latestOpt.get();
        String authStatus = latest.getStatus();
        int authRemainingNeed = latest.getRemainingNeed() != null ? latest.getRemainingNeed() : 0;
        long authVersion = latest.getVersion() != null ? latest.getVersion() : newVersion;

        if (!ShelterRequest.STATUS_CLOSED.equals(authStatus) && authRemainingNeed >= 0) {
            log.info("Skipping stream eventId={}: authoritative {}#{} is {} with remainingNeed={}",
                    record.getEventId(), shelterId, itemType, authStatus, authRemainingNeed);
            return -1;
        }

        String shelterItemKey = ShelterRequest.buildShelterItemKey(shelterId, itemType);
        log.info("Triggering ClaimReviewService for {} using authoritative state "
                        + "(eventId={}, authStatus={}, authRemainingNeed={}, authVersion={})",
                shelterItemKey, record.getEventId(), authStatus, authRemainingNeed, authVersion);

        List<Claim> flagged = claimReviewService.flagExcessClaimsForReview(
                shelterId, itemType, authStatus, authRemainingNeed, authVersion, null
        );
        return flagged.size();
    }

    private String getString(Map<String, AttributeValue> image, String key) {
        if (image == null) {
            return null;
        }
        AttributeValue val = image.get(key);
        return val != null ? val.s() : null;
    }

    private Integer getInteger(Map<String, AttributeValue> image, String key) {
        if (image == null) {
            return null;
        }
        AttributeValue val = image.get(key);
        return (val != null && val.n() != null) ? Integer.valueOf(val.n()) : null;
    }

    private Long getLong(Map<String, AttributeValue> image, String key) {
        if (image == null) {
            return null;
        }
        AttributeValue val = image.get(key);
        return (val != null && val.n() != null) ? Long.valueOf(val.n()) : null;
    }

    public static class StreamProcessingResult {
        private final int processedCount;
        private final int triggeredCount;
        private final int flaggedClaimsCount;
        private final List<String> failedSequenceNumbers;

        public StreamProcessingResult(
                int processedCount,
                int triggeredCount,
                int flaggedClaimsCount,
                List<String> failedSequenceNumbers) {
            this.processedCount = processedCount;
            this.triggeredCount = triggeredCount;
            this.flaggedClaimsCount = flaggedClaimsCount;
            this.failedSequenceNumbers = failedSequenceNumbers;
        }

        public int getProcessedCount() {
            return processedCount;
        }

        public int getTriggeredCount() {
            return triggeredCount;
        }

        public int getFlaggedClaimsCount() {
            return flaggedClaimsCount;
        }

        public List<String> getFailedSequenceNumbers() {
            return failedSequenceNumbers;
        }
    }
}
