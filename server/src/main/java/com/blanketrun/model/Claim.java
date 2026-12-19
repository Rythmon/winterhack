package com.blanketrun.model;

import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondaryPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondarySortKey;

@DynamoDbBean
public class Claim {

    private String claimId;
    private String cpId;
    private String itemType;
    private String shelterId;
    private String shelterItemKey;
    private int quantity;
    private ClaimStatus status;
    private long requestVersion;
    private long version;
    private String volunteerId;
    private String createdAt;
    private String updatedAt;
    private long expiresAt;

    public Claim() {
    }

    public Claim(
            String claimId,
            String cpId,
            String itemType,
            String shelterId,
            String shelterItemKey,
            int quantity,
            ClaimStatus status,
            long requestVersion,
            long version,
            String volunteerId,
            String createdAt,
            String updatedAt,
            long expiresAt) {
        this.claimId = claimId;
        this.cpId = cpId;
        this.itemType = itemType;
        this.shelterId = shelterId;
        this.shelterItemKey = shelterItemKey;
        this.quantity = quantity;
        this.status = status;
        this.requestVersion = requestVersion;
        this.version = version;
        this.volunteerId = volunteerId;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.expiresAt = expiresAt;
    }

    @DynamoDbPartitionKey
    public String getClaimId() {
        return claimId;
    }

    public void setClaimId(String claimId) {
        this.claimId = claimId;
    }

    public String getCpId() {
        return cpId;
    }

    public void setCpId(String cpId) {
        this.cpId = cpId;
    }

    public String getItemType() {
        return itemType;
    }

    public void setItemType(String itemType) {
        this.itemType = itemType;
    }

    public String getShelterId() {
        return shelterId;
    }

    public void setShelterId(String shelterId) {
        this.shelterId = shelterId;
    }

    @DynamoDbSecondaryPartitionKey(indexNames = "shelter-item-index")
    public String getShelterItemKey() {
        return shelterItemKey;
    }

    public void setShelterItemKey(String shelterItemKey) {
        this.shelterItemKey = shelterItemKey;
    }

    public int getQuantity() {
        return quantity;
    }

    public void setQuantity(int quantity) {
        this.quantity = quantity;
    }

    @DynamoDbSecondaryPartitionKey(indexNames = "status-expires-index")
    @DynamoDbSecondarySortKey(indexNames = "shelter-item-index")
    public ClaimStatus getStatus() {
        return status;
    }

    public void setStatus(ClaimStatus status) {
        this.status = status;
    }

    public long getRequestVersion() {
        return requestVersion;
    }

    public void setRequestVersion(long requestVersion) {
        this.requestVersion = requestVersion;
    }

    public long getVersion() {
        return version;
    }

    public void setVersion(long version) {
        this.version = version;
    }

    @DynamoDbSecondaryPartitionKey(indexNames = "volunteerId-index")
    public String getVolunteerId() {
        return volunteerId;
    }

    public void setVolunteerId(String volunteerId) {
        this.volunteerId = volunteerId;
    }

    @DynamoDbSecondarySortKey(indexNames = "volunteerId-index")
    public String getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(String createdAt) {
        this.createdAt = createdAt;
    }

    public String getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(String updatedAt) {
        this.updatedAt = updatedAt;
    }

    @DynamoDbSecondarySortKey(indexNames = "status-expires-index")
    public long getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(long expiresAt) {
        this.expiresAt = expiresAt;
    }
}