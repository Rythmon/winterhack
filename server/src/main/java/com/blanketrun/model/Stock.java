package com.blanketrun.model;

import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSortKey;

@DynamoDbBean
public class Stock {

    private String cpId;
    private String itemType;
    private Integer available;
    private Integer reserved;
    private Integer delivered;
    private Integer totalDonated;
    private Integer version;
    private String updatedAt;

    public Stock() {
    }

    @DynamoDbPartitionKey
    public String getCpId() { return cpId; }
    public void setCpId(String cpId) { this.cpId = cpId; }

    @DynamoDbSortKey
    public String getItemType() { return itemType; }
    public void setItemType(String itemType) { this.itemType = itemType; }

    public Integer getAvailable() { return available; }
    public void setAvailable(Integer available) { this.available = available; }

    public Integer getReserved() { return reserved; }
    public void setReserved(Integer reserved) { this.reserved = reserved; }

    public Integer getDelivered() { return delivered; }
    public void setDelivered(Integer delivered) { this.delivered = delivered; }

    public Integer getTotalDonated() { return totalDonated; }
    public void setTotalDonated(Integer totalDonated) { this.totalDonated = totalDonated; }

    public Integer getVersion() { return version; }
    public void setVersion(Integer version) { this.version = version; }

    public String getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(String updatedAt) { this.updatedAt = updatedAt; }
}
