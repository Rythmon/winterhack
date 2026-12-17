package com.blanketrun.service;

import java.util.Collections;
import java.util.Map;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Lightweight representation of a {@code BlanketRun_ShelterRequests} DynamoDB Stream record
 * ({@code NEW_AND_OLD_IMAGES}), preserving {@code sequenceNumber} for Lambda partial-batch
 * {@code itemIdentifier} reporting.
 */
public class ShelterRequestStreamRecord {

    private final String eventId;
    private final String sequenceNumber;
    private final String eventName;
    private final Map<String, AttributeValue> oldImage;
    private final Map<String, AttributeValue> newImage;

    public ShelterRequestStreamRecord(
            String eventId,
            String sequenceNumber,
            String eventName,
            Map<String, AttributeValue> oldImage,
            Map<String, AttributeValue> newImage) {
        this.eventId = eventId;
        this.sequenceNumber = sequenceNumber;
        this.eventName = eventName;
        this.oldImage = oldImage != null ? oldImage : Collections.emptyMap();
        this.newImage = newImage != null ? newImage : Collections.emptyMap();
    }

    public String getEventId() {
        return eventId;
    }

    public String getSequenceNumber() {
        return sequenceNumber;
    }

    public String getEventName() {
        return eventName;
    }

    public Map<String, AttributeValue> getOldImage() {
        return oldImage;
    }

    public Map<String, AttributeValue> getNewImage() {
        return newImage;
    }
}
