package com.blanketrun.model;

import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.DynamoDbBean;

/**
 * Optional nested DynamoDB map stored on {@link Claim#getRerouteSuggestion()}
 * when a claim enters {@code NEEDS_REVIEW}.
 */
@DynamoDbBean
public class RerouteSuggestion {

    private String shelterId;
    private String shelterName;
    private Double distanceKm;
    private String updatedAt;

    public RerouteSuggestion() {
    }

    public String getShelterId() {
        return shelterId;
    }

    public void setShelterId(String shelterId) {
        this.shelterId = shelterId;
    }

    public String getShelterName() {
        return shelterName;
    }

    public void setShelterName(String shelterName) {
        this.shelterName = shelterName;
    }

    public Double getDistanceKm() {
        return distanceKm;
    }

    public void setDistanceKm(Double distanceKm) {
        this.distanceKm = distanceKm;
    }

    public String getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(String updatedAt) {
        this.updatedAt = updatedAt;
    }
}
