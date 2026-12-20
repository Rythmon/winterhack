package com.blanketrun.model;

import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondaryPartitionKey;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbSecondarySortKey;

@DynamoDbBean
public class Donation {

    private String donationId;
    private String cpId;
    private String itemType;
    private Integer qty;
    private String status;
    private String donorId;
    private String requestId;
    private String shortageId;
    private String note;
    private String createdAt;
    private String confirmedAt;
    private String confirmedBy;
    private Double latitude;
    private Double longitude;
    private Boolean autoCaptureHolds;
    private Integer capturedQty;
    private Integer routedToAvailable;

    @DynamoDbPartitionKey
    public String getDonationId() { return donationId; }
    public void setDonationId(String donationId) { this.donationId = donationId; }

    @DynamoDbSecondaryPartitionKey(indexNames = "cpId-index")
    public String getCpId() { return cpId; }
    public void setCpId(String cpId) { this.cpId = cpId; }

    public String getItemType() { return itemType; }
    public void setItemType(String itemType) { this.itemType = itemType; }

    public Integer getQty() { return qty; }
    public void setQty(Integer qty) { this.qty = qty; }

    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    @DynamoDbSecondaryPartitionKey(indexNames = "donorId-index")
    public String getDonorId() { return donorId; }
    public void setDonorId(String donorId) { this.donorId = donorId; }

    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }

    public String getShortageId() { return shortageId; }
    public void setShortageId(String shortageId) { this.shortageId = shortageId; }

    public String getNote() { return note; }
    public void setNote(String note) { this.note = note; }

    @DynamoDbSecondarySortKey(indexNames = {"cpId-index", "donorId-index"})
    public String getCreatedAt() { return createdAt; }
    public void setCreatedAt(String createdAt) { this.createdAt = createdAt; }

    public String getConfirmedAt() { return confirmedAt; }
    public void setConfirmedAt(String confirmedAt) { this.confirmedAt = confirmedAt; }

    public String getConfirmedBy() { return confirmedBy; }
    public void setConfirmedBy(String confirmedBy) { this.confirmedBy = confirmedBy; }

    public Double getLatitude() { return latitude; }
    public void setLatitude(Double latitude) { this.latitude = latitude; }

    public Double getLongitude() { return longitude; }
    public void setLongitude(Double longitude) { this.longitude = longitude; }

    public Boolean getAutoCaptureHolds() { return autoCaptureHolds; }
    public void setAutoCaptureHolds(Boolean autoCaptureHolds) { this.autoCaptureHolds = autoCaptureHolds; }

    public Integer getCapturedQty() { return capturedQty; }
    public void setCapturedQty(Integer capturedQty) { this.capturedQty = capturedQty; }

    public Integer getRoutedToAvailable() { return routedToAvailable; }
    public void setRoutedToAvailable(Integer routedToAvailable) { this.routedToAvailable = routedToAvailable; }
}
