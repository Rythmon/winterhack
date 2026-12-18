package com.blanketrun.model;

import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbConvertedBy;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondaryPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondarySortKey;

/**
 * Maps to the {@code BlanketRun_Claims} table, including GSIs
 * {@code volunteerId-index}, {@code active-expiry-index}, and {@code shelter-item-index}.
 */
@DynamoDbBean
public class Claim {

    public static final String VOLUNTEER_ID_INDEX = "volunteerId-index";
    public static final String ACTIVE_EXPIRY_INDEX = "active-expiry-index";
    public static final String SHELTER_ITEM_INDEX = "shelter-item-index";
    public static final int EXPIRY_SHARD_COUNT = 4;

    private String claimId;
    private String volunteerId;
    private String createdAtClaimId;
    private String activeExpiryPk;
    private Long expiresAt;
    private String shelterItemKey;
    private String statusCreatedAtClaimId;
    private String cpId;
    private String shelterId;
    private String itemType;
    private Integer qty;
    private ClaimStatus status;
    private ClaimStatus previousStatus;
    private Long requestVersion;
    private String idempotencyKey;
    private String requestHash;
    private String createdAt;
    private String pickedUpAt;
    private String deliveredAt;
    private String updatedAt;
    private RerouteSuggestion rerouteSuggestion;

    public Claim() {
    }

    public static String buildShelterItemKey(String shelterId, String itemType) {
        return shelterId + "#" + itemType;
    }

    public static String buildCreatedAtClaimId(String createdAt, String claimId) {
        return createdAt + "#" + claimId;
    }

    public static String buildStatusCreatedAtClaimId(
            ClaimStatus status,
            String createdAt,
            String claimId) {
        return status.name() + "#" + createdAt + "#" + claimId;
    }

    /**
     * Returns the sparse {@code activeExpiryPk} shard for eligible {@code CLAIMED} claims,
     * and {@code null} for all other statuses so terminal/non-CLAIMED rows stay out of the GSI.
     */
    public static String computeActiveExpiryPk(String claimId, ClaimStatus status) {
        if (claimId == null || status != ClaimStatus.CLAIMED) {
            return null;
        }
        int shard = Math.floorMod(claimId.hashCode(), EXPIRY_SHARD_COUNT);
        return "CLAIMED#" + shard;
    }

    @DynamoDbPartitionKey
    public String getClaimId() {
        return claimId;
    }

    public void setClaimId(String claimId) {
        this.claimId = claimId;
    }

    @DynamoDbSecondaryPartitionKey(indexNames = VOLUNTEER_ID_INDEX)
    public String getVolunteerId() {
        return volunteerId;
    }

    public void setVolunteerId(String volunteerId) {
        this.volunteerId = volunteerId;
    }

    @DynamoDbSecondarySortKey(indexNames = VOLUNTEER_ID_INDEX)
    public String getCreatedAtClaimId() {
        return createdAtClaimId;
    }

    public void setCreatedAtClaimId(String createdAtClaimId) {
        this.createdAtClaimId = createdAtClaimId;
    }

    @DynamoDbSecondaryPartitionKey(indexNames = ACTIVE_EXPIRY_INDEX)
    public String getActiveExpiryPk() {
        return activeExpiryPk;
    }

    public void setActiveExpiryPk(String activeExpiryPk) {
        this.activeExpiryPk = activeExpiryPk;
    }

    @DynamoDbSecondarySortKey(indexNames = ACTIVE_EXPIRY_INDEX)
    public Long getExpiresAt() {
        return expiresAt;
    }

    public void setExpiresAt(Long expiresAt) {
        this.expiresAt = expiresAt;
    }

    @DynamoDbSecondaryPartitionKey(indexNames = SHELTER_ITEM_INDEX)
    public String getShelterItemKey() {
        return shelterItemKey;
    }

    public void setShelterItemKey(String shelterItemKey) {
        this.shelterItemKey = shelterItemKey;
    }

    @DynamoDbSecondarySortKey(indexNames = SHELTER_ITEM_INDEX)
    public String getStatusCreatedAtClaimId() {
        return statusCreatedAtClaimId;
    }

    public void setStatusCreatedAtClaimId(String statusCreatedAtClaimId) {
        this.statusCreatedAtClaimId = statusCreatedAtClaimId;
    }

    public String getCpId() {
        return cpId;
    }

    public void setCpId(String cpId) {
        this.cpId = cpId;
    }

    public String getShelterId() {
        return shelterId;
    }

    public void setShelterId(String shelterId) {
        this.shelterId = shelterId;
    }

    public String getItemType() {
        return itemType;
    }

    public void setItemType(String itemType) {
        this.itemType = itemType;
    }

    public Integer getQty() {
        return qty;
    }

    public void setQty(Integer qty) {
        this.qty = qty;
    }

    @DynamoDbConvertedBy(ClaimStatusConverter.class)
    public ClaimStatus getStatus() {
        return status;
    }

    public void setStatus(ClaimStatus status) {
        this.status = status;
    }

    @DynamoDbConvertedBy(NullableClaimStatusConverter.class)
    public ClaimStatus getPreviousStatus() {
        return previousStatus;
    }

    public void setPreviousStatus(ClaimStatus previousStatus) {
        this.previousStatus = previousStatus;
    }

    public Long getRequestVersion() {
        return requestVersion;
    }

    public void setRequestVersion(Long requestVersion) {
        this.requestVersion = requestVersion;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public void setIdempotencyKey(String idempotencyKey) {
        this.idempotencyKey = idempotencyKey;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public void setRequestHash(String requestHash) {
        this.requestHash = requestHash;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(String createdAt) {
        this.createdAt = createdAt;
    }

    public String getPickedUpAt() {
        return pickedUpAt;
    }

    public void setPickedUpAt(String pickedUpAt) {
        this.pickedUpAt = pickedUpAt;
    }

    public String getDeliveredAt() {
        return deliveredAt;
    }

    public void setDeliveredAt(String deliveredAt) {
        this.deliveredAt = deliveredAt;
    }

    public String getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(String updatedAt) {
        this.updatedAt = updatedAt;
    }

    public RerouteSuggestion getRerouteSuggestion() {
        return rerouteSuggestion;
    }

    public void setRerouteSuggestion(RerouteSuggestion rerouteSuggestion) {
        this.rerouteSuggestion = rerouteSuggestion;
    }
}
