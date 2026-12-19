package com.blanketrun.model;
import software.amazon.awssdk.enhanced.dynamodb.mapper.annotations.*;
@DynamoDbBean
public class CommunityRunRecord {
 private String id,itemType,status,volunteerId,createdAt,collectionPointJson,shelterJson; private int quantity,urgency; private Double distanceKm;
 @DynamoDbPartitionKey public String getId(){return id;} public void setId(String v){id=v;} public String getItemType(){return itemType;} public void setItemType(String v){itemType=v;} public String getStatus(){return status;} public void setStatus(String v){status=v;} public String getVolunteerId(){return volunteerId;} public void setVolunteerId(String v){volunteerId=v;} public String getCreatedAt(){return createdAt;} public void setCreatedAt(String v){createdAt=v;} public int getQuantity(){return quantity;} public void setQuantity(int v){quantity=v;} public int getUrgency(){return urgency;} public void setUrgency(int v){urgency=v;} public Double getDistanceKm(){return distanceKm;} public void setDistanceKm(Double v){distanceKm=v;} public String getCollectionPointJson(){return collectionPointJson;} public void setCollectionPointJson(String v){collectionPointJson=v;} public String getShelterJson(){return shelterJson;} public void setShelterJson(String v){shelterJson=v;}
}
