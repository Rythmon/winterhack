package com.blanketrun.model;

import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondaryPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondarySortKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSortKey;

@DynamoDbBean
public class ShelterRequest {

    private String shelterId;
    private ItemType itemType;
    private Integer needed;
    private Integer fulfilled;
    private Integer inTransit;
    private Integer remainingNeed;
    private Integer unfulfilled;
    private RequestStatus status;
    private Long version;
    private String updatedAt;

    public ShelterRequest() {
    }

    @DynamoDbPartitionKey
    @DynamoDbSecondarySortKey(indexNames = "status-index")
    public String getShelterId() { return shelterId; }
    public void setShelterId(String shelterId) { this.shelterId = shelterId; }

    @DynamoDbSortKey
    public ItemType getItemType() { return itemType; }
    public void setItemType(ItemType itemType) { this.itemType = itemType; }

    public Integer getNeeded() { return needed; }
    public void setNeeded(Integer needed) { this.needed = needed; }

    public Integer getFulfilled() { return fulfilled; }
    public void setFulfilled(Integer fulfilled) { this.fulfilled = fulfilled; }

    public Integer getInTransit() { return inTransit; }
    public void setInTransit(Integer inTransit) { this.inTransit = inTransit; }

    public Integer getRemainingNeed() { return remainingNeed; }
    public void setRemainingNeed(Integer remainingNeed) { this.remainingNeed = remainingNeed; }

    public Integer getUnfulfilled() { return unfulfilled; }
    public void setUnfulfilled(Integer unfulfilled) { this.unfulfilled = unfulfilled; }

    @DynamoDbSecondaryPartitionKey(indexNames = "status-index")
    public RequestStatus getStatus() { return status; }
    public void setStatus(RequestStatus status) { this.status = status; }

    public Long getVersion() { return version; }
    public void setVersion(Long version) { this.version = version; }

    public String getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(String updatedAt) { this.updatedAt = updatedAt; }
}