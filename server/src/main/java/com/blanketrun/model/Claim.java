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
    private int qty;
    private ClaimStatus status;
    private long requestVersion;
    private long version;
    private String volunteerId;
    private String createdAt;
    private String updatedAt;
    private long expiresAt;
    private String activeExpiryPk;
    private Boolean partialNotifySent;
    private Long deliveredAtEpoch;
    private Boolean shelterRequestReconciled;
    private String createdAtClaimId;
    private String statusCreatedAtClaimId;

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
        this.qty = quantity;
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

    public int getQty() {
        return qty;
    }

    public void setQty(int qty) {
        this.qty = qty;
    }

    @DynamoDbSecondaryPartitionKey(indexNames = "status-expires-index")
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

    @DynamoDbSecondarySortKey(indexNames = {"status-expires-index", "active-expiry-index"})
    public long getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(long expiresAt) {
        this.expiresAt = expiresAt;
    }

    @DynamoDbSecondaryPartitionKey(indexNames = "active-expiry-index")
    public String getActiveExpiryPk() {
        return activeExpiryPk;
    }

    public void setActiveExpiryPk(String activeExpiryPk) {
        this.activeExpiryPk = activeExpiryPk;
    }

    public Boolean getPartialNotifySent() {
        return partialNotifySent;
    }

    public void setPartialNotifySent(Boolean partialNotifySent) {
        this.partialNotifySent = partialNotifySent;
    }

    public Long getDeliveredAtEpoch() {
        return deliveredAtEpoch;
    }

    public void setDeliveredAtEpoch(Long deliveredAtEpoch) {
        this.deliveredAtEpoch = deliveredAtEpoch;
    }

    public Boolean getShelterRequestReconciled() {
        return shelterRequestReconciled;
    }

    public void setShelterRequestReconciled(Boolean shelterRequestReconciled) {
        this.shelterRequestReconciled = shelterRequestReconciled;
    }

    @DynamoDbSecondarySortKey(indexNames = "volunteerId-index")
    public String getCreatedAtClaimId() {
        return createdAtClaimId;
    }

    public void setCreatedAtClaimId(String createdAtClaimId) {
        this.createdAtClaimId = createdAtClaimId;
    }

    @DynamoDbSecondarySortKey(indexNames = "shelter-item-index")
    public String getStatusCreatedAtClaimId() {
        return statusCreatedAtClaimId;
    }

    public void setStatusCreatedAtClaimId(String statusCreatedAtClaimId) {
        this.statusCreatedAtClaimId = statusCreatedAtClaimId;
    }
}