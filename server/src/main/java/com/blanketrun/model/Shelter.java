package com.blanketrun.model;

import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbPartitionKey;

@DynamoDbBean
public class Shelter {

    private String shelterId;
    private String name;
    private Double lat;
    private Double lng;
    private String address;
    private String contact;
    private String shelterUserId;
    private Integer urgency;
    private String clusterId;
    private String clusterAssignedAt;
    private String createdAt;
    private String updatedAt;

    public Shelter() {
    }

    @DynamoDbPartitionKey
    public String getShelterId() { return shelterId; }
    public void setShelterId(String shelterId) { this.shelterId = shelterId; }

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }

    public Double getLat() { return lat; }
    public void setLat(Double lat) { this.lat = lat; }

    public Double getLng() { return lng; }
    public void setLng(Double lng) { this.lng = lng; }

    public String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }

    public String getContact() { return contact; }
    public void setContact(String contact) { this.contact = contact; }

    public String getShelterUserId() { return shelterUserId; }
    public void setShelterUserId(String shelterUserId) { this.shelterUserId = shelterUserId; }

    public Integer getUrgency() { return urgency; }
    public void setUrgency(Integer urgency) { this.urgency = urgency; }

    public String getClusterId() { return clusterId; }
    public void setClusterId(String clusterId) { this.clusterId = clusterId; }

    public String getClusterAssignedAt() { return clusterAssignedAt; }
    public void setClusterAssignedAt(String clusterAssignedAt) { this.clusterAssignedAt = clusterAssignedAt; }

    public String getCreatedAt() { return createdAt; }
    public void setCreatedAt(String createdAt) { this.createdAt = createdAt; }

    public String getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(String updatedAt) { this.updatedAt = updatedAt; }
}