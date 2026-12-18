package com.blanketrun.model;

import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondaryPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondarySortKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSortKey;

/**
 * Maps to the {@code BlanketRun_ShelterRequests} table, including GSI {@code status-index}.
 * Maintains {@code remainingNeed = needed - fulfilled - inTransit} (which may dip negative
 * if a shelter lowers {@code needed} mid-route) and {@code unfulfilled = needed - fulfilled}.
 */
@DynamoDbBean
public class ShelterRequest {

    public static final String STATUS_INDEX = "status-index";
    public static final String STATUS_OPEN = "OPEN";
    public static final String STATUS_FULFILLED = "FULFILLED";
    public static final String STATUS_CLOSED = "CLOSED";

    private String shelterId;
    private String itemType;
    private Integer needed;
    private Integer fulfilled;
    private Integer inTransit;
    private Integer remainingNeed;
    private Integer unfulfilled;
    private String status;
    private String shelterItemKey;
    private Long version;
    private String updatedAt;

    public ShelterRequest() {
    }

    public static String buildShelterItemKey(String shelterId, String itemType) {
        return shelterId + "#" + itemType;
    }

    @DynamoDbPartitionKey
    public String getShelterId() {
        return shelterId;
    }

    public void setShelterId(String shelterId) {
        this.shelterId = shelterId;
    }

    @DynamoDbSortKey
    public String getItemType() {
        return itemType;
    }

    public void setItemType(String itemType) {
        this.itemType = itemType;
    }

    public Integer getNeeded() {
        return needed;
    }

    public void setNeeded(Integer needed) {
        this.needed = needed;
    }

    public Integer getFulfilled() {
        return fulfilled;
    }

    public void setFulfilled(Integer fulfilled) {
        this.fulfilled = fulfilled;
    }

    public Integer getInTransit() {
        return inTransit;
    }

    public void setInTransit(Integer inTransit) {
        this.inTransit = inTransit;
    }

    public Integer getRemainingNeed() {
        return remainingNeed;
    }

    public void setRemainingNeed(Integer remainingNeed) {
        this.remainingNeed = remainingNeed;
    }

    public Integer getUnfulfilled() {
        return unfulfilled;
    }

    public void setUnfulfilled(Integer unfulfilled) {
        this.unfulfilled = unfulfilled;
    }

    @DynamoDbSecondaryPartitionKey(indexNames = STATUS_INDEX)
    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    @DynamoDbSecondarySortKey(indexNames = STATUS_INDEX)
    public String getShelterItemKey() {
        return shelterItemKey;
    }

    public void setShelterItemKey(String shelterItemKey) {
        this.shelterItemKey = shelterItemKey;
    }

    public Long getVersion() {
        return version;
    }

    public void setVersion(Long version) {
        this.version = version;
    }

    public String getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(String updatedAt) {
        this.updatedAt = updatedAt;
    }
}
